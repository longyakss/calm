package com.example.calm.files

import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 轻量本地文件选择器（书架添加等场景）
 * - allowDirectories=true 时可点击底部「选择当前文件夹」
 * - fileFilter：文件命中才可选择（目录始终可进入）
 */
@Composable
fun FilePickerDialog(
    allowDirectories: Boolean,
    onPicked: (File) -> Unit,
    onDismiss: () -> Unit,
    fileFilter: (File) -> Boolean = { true }
) {
    val scope = rememberCoroutineScope()
    val root = remember { Environment.getExternalStorageDirectory() }
    var currentDir by remember { mutableStateOf(root) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(currentDir) {
        loading = true
        entries = withContext(Dispatchers.IO) {
            currentDir.listFiles()
                ?.sortedWith(
                    compareByDescending<File> { it.isDirectory }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                )
                ?: emptyList()
        }
        loading = false
    }

    fun crumbs(): List<File> {
        val list = mutableListOf<File>()
        var cur: File? = currentDir
        while (cur != null) {
            list.add(0, cur)
            cur = cur.parentFile
        }
        return list
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .statusBarsPadding()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "取消")
                }
                Text(
                    text = currentDir.absolutePath,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = {
                    scope.launch {
                        currentDir = withContext(Dispatchers.IO) {
                            File(currentDir, "新建文件夹_${System.currentTimeMillis() % 10000}").apply { mkdirs() }
                        }
                    }
                }) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = "新建文件夹")
                }
            }

            if (loading) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f)) {
                    if (currentDir != root) {
                        item {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { currentDir = currentDir.parentFile ?: root }
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                Icon(Icons.Default.Folder, contentDescription = null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.outline)
                                Text("  上一级目录（..）", fontSize = 14.sp)
                            }
                        }
                    }
                    items(entries, key = { it.absolutePath }) { file ->
                        if (file.isDirectory) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { currentDir = file }
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                Icon(Icons.Default.Folder, contentDescription = null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Text(file.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        } else if (fileFilter(file)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPicked(file) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                Icon(Icons.Default.InsertDriveFile, contentDescription = null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.secondary)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(file.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (file.length() > 0) {
                                        Text(
                                            "${file.length() / 1024} KB",
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.outline
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 底部：选择当前文件夹
            if (allowDirectories) {
                Button(
                    onClick = { onPicked(currentDir) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(12.dp)
                ) {
                    Text("选择此文件夹：${currentDir.name.ifEmpty { "内部存储" }}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
