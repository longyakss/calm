package com.example.calm.core

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 备份与恢复——导出面板（阶段 A）。
 * 勾选要导出的数据（默认全选，可「取消全选」）；导出后显示落盘路径，可一键分享。
 */
@Composable
fun BackupExportDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val all = DataBackup.DataType.entries.toList()
    var selected by remember { mutableStateOf(all.toSet()) }
    var exporting by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf<List<File>>(emptyList()) }

    AlertDialog(
        onDismissRequest = { if (!exporting) onDismiss() },
        title = { Text("备份与恢复") },
        text = {
            Column {
                Text("选择要导出的数据：", fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = !exporting,
                        onClick = {
                            selected = if (selected.size == all.size) emptySet() else all.toSet()
                        }
                    ) {
                        Text(if (selected.size == all.size) "取消全选" else "全选")
                    }
                    Text(
                        "已选 ${selected.size}/${all.size}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                all.forEach { type ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !exporting) {
                                selected = if (type in selected) selected - type else selected + type
                            }
                    ) {
                        Checkbox(checked = type in selected, onCheckedChange = null)
                        Text(type.label, fontSize = 14.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (exporting) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("导出中…", fontSize = 13.sp)
                    }
                }
                result?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        it,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        },
        confirmButton = {
            if (files.isEmpty()) {
                TextButton(
                    enabled = !exporting && selected.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            exporting = true
                            try {
                                val r = DataBackup.export(context, selected)
                                files = r.files
                                result = r.message
                            } catch (e: Exception) {
                                files = emptyList()
                                result = e.message ?: "导出失败"
                            } finally {
                                exporting = false
                            }
                        }
                    }
                ) {
                    Text(if (exporting) "导出中…" else "导出")
                }
            } else {
                TextButton(onClick = { shareFiles(context, files) }) { Text("分享") }
            }
        },
        dismissButton = {
            TextButton(onClick = { if (!exporting) onDismiss() }) { Text("关闭") }
        }
    )
}

internal fun shareFiles(context: Context, files: List<File>) {
    val uris = files.map {
        FileProvider.getUriForFile(context, "com.example.calm.fileprovider", it)
    }
    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = "*/*"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "分享备份文件"))
    }
}

/**
 * 数据恢复——导入面板（阶段 B）。
 * 列出 Download/Documents/ 下的备份 JSON，点选即合并导入（不清空现有数据）。
 */
@Composable
fun BackupImportDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var importing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<File?>(null) }

    fun reload() {
        loading = true
        scope.launch {
            files = withContext(Dispatchers.IO) {
                DataBackup.exportDir(context).listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".json", ignoreCase = true) }
                    ?.sortedByDescending { it.lastModified() }
                    ?: emptyList()
            }
            loading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    AlertDialog(
        onDismissRequest = { if (!importing) onDismiss() },
        title = { Text("恢复数据") },
        text = {
            Column {
                Text("选择备份文件（合并导入，不清空现有数据）：", fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                when {
                    loading -> CircularProgressIndicator(modifier = Modifier.size(20.dp))
                    files.isEmpty() -> Text(
                        "未找到备份文件。请先在「备份与恢复」里导出。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    else -> files.forEach { f ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !importing) {
                                    scope.launch {
                                        importing = true
                                        result = null
                                        try {
                                            val text = withContext(Dispatchers.IO) { f.readText(Charsets.UTF_8) }
                                            result = DataBackup.import(context, text).message
                                        } catch (e: Exception) {
                                            result = e.message ?: "导入失败"
                                        } finally {
                                            importing = false
                                        }
                                    }
                                }
                                .padding(vertical = 8.dp)
                        ) {
                            Text(
                                f.name, fontSize = 13.sp, modifier = Modifier.weight(1f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            if (importing) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp))
                            } else {
                                // 备份文件删除入口：原来只能导出不能删，反复导出会无限积压
                                androidx.compose.material3.IconButton(
                                    onClick = { deleteTarget = f }
                                ) {
                                    androidx.compose.material3.Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "删除备份",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
                result?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { if (!importing) onDismiss() }) { Text("关闭") }
        }
    )

    // 删除备份文件二次确认
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除备份文件") },
            text = {
                Text(
                    "确定删除「${target.name}」？删除后无法恢复该备份。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val ok = withContextSync { target.delete() }
                    deleteTarget = null
                    result = if (ok) "已删除 ${target.name}" else "删除失败"
                    reload()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            }
        )
    }
}

/** 在组合内同步执行一次轻量 IO（删文件），失败返回 false */
private fun withContextSync(block: () -> Boolean): Boolean = runCatching { block() }.getOrDefault(false)
