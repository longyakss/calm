package com.example.calm.vault

import com.example.calm.ui.icons.CalmIcons

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 纯本地加密密码管理器
 * - 首次进入引导设置主密码（PBKDF2 加盐哈希校验）
 * - 主密码解锁 + BiometricPrompt 指纹/面容快捷解锁（需先开启绑定）
 * - 锁屏/切出自动重置解锁状态（ON_STOP）
 * - 条目管理、导入/导出 .calmbackup、修改主密码
 */
@Composable
fun PasswordVaultScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var initialized by remember { mutableStateOf(PasswordVaultRepository.isInitialized(context)) }
    // 直接读取仓库的 Compose 状态：切后台延迟锁定后本界面会随状态变化立即重组到解锁页，
    // 不再是一次性 remember 快照（旧实现导致 ON_STOP 重置后 UI 仍停在已解锁）。
    val unlocked = PasswordVaultRepository.unlocked
    val scope = rememberCoroutineScope()

    // 锁屏/切出：延迟 60 秒自动锁定。1 分钟内回到前台则取消，避免短暂切换就要重输主密码。
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        var pendingLock: kotlinx.coroutines.Job? = null
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    pendingLock?.cancel()
                    pendingLock = scope.launch {
                        kotlinx.coroutines.delay(60_000)
                        PasswordVaultRepository.unlocked = false
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    pendingLock?.cancel()
                    pendingLock = null
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            pendingLock?.cancel()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    when {
        !initialized -> SetupMasterPasswordScreen(
            onDone = {
                initialized = true
                PasswordVaultRepository.unlocked = true
            }
        )
        !unlocked -> UnlockScreen(
            onUnlocked = { PasswordVaultRepository.unlocked = true }
        )
        else -> VaultListScreen(onClose = onClose)
    }
}

// ================= 首次设置主密码 =================
@Composable
private fun SetupMasterPasswordScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    var pwd by remember { mutableStateOf("") }
    var pwd2 by remember { mutableStateOf("") }
    var enableBiometric by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Text("创建密码库", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "主密码仅保存在本机（加盐哈希），所有数据经 AndroidKeyStore AES-256-GCM 加密，零联网。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(vertical = 8.dp)
        )
        OutlinedTextField(value = pwd, onValueChange = { pwd = it }, label = { Text("设置主密码") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = pwd2, onValueChange = { pwd2 = it }, label = { Text("确认主密码") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = enableBiometric, onCheckedChange = { enableBiometric = it })
            Text("允许指纹/面容快捷解锁", fontSize = 13.sp)
        }
        Spacer(Modifier.height(16.dp))
        Button(
            enabled = pwd.length >= 4 && pwd == pwd2,
            onClick = {
                PasswordVaultRepository.setupMasterPassword(context, pwd)
                PasswordVaultRepository.setBiometricEnabled(context, enableBiometric)
                onDone()
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("创建并进入") }
    }
}

