package com.example.calm.downloader

import com.example.calm.ui.icons.CalmIcons
import com.example.calm.core.Formatters

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete

import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh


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
import com.example.calm.files.FileManagerScreen
import com.example.calm.reader.BookshelfScreen
import com.example.calm.media.CalmVideoPlayerScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import java.io.File
import com.example.calm.core.rememberFlow

/**
 * 下载管理界面
 * - 顶部「+」新建下载链接弹窗
 * - 进行中 / 已完成 双标签页
 * - 进度条、网速与已下载大小、暂停/继续/删除
 * - 点击已完成视频直接调用 CalmVideoPlayerScreen 播放
 */
/** 可直接加入书架的电子书扩展名（单一真源：core/FileTypes.ebook，原先与 BookParser.novelExtensions 两份逐字相同） */
private val EBOOK_EXTS: Set<String> get() = com.example.calm.core.FileTypes.ebook

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadCenterScreen(
    onClose: () -> Unit,
    onOpenNovel: (java.io.File, Int) -> Unit = { _, _ -> },
    onOpenComic: (java.io.File, Int) -> Unit = { _, _ -> },
    /** 文件管理标签页打开文件：asComic=true 用于长按压缩包进漫画模式；默认不入书架 */
    onOpenFile: (java.io.File, Boolean) -> Unit = { f, asComic ->
        if (asComic) onOpenComic(f, 0) else onOpenNovel(f, 0)
    }
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        DownloadManager.init(context) // 幂等；任务由 WorkManager 自动恢复
    }

    var showNewDialog by remember { mutableStateOf(false) }
    // 0 下载中 1 已完成 2 文件管理 3 书架
    // 主页「文件」快捷入口会先设置 initialMainTab，进入后直接落在文件管理
    var mainTab by remember { mutableIntStateOf(DownloadCenterEntry.consumeInitialTab()) }
    var playingVideo by remember { mutableStateOf<DownloadEntity?>(null) }
    var showImagePreview by remember { mutableStateOf<java.io.File?>(null) }
    var showArchivePreview by remember { mutableStateOf<java.io.File?>(null) }
    var showPdfPreview by remember { mutableStateOf<java.io.File?>(null) }
    var showKeepAlive by remember { mutableStateOf(false) }
    var showSpeedLimit by remember { mutableStateOf(false) }
    val speedLimitKbps by rememberFlow(context) { DownloadSettings.speedLimitFlow(it) }
        .collectAsStateWithLifecycle(initialValue = 0)
    val scope = rememberCoroutineScope()

    val tasks by DownloadManager.observeAll()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    // 闭环「下载 → 书架」：已完成电子书未入架时提示一键加入
    val shelfPaths by rememberFlow(context) { com.example.calm.reader.BookshelfStore.booksFlow(it) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    // 书架路径集合只在书架变化时重建（原先每次重组都 map+toSet）
    val shelfSet = remember(shelfPaths) { shelfPaths.mapTo(HashSet()) { it.path } }
    val shelfCandidates = remember(tasks, shelfSet) {
        tasks.filter {
            it.status == DownloadEntity.STATUS_COMPLETED && it.localPath.isNotBlank() &&
                it.fileName.substringAfterLast(".").let { ext -> ext.lowercase() in EBOOK_EXTS }
        }
    }
    var shelfIgnored by remember { mutableStateOf(false) }
    // 用 worker 内存直供的实时进度/状态覆盖 Room 值（下载中检测不到状态/完成延迟的修复）。
    // derivedStateOf：只有合并结果真的变化才产生新 List，避免每次 recomposition 都为
    // 每个任务 copy 新对象，进而让 LazyColumn 的 itemContent 全量重组。
    val liveTasks by remember {
        derivedStateOf {
            tasks.map { t ->
                val live = CalmDownloadWorker.liveProgress[t.id]
                val liveStatus = CalmDownloadWorker.liveStatus[t.id]
                // 以 Room 为准的终态优先：worker 内存表是「实时覆盖」，但它只在任务运行期间有意义。
                // 2026-12-05 MuMu 回归修正：原实现无条件用内存表覆盖，任务结束后残留的旧表项
                // 会把「已完成/已暂停」盖回「下载中」，用户看到进度回退、按钮也不对。
                if (t.status == DownloadEntity.STATUS_COMPLETED) t
                else if (live == null && liveStatus == null) t
                else t.copy(
                    downloadedBytes = live?.first ?: t.downloadedBytes,
                    totalSize = live?.second?.takeIf { it > 0 } ?: t.totalSize,
                    status = liveStatus ?: t.status
                )
            }
        }
    }

    // 网速刷新：原用顶层 speedTick 计数，导致整页每秒重组。
    // 改为仅承载「id -> 网速」的 SnapshotStateMap，由行内读取，只有下载中的行会重组。
    val speedSnapshot = remember { androidx.compose.runtime.mutableStateMapOf<Long, Long>() }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            for ((id, v) in CalmDownloadWorker.speedMap) {
                if (speedSnapshot[id] != v) speedSnapshot[id] = v
            }
            // 清理已结束的任务，避免 map 无限增长
            speedSnapshot.keys.retainAll(CalmDownloadWorker.speedMap.keys.toSet())
        }
    }

    // 批量多选
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showBatchDelete by remember { mutableStateOf(false) }
    // 默认不勾选「同时删除本地文件」：删除记录不应默认波及不可恢复的本地文件
    var batchDeleteFiles by remember { mutableStateOf(false) }
    var deleteConfirm by remember { mutableStateOf<DownloadEntity?>(null) }
    var deleteConfirmFiles by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        // 顶部栏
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
                text = "下载中心",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (mainTab == 0) {
                IconButton(onClick = { showNewDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = "新建下载")
                }
            }
            IconButton(onClick = { showSpeedLimit = true }) {
                Icon(CalmIcons.Speed, contentDescription = "下载限速", Modifier.size(20.dp))
            }
            // 限速档位离开弹窗后也要可见（P2 状态不可见）
            if (speedLimitKbps > 0) {
                Text(
                    text = "${speedLimitKbps}K/s",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(onClick = { showKeepAlive = true }) {
                Icon(CalmIcons.Shield, contentDescription = "后台保活设置", Modifier.size(20.dp))
            }
        }

        // 主标签页：下载中 / 已完成 / 文件管理 / 书架
        TabRow(selectedTabIndex = mainTab) {
            Tab(selected = mainTab == 0, onClick = { mainTab = 0 }, text = { Text("下载中") })
            Tab(selected = mainTab == 1, onClick = { mainTab = 1 }, text = { Text("已完成") })
            Tab(selected = mainTab == 2, onClick = { mainTab = 2 }, text = { Text("文件管理") })
            Tab(selected = mainTab == 3, onClick = { mainTab = 3 }, text = { Text("书架") })
        }

        val activeTasks = liveTasks.filter { it.status != DownloadEntity.STATUS_COMPLETED }
        val doneTasks = liveTasks.filter { it.status == DownloadEntity.STATUS_COMPLETED }

        when (mainTab) {
            2 -> FileManagerScreen(
                onClose = {},
                onOpenNovel = { f -> onOpenFile(f, false) },
                onOpenComic = { f -> onOpenFile(f, true) },
                embedded = true
            )
            3 -> BookshelfScreen(
                onClose = {},
                onOpenComic = { book -> onOpenComic(java.io.File(book.path), book.lastPosition) },
                onOpenNovel = { book -> onOpenNovel(java.io.File(book.path), book.lastChapter) },
                embedded = true
            )
            else -> {
        // 「下载 → 书架」闭环：已完成但还没入架的电子书，提示一键加入书架
        // （shelfCandidates 原实现只算不渲染，提示从未出现过）
        if (mainTab == 1 && !shelfIgnored) {
            val pending = shelfCandidates.filter { it.localPath !in shelfSet }
            if (pending.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "${pending.size} 本电子书可加入书架",
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            scope.launch {
                                pending.forEach { task ->
                                    com.example.calm.reader.BookshelfStore.addBook(
                                        context,
                                        com.example.calm.reader.ShelfBook(
                                            path = task.localPath,
                                            name = task.fileName,
                                            type = com.example.calm.reader.BookshelfStore.TYPE_NOVEL
                                        )
                                    )
                                }
                                shelfIgnored = true
                                Toast.makeText(context, "已加入书架", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("一键加入", fontSize = 12.sp) }
                        IconButton(onClick = { shelfIgnored = true }) {
                            Icon(Icons.Default.Close, contentDescription = "忽略", Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
        // 批量多选操作栏：控件多，改为两行——首行「已选/全选/反选/关闭」，次行是具体动作
        if (selected.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "已选 ${selected.size}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            val list = if (mainTab == 0) activeTasks else doneTasks
                            selected = list.map { it.id }.toSet()
                        }) { Text("全选", fontSize = 12.sp) }
                        TextButton(onClick = {
                            val list = if (mainTab == 0) activeTasks else doneTasks
                            selected = list.map { it.id }.filterNot { it in selected }.toSet()
                        }) { Text("反选", fontSize = 12.sp) }
                        IconButton(onClick = { selected = emptySet() }) {
                            Icon(Icons.Default.Close, contentDescription = "取消多选", Modifier.size(16.dp))
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(bottom = 2.dp)
                    ) {
                        TextButton(onClick = {
                            selected.forEach { DownloadManager.resumeDownload(it) }
                            selected = emptySet()
                        }) { Text("开始", fontSize = 12.sp) }
                        TextButton(onClick = {
                            selected.forEach { DownloadManager.pauseDownload(it) }
                            selected = emptySet()
                        }) { Text("暂停", fontSize = 12.sp) }
                        TextButton(onClick = {
                            DownloadManager.prioritize(selected.toList())
                            selected = emptySet()
                        }) {
                            Icon(CalmIcons.VerticalAlignTop, contentDescription = null, Modifier.size(16.dp))
                            Text("置顶", fontSize = 12.sp)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { showBatchDelete = true }) {
                            Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }

        if ((mainTab == 0 && activeTasks.isEmpty()) || (mainTab == 1 && doneTasks.isEmpty())) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (mainTab == 0) "暂无进行中的下载任务" else "暂无已完成的下载",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        } else {
            val list = if (mainTab == 0) activeTasks else doneTasks
            // 按文件类型分组（视频/音频/图片/文档/压缩包/安装包/其他）
            val grouped = remember(list) { groupByType(list) }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                downloadTypeOrder.forEach { type ->
                    val group = grouped[type.label] ?: return@forEach
                    item(key = "header_" + type.label) {
                        Text(
                            text = type.label + " · " + group.size,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    items(group, key = { it.id }) { task ->
                        // 只订阅本行网速：其他行与页面级 UI 不再每秒重组
                        val speed = speedSnapshot[task.id] ?: 0L
                        DownloadItemRow(
                            task = task,
                            speedBytesPerSec = speed,
                            isSelected = task.id in selected,
                            multiSelectMode = selected.isNotEmpty(),
                        onClick = {
                            if (selected.isNotEmpty()) {
                                selected = if (task.id in selected) selected - task.id else selected + task.id
                            } else if (task.status == DownloadEntity.STATUS_COMPLETED) {
                                // 单击打开：全部类型 Calm 内部处理，仅安装包调系统安装器
                                val ext = task.fileName.substringAfterLast('.', "").lowercase()
                                when {
                                    isPlayable(task) -> playingVideo = task
                                    ext in com.example.calm.files.ArchiveHelper.imageExtensions ->
                                        showImagePreview = java.io.File(task.localPath)
                                    ext == "pdf" -> showPdfPreview = java.io.File(task.localPath)
                                    ext in setOf("txt", "epub", "umd", "jar", "mobi", "azw3", "md", "docx", "pptx") ->
                                        onOpenNovel(java.io.File(task.localPath), 0)
                                    ext in setOf("zip", "cbz", "rar", "7z") -> showArchivePreview = java.io.File(task.localPath)
                                    ext == "apk" -> openFileWithSystem(context, java.io.File(task.localPath), task.fileName)
                                    else -> openFileWithSystem(context, java.io.File(task.localPath), task.fileName)
                                }
                            }
                        },
                            onLongClick = {
                                selected = if (task.id in selected) selected - task.id else selected + task.id
                            },
                            onPause = { DownloadManager.pauseDownload(task.id) },
                            onResume = { DownloadManager.resumeDownload(task.id) },
                            onDelete = { deleteConfirm = task }
                        )
                    }
                }
            }
        }
            }
        }
    }

    // 新建下载弹窗（aria2 化：支持 .metalink 与多镜像多行输入）
    if (showNewDialog) {
        var urlInput by remember { mutableStateOf("") }
        var nameInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewDialog = false },
            title = { Text("新建下载") },
            text = {
                Column {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("下载链接（直链/.m3u8/.metalink）") },
                        placeholder = { Text("第一行为主链接\n其余行=备用镜像（多镜像同时下载）") },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("文件名（留空自动识别）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = urlInput.lines().any { it.trim().startsWith("http") },
                    onClick = {
                        val lines = urlInput.lines().map { it.trim() }.filter { it.startsWith("http") }
                        val primary = lines.first()
                        DownloadManager.enqueueDownload(
                            primary,
                            nameInput.trim().ifBlank { null },
                            mirrors = lines.drop(1)
                        )
                        showNewDialog = false
                    }
                ) { Text("开始下载") }
            },
            dismissButton = {
                TextButton(onClick = { showNewDialog = false }) { Text("取消") }
            }
        )
    }

    // 播放已完成视频
    playingVideo?.let { task ->
        CalmVideoPlayerScreen(
            videoUrl = Uri.fromFile(File(task.localPath)).toString(),
            videoTitle = task.fileName,
            onBack = { playingVideo = null }
        )
    }

    // 后台保活状态面板

    // 下载限速设置（功能清单 #16：全局限速，多任务共享令牌桶）
    if (showSpeedLimit) {
        val options = listOf(0 to "不限速", 128 to "128 KB/s", 512 to "512 KB/s", 1024 to "1 MB/s", 2048 to "2 MB/s", 4096 to "4 MB/s")
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showSpeedLimit = false },
            title = { Text("下载限速") },
            text = {
                Column {
                    Text(
                        "当前：" + (speedLimitKbps.takeIf { it > 0 }?.let { "$it KB/s" } ?: "不限速"),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    options.forEach { (kbps, label) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch { DownloadSettings.saveSpeedLimit(context, kbps) }
                                    showSpeedLimit = false
                                }
                                .padding(vertical = 10.dp)
                        ) {
                            androidx.compose.material3.RadioButton(
                                selected = speedLimitKbps == kbps,
                                onClick = {
                                    scope.launch { DownloadSettings.saveSpeedLimit(context, kbps) }
                                    showSpeedLimit = false
                                }
                            )
                            Text(label, fontSize = 14.sp)
                        }
                    }
                    Text(
                        "限速对全部下载任务生效（多任务共享带宽预算）",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showSpeedLimit = false }) { Text("关闭") } }
        )
    }

    if (showKeepAlive) {
        KeepAliveStatusSheet(onDismiss = { showKeepAlive = false })
    }

    // 单个任务删除确认（勾选是否删除本地文件）
    deleteConfirm?.let { task ->
        BatchDeleteDialog(
            count = 1,
            deleteFiles = deleteConfirmFiles,
            onDeleteFilesChange = { deleteConfirmFiles = it },
            onConfirm = {
                DownloadManager.deleteDownload(task.id, deleteConfirmFiles)
                deleteConfirm = null
            },
            onDismiss = { deleteConfirm = null }
        )
    }

    // 批量删除确认
    if (showBatchDelete) {
        BatchDeleteDialog(
            count = selected.size,
            deleteFiles = batchDeleteFiles,
            onDeleteFilesChange = { batchDeleteFiles = it },
            onConfirm = {
                selected.forEach { DownloadManager.deleteDownload(it, batchDeleteFiles) }
                selected = emptySet()
                showBatchDelete = false
            },
            onDismiss = { showBatchDelete = false }
        )
    }

    // 图片预览（Calm 内部）
    showImagePreview?.let { file ->
        com.example.calm.files.ImagePreviewOverlay(
            images = listOf(file),
            startIndex = 0,
            onDismiss = { showImagePreview = null }
        )
    }

    // 压缩包免解压预览（Calm 内部）
    showArchivePreview?.let { archive ->
        com.example.calm.files.ArchiveBrowserOverlay(
            archive = archive,
            onDismiss = { showArchivePreview = null },
            onExtracted = {}
        )
    }

    // PDF 预览（Calm 内部，与文件管理保持同一查看器；不再误走漫画阅读器）
    showPdfPreview?.let { file ->
        com.example.calm.files.PdfViewerOverlay(
            file = file,
            onDismiss = { showPdfPreview = null }
        )
    }
}

