package com.example.calm.identity

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * 身份切换面板：列出全部身份（色点/UA/无痕标记）、一键切换（当前页重载 或 新标签页）、
 * 新建 / 重命名 / 删除身份、UA 伪装策略绑定
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun IdentitySwitcherSheet(
    manager: com.example.calm.browser.BrowserTabManager,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val identities = IdentityManager.identitiesCached
    val activeId = IdentityManager.activeIdCached

    var pendingTarget by remember { mutableStateOf<BrowserIdentity?>(null) }
    var editorTarget by remember { mutableStateOf<BrowserIdentity?>(null) } // null + showEditor = 新建
    var showEditor by remember { mutableStateOf(false) }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("身份切换", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { showEditor = true }) {
                    Icon(Icons.Default.Add, contentDescription = null, Modifier.size(16.dp))
                    Text("新建身份", fontSize = 12.sp)
                }
            }

            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(identities, key = { it.id }) { identity ->
                    val isActive = identity.id == activeId
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (isActive) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { pendingTarget = identity }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, top = 10.dp, bottom = 10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .background(Color(identity.iconColor), CircleShape)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        identity.name,
                                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                    if (identity.isIncognito) {
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            "无痕",
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.tertiary,
                                            modifier = Modifier.background(
                                                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.12f),
                                                RoundedCornerShape(4.dp)
                                            ).padding(horizontal = 4.dp)
                                        )
                                    }
                                    if (isActive) {
                                        Spacer(Modifier.width(6.dp))
                                        Icon(Icons.Default.Check, contentDescription = "当前", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                Text(
                                    text = when (identity.uaMode) {
                                        BrowserIdentity.UA_DESKTOP -> "桌面 UA"
                                        BrowserIdentity.UA_CUSTOM -> "自定义 UA"
                                        else -> "移动 UA"
                                    },
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                            IconButton(onClick = { editorTarget = identity }) {
                                Icon(Icons.Default.Edit, contentDescription = "编辑", Modifier.size(16.dp))
                            }
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        IdentityManager.removeIdentity(context, identity.id)
                                        toast("已删除「${identity.name}」")
                                    }
                                },
                                enabled = !isActive && identities.size > 1
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "删除",
                                    Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }

            Text(
                text = "切换身份将备份/恢复对应 Cookie 池：大号、小号登录态互不串号；无痕身份退出自动销毁数据。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        // 切换模式选择
        pendingTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { pendingTarget = null },
                title = { Text("应用身份「${target.name}」") },
                text = { Text("选择应用方式：") },
                confirmButton = {
                    TextButton(onClick = {
                        pendingTarget = null
                        scope.launch {
                            IdentityManager.performSwitch(context, manager, target.id)
                            manager.newTab(identityId = target.id)
                            toast("已切换至：${target.name}")
                            onDismiss()
                        }
                    }) { Text("以新身份打开新标签页") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        pendingTarget = null
                        scope.launch {
                            IdentityManager.performSwitch(context, manager, target.id)
                            toast("已切换至：${target.name}")
                            onDismiss()
                        }
                    }) { Text("在当前页重载应用") }
                }
            )
        }

        // 新建 / 编辑身份
        if (showEditor) {
            IdentityEditorDialog(
                editing = editorTarget,
                onDismiss = { showEditor = false; editorTarget = null },
                onSave = { saved ->
                    scope.launch {
                        if (editorTarget != null) {
                            IdentityManager.updateIdentity(context, saved)
                        } else {
                            IdentityManager.addIdentity(context, saved.copy(id = java.util.UUID.randomUUID().toString()))
                        }
                        showEditor = false
                        editorTarget = null
                    }
                }
            )
        }
    }
}

/** 新建 / 编辑身份弹窗 */
@Composable
private fun IdentityEditorDialog(
    editing: BrowserIdentity?,
    onDismiss: () -> Unit,
    onSave: (BrowserIdentity) -> Unit
) {
    val palette = listOf(
        0xFF1976D2, 0xFFE53935, 0xFF2E7D32, 0xFF7B1FA2,
        0xFFED6C02, 0xFF00897B, 0xFF5D4037, 0xFF616161
    )
    var name by remember(editing) { mutableStateOf(editing?.name ?: "") }
    var color by remember(editing) { mutableStateOf(editing?.iconColor ?: palette.first()) }
    var uaMode by remember(editing) { mutableStateOf(editing?.uaMode ?: BrowserIdentity.UA_MOBILE) }
    var customUa by remember(editing) { mutableStateOf(editing?.customUa ?: "") }
    var incognito by remember(editing) { mutableStateOf(editing?.isIncognito ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editing != null) "编辑身份" else "新建身份") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("身份名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    palette.forEach { c ->
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .background(Color(c), CircleShape)
                                .border(
                                    width = if (color == c) 2.dp else 0.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                    shape = CircleShape
                                )
                                .clickable { color = c }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = uaMode == BrowserIdentity.UA_MOBILE,
                        onClick = { uaMode = BrowserIdentity.UA_MOBILE },
                        label = { Text("移动 UA", fontSize = 12.sp) }
                    )
                    FilterChip(
                        selected = uaMode == BrowserIdentity.UA_DESKTOP,
                        onClick = { uaMode = BrowserIdentity.UA_DESKTOP },
                        label = { Text("桌面 UA", fontSize = 12.sp) }
                    )
                    FilterChip(
                        selected = uaMode == BrowserIdentity.UA_CUSTOM,
                        onClick = { uaMode = BrowserIdentity.UA_CUSTOM },
                        label = { Text("自定义", fontSize = 12.sp) }
                    )
                }
                if (uaMode == BrowserIdentity.UA_CUSTOM) {
                    OutlinedTextField(
                        value = customUa,
                        onValueChange = { customUa = it },
                        label = { Text("自定义 UA 字符串") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = incognito, onCheckedChange = { incognito = it })
                    Text("隐私无痕（退出自动销毁数据）", fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    onSave(
                        (editing ?: BrowserIdentity(
                            id = java.util.UUID.randomUUID().toString(),
                            name = "",
                            iconColor = color
                        )).copy(
                            name = name.trim(),
                            iconColor = color,
                            uaMode = uaMode,
                            customUa = customUa.trim(),
                            isIncognito = incognito
                        )
                    )
                }
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
