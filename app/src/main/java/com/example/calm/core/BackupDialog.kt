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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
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

private fun shareFiles(context: Context, files: List<File>) {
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
