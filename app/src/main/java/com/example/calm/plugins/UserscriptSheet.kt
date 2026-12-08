package com.example.calm.plugins

import com.example.calm.ui.icons.CalmIcons

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete


import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.calm.browser.BrowserTabManager
import kotlinx.coroutines.launch
import com.example.calm.core.rememberFlow

/**
 * 油猴脚本管理面板：粘贴导入 / 文件导入 .user.js、启停、删除
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun UserscriptSheet(manager: BrowserTabManager, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scripts by rememberFlow(context) { UserscriptManager.scriptsFlow(it) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var showEditor by remember { mutableStateOf(false) }
    var showMarket by remember { mutableStateOf(false) }
    // 删除脚本二次确认（脚本可能是用户手写/导入的，误删无法恢复）
    var pendingDeleteId by remember { mutableStateOf<String?>(null) }
    // 正在编辑的脚本（null = 新建/粘贴导入）
    var editingScript by remember { mutableStateOf<Userscript?>(null) }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val code = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        input.readBytes().toString(Charsets.UTF_8)
                    }
                }.getOrNull()
                val script = code?.let { UserscriptManager.addScript(context, it) }
                toast(if (script != null) "已导入：${script.name}" else "导入失败")
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "油猴脚本（${scripts.size}）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { editingScript = null; showEditor = true }) {
                    Icon(Icons.Default.Add, contentDescription = null, Modifier.size(16.dp))
                    Text("粘贴导入", fontSize = 12.sp)
                }
                TextButton(onClick = {
                    fileLauncher.launch(arrayOf("*/*"))
                }) {
                    Icon(CalmIcons.FileOpen, contentDescription = null, Modifier.size(16.dp))
                    Text(".user.js", fontSize = 12.sp)
                }
                TextButton(onClick = { showMarket = true }) {
                    Icon(CalmIcons.CloudDownload, contentDescription = null, Modifier.size(16.dp))
                    Text("市场", fontSize = 12.sp)
                }
            }

            if (scripts.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "暂无脚本\n导入 .user.js 或粘贴脚本代码，匹配的网页会自动注入执行",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(scripts, key = { it.id }) { script ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { editingScript = script; showEditor = true }
                                    .padding(start = 12.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        script.name,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = script.matchRules.joinToString(", ").ifBlank { "全部页面" },
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.outline,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = script.enabled,
                                    onCheckedChange = {
                                        scope.launch { UserscriptManager.setEnabled(context, script.id, it) }
                                    }
                                )
                                IconButton(onClick = { pendingDeleteId = script.id }) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "删除",
                                        Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 脚本市场弹窗
    if (showMarket) {
        ScriptMarketDialog(onDismiss = { showMarket = false }, onInstalled = { msg -> toast(msg) })
    }

    // 脚本代码编辑/导入弹窗
    if (showEditor) {
        val editing = editingScript
        var code by remember(editing) { mutableStateOf(editing?.code ?: "") }
        AlertDialog(
            onDismissRequest = { showEditor = false },
            title = { Text(if (editing == null) "粘贴脚本代码" else "编辑脚本") },
            text = {
                Column {
                    Text(
                        "支持 ==UserScript== 头部元数据（@name / @match / @include / @run-at）",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        placeholder = { Text("==UserScript==\n// @name 示例\n// @match *://example.com/*\n==/UserScript==\n// 脚本代码…") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 140.dp, max = 280.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = code.isNotBlank(),
                    onClick = {
                        scope.launch {
                            val script = if (editing == null) {
                                UserscriptManager.addScript(context, code)
                            } else {
                                UserscriptManager.updateScript(context, editing.id, code)
                            }
                            toast(
                                when {
                                    script == null -> "解析失败"
                                    editing == null -> "已导入：${script.name}"
                                    else -> "已保存：${script.name}"
                                }
                            )
                            showEditor = false
                            editingScript = null
                        }
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showEditor = false }) { Text("取消") }
            }
        )
    }

    // 删除脚本二次确认
    pendingDeleteId?.let { id ->
        val target = scripts.firstOrNull { it.id == id }
        AlertDialog(
            onDismissRequest = { pendingDeleteId = null },
            title = { Text("删除脚本") },
            text = {
                Text(
                    "确定删除「${target?.name ?: "该脚本"}」？删除后无法恢复。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        UserscriptManager.removeScript(context, id)
                        pendingDeleteId = null
                        toast("已删除")
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteId = null }) { Text("取消") }
            }
        )
    }
}
