package com.example.calm.core

import com.example.calm.ui.icons.CalmIcons

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack


import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 操作日志页（复刻旧版 BR-001/002）：24 小时保留、单条复制、一键复制全部、清空。 */
@Composable
fun AppLogScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val logs by remember { LogStore.observeAll() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val clipboard = LocalClipboardManager.current
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }
    var showClearConfirm by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text("操作日志（保留 24 小时）", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = {
                val all = logs.joinToString("\n") { "[${fmt.format(Date(it.time))}] ${it.tag}: ${it.message}" }
                clipboard.setText(AnnotatedString(all))
            }) {
                Icon(CalmIcons.ContentCopy, contentDescription = "复制全部")
            }
            IconButton(onClick = { showClearConfirm = true }) {
                Icon(Icons.Filled.Delete, contentDescription = "清空")
            }
            // 崩溃报告：复制最近一次完整堆栈（含设备/版本信息），便于发给 AI 或开发者
            IconButton(onClick = {
                val report = CrashReporter.latestReport(context)
                if (report == null) {
                    android.widget.Toast.makeText(context, "暂无崩溃记录", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    clipboard.setText(AnnotatedString(report))
                    android.widget.Toast.makeText(context, "崩溃报告已复制", android.widget.Toast.LENGTH_SHORT).show()
                }
            }) {
                Icon(CalmIcons.BugReport, contentDescription = "复制崩溃报告")
            }
        }

        if (logs.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无日志", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(logs, key = { it.id }) { log ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "[${fmt.format(Date(log.time))}] ${log.tag}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                log.message,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = {
                            clipboard.setText(
                                AnnotatedString("[${fmt.format(Date(log.time))}] ${log.tag}: ${log.message}")
                            )
                        }) {
                            Icon(
                                CalmIcons.ContentCopy,
                                contentDescription = "复制",
                                modifier = Modifier.height(20.dp),
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }

    // 清空日志二次确认（清空后 24 小时内的排障记录不可恢复）
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清空日志") },
            text = { Text("确定清空全部操作日志？此操作不可恢复。", fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    CoroutineScope(Dispatchers.IO).launch { LogStore.clearAll() }
                }) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("取消") }
            }
        )
    }
}