// ================= 批量删除确认（勾选是否删除本地文件） =================
@Composable
private fun BatchDeleteDialog(
    count: Int,
    deleteFiles: Boolean,
    onDeleteFilesChange: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除 $count 个任务") },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = deleteFiles, onCheckedChange = onDeleteFilesChange)
                Text("同时删除已下载的本地文件", fontSize = 13.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

// ================= 单个任务行 =================
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadItemRow(
    task: DownloadEntity,
    speedBytesPerSec: Long,
    isSelected: Boolean,
    multiSelectMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = task.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (task.isM3u8) {
                    Text(
                        text = "m3u8",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
                // aria2 化角标：多镜像 / 多连接分段
                if (task.mirrorCount() > 1) {
                    Text(
                        text = "${task.mirrorCount()}镜像",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
                if (task.segmentState.isNotBlank()) {
                    Text(
                        text = "多连接",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
                if (task.priority >= 1) {
                    Text(
                        text = "置顶",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
                if (multiSelectMode && isSelected) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = "已选中",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 6.dp).size(18.dp)
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            when (task.status) {
                DownloadEntity.STATUS_COMPLETED -> {
                    Text(
                        text = "已完成 · ${Formatters.bytes(task.totalSize)}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                DownloadEntity.STATUS_FAILED -> {
                    Text(
                        text = "下载失败",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                else -> {
                    // 进度条（m3u8 进行中按切片数计进度）+ 百分比
                    val fraction = if (task.totalSize > 0) {
                        (task.downloadedBytes.toFloat() / task.totalSize).coerceIn(0f, 1f)
                    } else 0f
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                        strokeCap = androidx.compose.ui.graphics.StrokeCap.Round
                    )
                    Spacer(Modifier.height(4.dp))
                    val percent = (fraction * 100).toInt()
                    val detail = if (task.isM3u8) {
                        "切片 ${task.downloadedBytes}/${task.totalSize} · ${percent}% · ${statusText(task.status)}"
                    } else {
                        val speed = if (task.status == DownloadEntity.STATUS_DOWNLOADING && speedBytesPerSec > 0) {
                            " · ${Formatters.bytes(speedBytesPerSec)}/s"
                        } else ""
                        "${Formatters.bytes(task.downloadedBytes)}/" +
                            (if (task.totalSize > 0) Formatters.bytes(task.totalSize) else "未知大小") +
                            " · ${percent}% · ${statusText(task.status)}$speed"
                    }
                    Text(text = detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                }
            }

            Spacer(Modifier.height(4.dp))

            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                // 暂停（等待/下载中）
                if (task.status == DownloadEntity.STATUS_WAITING ||
                    task.status == DownloadEntity.STATUS_DOWNLOADING
                ) {
                    IconButton(onClick = onPause) {
                        Icon(CalmIcons.Pause, contentDescription = "暂停", Modifier.size(20.dp))
                    }
                }
                // 继续（暂停/失败）
                if (task.status == DownloadEntity.STATUS_PAUSED ||
                    task.status == DownloadEntity.STATUS_FAILED
                ) {
                    IconButton(onClick = onResume) {
                        Icon(Icons.Default.Refresh, contentDescription = "继续", Modifier.size(20.dp))
                    }
                }
                // 播放（已完成视频）
                if (task.status == DownloadEntity.STATUS_COMPLETED && isPlayable(task)) {
                    IconButton(onClick = onClick) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "播放", Modifier.size(20.dp))
                    }
                }
                // 删除
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "删除",
                        Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

private fun statusText(status: Int): String = when (status) {
    DownloadEntity.STATUS_WAITING -> "等待中"
    DownloadEntity.STATUS_DOWNLOADING -> "下载中"
    DownloadEntity.STATUS_PAUSED -> "已暂停"
    DownloadEntity.STATUS_FAILED -> "失败"
    DownloadEntity.STATUS_COMPLETED -> "已完成"
    else -> "未知"
}

/**
 * 能否用内置播放器播放。
 *
 * 用 FileTypes.playable 而不是 FileTypes.video：`.mpd`（DASH 清单）在分类上算视频，
 * 但项目没有 media3-exoplayer-dash 依赖，交给播放器必然失败。m3u8 任务完成后合并为 mp4，仍可播。
 */
private fun isPlayable(task: DownloadEntity): Boolean =
    task.isM3u8 || com.example.calm.core.FileTypes.isPlayable(task.fileName)

/** 已完成文件用系统应用打开（FileProvider 安全 URI），无应用时提示 */
private fun openFileWithSystem(context: android.content.Context, file: java.io.File, name: String) {
    runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "com.example.calm.fileprovider", file)
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = when (ext) {
            "pdf" -> "application/pdf"
            "txt" -> "text/plain"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "apk" -> "application/vnd.android.package-archive"
            "zip" -> "application/zip"
            in setOf("doc", "docx") -> "application/msword"
            in setOf("xls", "xlsx") -> "application/vnd.ms-excel"
            else -> "*/*"
        }
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }.onFailure {
        Toast.makeText(context, "没有可以打开此文件的应用", Toast.LENGTH_SHORT).show()
    }
}

// ================= 文件类型分组 =================

private data class DownloadType(val label: String, val exts: Set<String>)

private val downloadTypeOrder = listOf(
    DownloadType("视频", setOf("mp4", "mkv", "webm", "avi", "mov", "flv", "ts", "m4v", "m3u8")),
    DownloadType("音频", setOf("mp3", "m4a", "aac", "wav", "ogg", "flac")),
    DownloadType("图片", setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")),
    DownloadType("文档", setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "epub")),
    DownloadType("压缩包", setOf("zip", "rar", "7z", "gz", "tar", "cbz")),
    DownloadType("安装包", setOf("apk"))
)

/** 按扩展名归类下载任务（组顺序固定，未匹配归入「其他」） */
private fun groupByType(tasks: List<DownloadEntity>): Map<String, List<DownloadEntity>> {
    val groups = linkedMapOf<String, MutableList<DownloadEntity>>()
    val others = mutableListOf<DownloadEntity>()
    tasks.forEach { task ->
        val ext = task.fileName.substringAfterLast('.', "").lowercase()
        val type = downloadTypeOrder.firstOrNull { ext in it.exts }
        if (type != null) {
            groups.getOrPut(type.label) { mutableListOf() }.add(task)
        } else {
            others.add(task)
        }
    }
    val ordered = linkedMapOf<String, List<DownloadEntity>>()
    downloadTypeOrder.forEach { type ->
        groups[type.label]?.let { ordered[type.label] = it.sortedByDescending { t -> t.priority } }
    }
    if (others.isNotEmpty()) ordered["其他"] = others
    return ordered
}



/** 下载中心的进入意图：主页快捷入口可指定初始 Tab（一次性消费） */
object DownloadCenterEntry {
    private var pendingTab: Int? = null

    fun requestTab(tab: Int) { pendingTab = tab }

    fun consumeInitialTab(): Int {
        val t = pendingTab ?: 0
        pendingTab = null
        return t
    }
}