// ================= 解锁界面 =================
@Composable
private fun UnlockScreen(onUnlocked: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var pwd by remember { mutableStateOf("") }
    var biometricOn = remember { PasswordVaultRepository.isBiometricEnabled(context) }
    val canBiometric = remember {
        BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        ) == BiometricManager.BIOMETRIC_SUCCESS
    }

    // 进入页面自动拉起生物识别
    LaunchedEffect(Unit) {
        if (biometricOn && canBiometric) {
            (context as? FragmentActivity)?.let { activity ->
                showBiometricPrompt(activity) { onUnlocked() }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Icon(CalmIcons.Key, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Text("密码库已锁定", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = pwd,
            onValueChange = { pwd = it },
            label = { Text("主密码") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Button(
            enabled = pwd.isNotEmpty(),
            onClick = {
                if (PasswordVaultRepository.verifyMasterPassword(context, pwd)) {
                    onUnlocked()
                } else {
                    val remain = PasswordVaultRepository.masterLockRemainingSeconds(context)
                    val msg = if (remain > 0) {
                        "主密码错误，请在 $remain 秒后重试"
                    } else {
                        "主密码错误"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("解锁") }
        if (biometricOn && canBiometric) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    (context as? FragmentActivity)?.let { activity ->
                        showBiometricPrompt(activity) { onUnlocked() }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("使用指纹/面容解锁") }
        }
    }
}

/** BiometricPrompt 快捷校验（需 FragmentActivity） */
private fun showBiometricPrompt(activity: FragmentActivity, onSuccess: () -> Unit) {
    runCatching {
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    PasswordVaultRepository.unlocked = true
                    onSuccess()
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Calm 密码库")
            .setSubtitle("验证身份以访问密码库")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        prompt.authenticate(info)
    }
}

// ================= 主界面（列表管理） =================
@Composable
private fun VaultListScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(PasswordVaultRepository.loadEntries(context)) }
    var query by remember { mutableStateOf("") }
    var editEntry by remember { mutableStateOf<VaultEntry?>(null) }
    var entryToDelete by remember { mutableStateOf<VaultEntry?>(null) }
    var showNewDialog by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var showVaultExport by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf<File?>(null) }
    var showChangePwd by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }

    fun refresh() { entries = PasswordVaultRepository.loadEntries(context) }
    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    var exportPassword by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val tmp = File(context.cacheDir, "export_tmp.calmbackup")
                        PasswordVaultRepository.exportVault(context, exportPassword, tmp)
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            tmp.inputStream().use { it.copyTo(out) }
                        }
                        tmp.delete()
                        true
                    }.getOrDefault(false)
                }
                toast(if (ok) "已导出加密备份" else "导出失败")
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val dest = File(context.cacheDir, "import.calmbackup")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
            }
            showImport = File(context.cacheDir, "import.calmbackup")
        }
    }

    val filtered = entries.filter {
        it.domain.contains(query, true) || it.username.contains(query, true) || it.note.contains(query, true)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                "密码库（${entries.size}）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Box {
                IconButton(onClick = { showMenu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "更多")
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(text = { Text("导出加密备份") }, leadingIcon = { Icon(CalmIcons.FileDownload, null, Modifier.size(18.dp)) }, onClick = { showMenu = false; showExport = true })
                    DropdownMenuItem(text = { Text("导出 JSON / CSV（明文）") }, leadingIcon = { Icon(CalmIcons.FileDownload, null, Modifier.size(18.dp)) }, onClick = { showMenu = false; showVaultExport = true })
                    DropdownMenuItem(text = { Text("导入备份") }, leadingIcon = { Icon(CalmIcons.FileUpload, null, Modifier.size(18.dp)) }, onClick = { showMenu = false; importLauncher.launch(arrayOf("*/*")) })
                    DropdownMenuItem(text = { Text("修改主密码") }, leadingIcon = { Icon(CalmIcons.Password, null, Modifier.size(18.dp)) }, onClick = { showMenu = false; showChangePwd = true })
                    DropdownMenuItem(text = { Text("立即锁定") }, leadingIcon = { Icon(Icons.Default.Lock, null, Modifier.size(18.dp)) }, onClick = {
                        showMenu = false
                        PasswordVaultRepository.unlocked = false
                        onClose()
                    })
                }
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("搜索域名/用户名/备注") },
            singleLine = true,
            shape = MaterialTheme.shapes.extraLarge,
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, Modifier.size(18.dp)) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
        )

        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text("暂无保存的账号\n点击右下角 + 新增", color = MaterialTheme.colorScheme.outline, fontSize = 13.sp)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(vertical = 8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(filtered, key = { it.id }) { entry ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.domain, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(entry.username, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(entry.updatedAt)),
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        IconButton(onClick = { clipboard.setText(AnnotatedString(entry.username)); toast("账号已复制") }) {
                            Icon(Icons.Default.Person, contentDescription = "复制账号", Modifier.size(18.dp))
                        }
                        IconButton(onClick = { clipboard.setText(AnnotatedString(entry.password)); toast("密码已复制") }) {
                            Icon(CalmIcons.ContentCopy, contentDescription = "复制密码", Modifier.size(18.dp))
                        }
                        IconButton(onClick = { editEntry = entry }) {
                            Icon(Icons.Default.Edit, contentDescription = "编辑", Modifier.size(18.dp))
                        }
                        IconButton(onClick = { entryToDelete = entry }) {
                            Icon(Icons.Default.Delete, contentDescription = "删除", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }

    }

    // 悬浮新增按钮（右下角）
    FloatingActionButton(
        onClick = { showNewDialog = true },
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(16.dp)
    ) { Icon(Icons.Default.Add, contentDescription = "新增") }

    // 新增 / 编辑条目
    val editing = editEntry
    if (editing != null || showNewDialog) {
        var domain by remember(editing) { mutableStateOf(editing?.domain ?: "") }
        var username by remember(editing) { mutableStateOf(editing?.username ?: "") }
        var password by remember(editing) { mutableStateOf(editing?.password ?: "") }
        var note by remember(editing) { mutableStateOf(editing?.note ?: "") }
        AlertDialog(
            onDismissRequest = { editEntry = null; showNewDialog = false },
            title = { Text(if (editing != null) "编辑条目" else "新增账号") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = domain, onValueChange = { domain = it }, label = { Text("站点域名 / URL") }, singleLine = true)
                    OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text("用户名 / 账号") }, singleLine = true)
                    OutlinedTextField(value = password, onValueChange = { password = it }, label = { Text("密码") }, singleLine = true)
                    OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("备注") })
                }
            },
            confirmButton = {
                TextButton(
                    enabled = domain.isNotBlank() && password.isNotBlank(),
                    onClick = {
                        val base = editing ?: VaultEntry(id = java.util.UUID.randomUUID().toString(), domain = "", username = "", password = "")
                        PasswordVaultRepository.addEntry(context, base.copy(domain = domain.trim(), username = username.trim(), password = password, note = note.trim(), updatedAt = System.currentTimeMillis()))
                        editEntry = null
                        showNewDialog = false
                        refresh()
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editEntry = null; showNewDialog = false }) { Text("取消") }
            }
        )
    }

    // JSON / CSV 明文导出（入口统一到密码库内，替代原设置页重复入口）
    if (showVaultExport) {
        com.example.calm.core.VaultExportDialog(onDismiss = { showVaultExport = false })
    }

    // 导出（设置导出密码后选择保存位置）
    if (showExport) {
        var exportPwd by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showExport = false },
            title = { Text("导出加密备份") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "备份文件使用独立导出密码加密（PBKDF2 + AES-GCM），与主密码无关，请牢记。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    OutlinedTextField(
                        value = exportPwd,
                        onValueChange = { exportPwd = it },
                        label = { Text("设置导出密码") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = exportPwd.length >= 4,
                    onClick = {
                        exportPassword = exportPwd
                        exportLauncher.launch("calm_vault_${System.currentTimeMillis()}.calmbackup")
                        showExport = false
                    }
                ) { Text("导出") }
            },
            dismissButton = { TextButton(onClick = { showExport = false }) { Text("取消") } }
        )
    }

    // 删除条目二次确认（凭据不可恢复，必须确认）
    entryToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { entryToDelete = null },
            title = { Text("删除密码条目") },
            text = {
                Text(
                    "确定删除「${target.domain} / ${target.username}」？此操作不可恢复。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    PasswordVaultRepository.removeEntry(context, target.id)
                    refresh()
                    entryToDelete = null
                    toast("已删除")
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { entryToDelete = null }) { Text("取消") } }
        )
    }

    // 导入（密码 + 合并/覆盖）
    showImport?.let { file ->
        var pwd by remember { mutableStateOf("") }
        var overwrite by remember { mutableStateOf(false) }
        var askOverwrite by remember { mutableStateOf(false) }

        fun doImport() {
            val result = PasswordVaultRepository.importVault(context, file, overwrite, pwd)
            if (result != null) {
                toast("导入成功，当前 ${result.size} 条")
                refresh()
            } else toast("导入失败：密码错误或文件损坏")
            showImport = null
        }

        if (askOverwrite) {
            // 覆盖导入会清空现有密码库，加最终确认
            AlertDialog(
                onDismissRequest = { askOverwrite = false },
                title = { Text("确认覆盖密码库") },
                text = { Text("导入将清空当前密码库并替换为备份内容，此操作不可恢复。确定继续？", fontSize = 13.sp) },
                confirmButton = {
                    TextButton(onClick = { doImport() }) {
                        Text("覆盖导入", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = { TextButton(onClick = { askOverwrite = false }) { Text("取消") } }
            )
        } else {
            AlertDialog(
                onDismissRequest = { showImport = null },
                title = { Text("导入备份") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(value = pwd, onValueChange = { pwd = it }, label = { Text("导出密码") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = overwrite, onCheckedChange = { overwrite = it })
                            Text("覆盖当前密码库（否则合并）", fontSize = 12.sp)
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = pwd.isNotEmpty(), onClick = {
                        if (overwrite) askOverwrite = true else doImport()
                    }) { Text("导入") }
                },
                dismissButton = { TextButton(onClick = { showImport = null }) { Text("取消") } }
            )
        }
    }

    // 修改主密码
    if (showChangePwd) {
        var old by remember { mutableStateOf("") }
        var new by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showChangePwd = false },
            title = { Text("修改主密码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = old, onValueChange = { old = it }, label = { Text("当前主密码") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    OutlinedTextField(value = new, onValueChange = { new = it }, label = { Text("新主密码（至少 4 位）") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = new.length >= 4, onClick = {
                    if (PasswordVaultRepository.changeMasterPassword(context, old, new)) {
                        toast("主密码已修改")
                    } else toast("当前主密码错误")
                    showChangePwd = false
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { showChangePwd = false }) { Text("取消") } }
        )
    }
    } // Box
}
