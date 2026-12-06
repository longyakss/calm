package com.example.calm.plugins

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * 脚本市场：拉取 calm-scripts 清单 → 列表展示 → 一键安装/更新。
 * 安装时校验 sha256；已装版本与清单版本不同则显示「更新」。
 */
@Composable
fun ScriptMarketDialog(onDismiss: () -> Unit, onInstalled: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var scripts by remember { mutableStateOf<List<RemoteScript>>(emptyList()) }
    val installed = remember { mutableStateMapOf<String, String>() }
    val busy = remember { mutableStateMapOf<String, Boolean>() }

    fun load() {
        loading = true
        error = null
        scope.launch {
            val (list, err) = ScriptMarket.fetchManifest()
            scripts = list
            error = err
            loading = false
            installed.clear()
            installed.putAll(runCatching { ScriptMarket.installed(context) }.getOrDefault(emptyMap()))
        }
    }

    LaunchedEffect(Unit) { load() }

    var showDisclaimer by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("脚本市场", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = { showDisclaimer = !showDisclaimer }) {
                    Icon(Icons.Default.Info, contentDescription = "免责声明", Modifier.size(18.dp))
                }
                IconButton(onClick = { load() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "刷新", Modifier.size(18.dp))
                }
            }
        },
        text = {
            Box(modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 420.dp)) {
                when {
                    loading -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(28.dp))
                    }
                    error != null && scripts.isEmpty() -> Column(
                        Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("拉取清单失败", color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(error ?: "", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { load() }) { Text("重试") }
                    }
                    scripts.isEmpty() -> Text("清单里没有脚本", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
                    else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (showDisclaimer) {
                            item {
                                Text(
                                    text = com.example.calm.core.DISCLAIMER_TEXT,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                            }
                        }
                        items(scripts, key = { it.id.ifBlank { it.url } }) { s ->
                            val have = installed[s.id]
                            val isNew = have == null
                            val canUpdate = have != null && s.version.isNotBlank() && have != s.version
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                s.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                buildString {
                                                    if (s.version.isNotBlank()) append("v").append(s.version)
                                                    if (s.updatedAt.isNotBlank()) {
                                                        if (isNotEmpty()) append(" · ")
                                                        append(s.updatedAt)
                                                    }
                                                    append(" · ")
                                                    append(if (isNew) "未安装" else "已安装 v$have")
                                                    if (canUpdate) append("（可更新）")
                                                },
                                                fontSize = 11.sp,
                                                color = if (canUpdate) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.outline
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        if (busy[s.id] == true) {
                                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                        } else {
                                            Button(
                                                onClick = {
                                                    busy[s.id] = true
                                                    scope.launch {
                                                        val (ok, msg) = ScriptMarket.install(context, s)
                                                        busy[s.id] = false
                                                        if (ok) {
                                                            installed[s.id] = s.version
                                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                            onInstalled(msg)
                                                        } else {
                                                            Toast.makeText(context, "安装失败：$msg", Toast.LENGTH_LONG).show()
                                                        }
                                                    }
                                                }
                                            ) {
                                                Text(if (isNew) "安装" else if (canUpdate) "更新" else "重装", fontSize = 12.sp)
                                            }
                                            // 已安装的脚本可直接在市场里卸载，不用退回油猴脚本面板
                                            if (!isNew) {
                                                Spacer(Modifier.width(6.dp))
                                                OutlinedButton(
                                                    onClick = {
                                                        busy[s.id] = true
                                                        scope.launch {
                                                            val (_, msg) = ScriptMarket.uninstall(context, s)
                                                            busy[s.id] = false
                                                            installed.remove(s.id)
                                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                            onInstalled(msg)
                                                        }
                                                    }
                                                ) { Text("卸载", fontSize = 12.sp) }
                                            }
                                        }
                                    }
                                    if (s.description.isNotBlank()) {
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            s.description, fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 3, overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
