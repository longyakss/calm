package com.example.calm.core

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.io.File

/**
 * 密码库导出面板（阶段 C）。单独导出，不与常规数据混合。
 * JSON / CSV 为明文（顶部风险提示）；.calmbackup 需设置导出密码（独立加密）。
 */
@Composable
fun VaultExportDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val all = DataBackup.VaultFormat.entries.toList()
    var selected by remember {
        mutableStateOf(setOf(DataBackup.VaultFormat.CSV, DataBackup.VaultFormat.CALMBACKUP))
    }
    var exportPassword by remember { mutableStateOf("") }
    var exporting by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf<List<File>>(emptyList()) }

    AlertDialog(
        onDismissRequest = { if (!exporting) onDismiss() },
        title = { Text("密码库导出") },
        text = {
            Column {
                Text(
                    "⚠️ 明文警告：JSON / CSV 含你的明文密码，导出后请妥善保管，勿发到公开渠道。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.height(8.dp))
                Text("选择导出格式：", fontSize = 13.sp)
                all.forEach { fmt ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !exporting) {
                                selected = if (fmt in selected) selected - fmt else selected + fmt
                            }
                    ) {
                        Checkbox(checked = fmt in selected, onCheckedChange = null)
                        Text(fmt.label, fontSize = 13.sp)
                    }
                }
                if (DataBackup.VaultFormat.CALMBACKUP in selected) {
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = exportPassword,
                        onValueChange = { exportPassword = it },
                        label = { Text(".calmbackup 导出密码", fontSize = 12.sp) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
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
                    Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            if (files.isEmpty()) {
                TextButton(
                    enabled = !exporting && selected.isNotEmpty() &&
                        (DataBackup.VaultFormat.CALMBACKUP !in selected || exportPassword.isNotBlank()),
                    onClick = {
                        scope.launch {
                            exporting = true
                            try {
                                val r = DataBackup.exportVault(
                                    context, selected, exportPassword.ifBlank { null }
                                )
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
