package com.example.calm.reader

import com.example.calm.ui.icons.CalmIcons
import com.example.calm.core.BackupSync
import com.example.calm.core.JsonListStore

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete


import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.example.calm.core.rememberFlow

/** 书架条目 */
data class ShelfBook(
    val path: String,             // 文件/文件夹绝对路径
    val name: String,
    val type: String,             // "novel" | "comic"
    val lastChapter: Int = 0,     // 小说：章节序号
    val lastPosition: Int = 0,    // 漫画：页序号
    val addedAt: Long = System.currentTimeMillis(),
    val bookId: String = ""       // 内容指纹（定版 #14 · R6）；空 = 旧数据未回填，用 path 兜底
)

/** 书架持久化（DataStore + org.json，key: books_json）。2026-12-05 迁移到 JsonListStore。 */
object BookshelfStore {
    const val TYPE_NOVEL = "novel"
    const val TYPE_COMIC = "comic"
    const val TYPE_DOC = "doc"   // PDF 等文档（跨格式统一书架，功能清单 #14）

    private val Context.bookshelfStore by preferencesDataStore(name = "calm_bookshelf")

    private val store: JsonListStore<ShelfBook> =
        JsonListStore.fixed(
            storeRef = { it.bookshelfStore },
            keyName = "books_json",
            encode = { b ->
                JSONObject()
                    .put("path", b.path)
                    .put("name", b.name)
                    .put("type", b.type)
                    .put("lastChapter", b.lastChapter)
                    .put("lastPosition", b.lastPosition)
                    .put("addedAt", b.addedAt)
                    .put("bookId", b.bookId)
            },
            decode = { o ->
                ShelfBook(
                    path = o.optString("path"),
                    name = o.optString("name"),
                    type = o.optString("type", TYPE_NOVEL),
                    lastChapter = o.optInt("lastChapter", 0),
                    lastPosition = o.optInt("lastPosition", 0),
                    addedAt = o.optLong("addedAt", 0L),
                    bookId = o.optString("bookId", "")
                )
            }
        )

    fun booksFlow(context: Context): Flow<List<ShelfBook>> = store.flow(context)

    suspend fun currentBooks(context: Context): List<ShelfBook> = store.current(context)

    /**
     * 给无 bookId 的条目回填内容指纹（老数据迁移 + 新增时统一入口）。
     * 漫画文件夹无法哈希（isFile=false），保持空串、退回 path 匹配。
     */
    private fun withFingerprint(book: ShelfBook): ShelfBook =
        if (book.bookId.isNotBlank()) book
        else BookFingerprint.ofPath(book.path).let { fid ->
            if (fid.isBlank()) book else book.copy(bookId = fid)
        }

    /**
     * 判断两个条目是否「同一本书」：bookId 命中优先（内容指纹），
     * 任一 bookId 为空时回退 path 命中（兼容期）。
     */
    private fun sameBook(a: ShelfBook, b: ShelfBook): Boolean =
        (a.bookId.isNotBlank() && a.bookId == b.bookId) ||
            (a.bookId.isBlank() || b.bookId.isBlank()) && a.path == b.path

    /** 添加（按「同一本书」去重，已存在则移除旧的再加，保持「最近添加的排后」） */
    suspend fun addBook(context: Context, book: ShelfBook) {
        val resolved = withFingerprint(book)
        store.edit(context) { list ->
            list.filterNot { sameBook(it, resolved) } + resolved
        }
    }

    /**
     * 打开一本书时把书架条目和磁盘现状对齐，**不新增条目**；返回命中的条目，不在书架上返回 null。
     *
     * 命中方式与进度一致：path 或内容指纹（老数据指纹现场回填）。文件被改名 / 移动后
     * 靠指纹认出，并把条目的 path / name 原地改成新值（保持书架排序，进度、书签身份不动）。
     * 临时阅读（文件管理打开、不入书架）也走这里：书本来就在书架上时进度才续得上。
     */
    suspend fun touchBook(context: Context, path: String, name: String): ShelfBook? =
        withContext(Dispatchers.IO) {
            val fid = BookFingerprint.ofPath(path)
            val hit = currentBooks(context).map { withFingerprint(it) }
                .firstOrNull { it.path == path || (fid.isNotBlank() && it.bookId == fid) }
                ?: return@withContext null
            if (hit.path == path && hit.name == name) return@withContext hit
            val moved = hit.copy(
                path = path,
                name = name,
                bookId = hit.bookId.ifBlank { fid }
            )
            store.edit(context) { list -> list.map { if (sameBook(it, hit)) moved else it } }
            moved
        }

    suspend fun removeBook(context: Context, path: String) {
        store.edit(context) { list ->
            // path 直接命中；或算指纹后与条目 bookId 命中（改名后仍能删对）
            val fid = BookFingerprint.ofPath(path)
            list.filterNot {
                it.path == path || (fid.isNotBlank() && it.bookId == fid)
            }
        }
    }

    /**
     * 整体替换（云端恢复用）：按「同一本书」合并，云端进度更新者优先。
     * 比较方式保持原样：lastChapter * 100000 + lastPosition 大者胜。
     */
    suspend fun replaceAll(context: Context, books: List<ShelfBook>) {
        store.edit(context) { local ->
            val result = local.toMutableList()
            books.forEach { remoteRaw ->
                val remote = withFingerprint(remoteRaw)
                val idx = result.indexOfFirst { sameBook(it, remote) }
                if (idx < 0) {
                    result.add(remote)
                } else {
                    val cur = result[idx]
                    val newer = remote.lastChapter * 100000 + remote.lastPosition >
                        cur.lastChapter * 100000 + cur.lastPosition
                    if (newer) result[idx] = remote.copy(
                        // 保留本地 path（可能已改名），但进度取云端新版
                        path = cur.path.ifBlank { remote.path }
                    )
                }
            }
            result
        }
    }

    /** 更新阅读进度（按「同一本书」匹配，改写名/移动后仍能命中） */
    suspend fun updateProgress(context: Context, path: String, lastChapter: Int, lastPosition: Int) {
        val fid = BookFingerprint.ofPath(path)
        store.edit(context) { list ->
            list.map { b ->
                val hit = b.path == path || (fid.isNotBlank() && b.bookId == fid)
                if (hit) b.copy(lastChapter = lastChapter, lastPosition = lastPosition, path = path)
                else b
            }
        }
    }

    /** 保留：DataBackup 依赖这两个方法做 JSON 导出/导入（签名不能改） */
    fun encode(books: List<ShelfBook>): String = store.encodeArray(books)

    fun decode(json: String?): List<ShelfBook> = store.decodeArray(json)
}

/**
 * 书架主页：管理本地导入的小说/漫画与阅读进度记忆
 * - 从文件管理打开小说/漫画时自动加入书架
 * - 点击条目继续阅读（自动跳到上次进度）
 */
@Composable
fun BookshelfScreen(
    onClose: () -> Unit,
    onOpenComic: (ShelfBook) -> Unit,
    onOpenNovel: (ShelfBook) -> Unit,
    embedded: Boolean = false
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val books by rememberFlow(context) { BookshelfStore.booksFlow(it) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var tab by rememberSaveable { mutableIntStateOf(0) } // 0 小说 / 1 漫画
    var showMoreMenu by remember { mutableStateOf(false) }
    var showCloudSync by remember { mutableStateOf(false) }
    var pickMode by remember { mutableStateOf<String?>(null) } // "novel" | "comic" | "doc"
    var deleteTarget by remember { mutableStateOf<ShelfBook?>(null) }
    var deleteFilesChecked by remember { mutableStateOf(true) }

    // 删除：二次确认（可选同时删除本地文件）
    fun confirmDelete(book: ShelfBook, deleteFiles: Boolean) {
        scope.launch {
            withContext(Dispatchers.IO) {
                if (deleteFiles) java.io.File(book.path).deleteRecursively()
            }
            BookshelfStore.removeBook(context, book.path)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp)
        ) {
            if (!embedded) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            }
            Text(
                text = "书架（${books.size}）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Box {
                IconButton(onClick = { showMoreMenu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "更多")
                }
                DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("进度云同步(WebDAV)") },
                        leadingIcon = { Icon(CalmIcons.CloudDownload, contentDescription = null, Modifier.size(18.dp)) },
                        onClick = {
                            showMoreMenu = false
                            showCloudSync = true
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("添加本地电子书") },
                        leadingIcon = { Icon(CalmIcons.MenuBook, contentDescription = null, Modifier.size(18.dp)) },
                        onClick = {
                            showMoreMenu = false
                            pickMode = "novel"
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("添加本地文档(PDF)") },
                        onClick = {
                            showMoreMenu = false
                            pickMode = "doc"
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("添加本地漫画") },
                        leadingIcon = { Icon(CalmIcons.Image, contentDescription = null, Modifier.size(18.dp)) },
                        onClick = {
                            showMoreMenu = false
                            pickMode = "comic"
                        }
                    )
                }
            }
        }

        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("小说") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("漫画") })
            Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("文档") })
        }

        val filtered = books.filter {
            when (tab) {
                0 -> it.type == BookshelfStore.TYPE_NOVEL
                1 -> it.type == BookshelfStore.TYPE_COMIC
                else -> it.type == BookshelfStore.TYPE_DOC
            }
        }

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "书架空空如也\n点右上角「⋮」添加本地电子书、文档或漫画",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                items(filtered.size, key = { filtered[it].path }) { index ->
                    val book = filtered[index]
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (book.type == BookshelfStore.TYPE_NOVEL) {
                                    onOpenNovel(book)
                                } else {
                                    // comic 与 doc(PDF) 都走页渲染器,进度均存 lastPosition
                                    onOpenComic(book)
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Icon(
                            if (book.type == BookshelfStore.TYPE_COMIC) {
                                CalmIcons.Image
                            } else {
                                CalmIcons.MenuBook
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = book.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val progress = if (book.type == BookshelfStore.TYPE_NOVEL) {
                                if (book.lastChapter > 0) "上次读到第 ${book.lastChapter + 1} 章" else "尚未阅读"
                            } else {
                                if (book.lastPosition > 0) "上次读到第 ${book.lastPosition + 1} 页" else "尚未阅读"
                            }
                            Text(
                                text = progress,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        IconButton(onClick = { deleteTarget = book }) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "删除",
                                Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }

        // 删除二次确认弹窗
        deleteTarget?.let { book ->
            // 默认不勾选：避免「删书架条目」顺带把本地文件也删掉（不可恢复，误删风险高）
            var deleteFilesChecked by remember(book.path) { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { deleteTarget = null },
                title = { Text("删除「${book.name}」") },
                text = {
                    Column {
                        Text("将把该条目移出书架。", fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = deleteFilesChecked, onCheckedChange = { deleteFilesChecked = it })
                            Text(
                                text = "同时删除本地文件/文件夹（不可恢复）",
                                fontSize = 12.sp
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDelete(book, deleteFilesChecked)
                        deleteTarget = null
                    }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = { deleteTarget = null }) { Text("取消") }
                }
            )
        }
    }

    // 添加本地电子书 / 漫画（内嵌文件选择器）
    if (showCloudSync) {
        CloudSyncSheet(
            context = context,
            onDismiss = { showCloudSync = false }
        )
    }

    pickMode?.let { mode ->
        com.example.calm.files.FilePickerDialog(
            allowDirectories = mode == "comic",
            fileFilter = { file ->
                when (mode) {
                    "novel" -> file.isDirectory || file.extension.lowercase() in setOf("txt", "epub", "umd", "jar", "mobi", "azw3", "docx", "pptx")
                    "doc" -> file.isDirectory || file.extension.lowercase() == "pdf"
                    else -> file.isDirectory || file.extension.lowercase() in setOf("zip", "cbz")
                }
            },
            onPicked = { file ->
                scope.launch {
                    BookshelfStore.addBook(
                        context,
                        ShelfBook(
                            path = file.absolutePath,
                            name = file.name,
                            type = mode
                        )
                    )
                }
                pickMode = null
            },
            onDismiss = { pickMode = null }
        )
    }
}

/**
 * 进度云同步面板（功能清单 #4）：WebDAV 配置 + 上传/拉取。
 * 上传 = 书架 + 书签/划线 + 阅读排版；拉取 = 降级合并（本地进度更新者优先）。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CloudSyncSheet(context: android.content.Context, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val saved by rememberFlow(context) { CloudSync.configFlow(it) }.collectAsState(initial = WebDavConfig())
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var dir by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var lastSync by remember { mutableStateOf("") }
    val autoDays by rememberFlow(context) { BackupSync.intervalFlow(it) }.collectAsState(initial = 0)

    LaunchedEffect(saved) {
        if (saved.url.isNotBlank() && url.isBlank()) {
            url = saved.url; user = saved.user; pass = saved.pass; dir = saved.dir
        }
    }
    LaunchedEffect(Unit) {
        CloudSync.lastSyncFlow(context).collect { lastSync = it }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("数据云同步（WebDAV）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "通过 WebDAV 备份书签/历史/设置/阅读进度（坚果云默认可用，Nextcloud/群晖均可）",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
            )
            OutlinedTextField(
                value = url, onValueChange = { url = it }, singleLine = true,
                label = { Text("WebDAV 地址") },
                placeholder = { Text("坚果云：https://dav.jianguoyun.com/dav/") },
                modifier = Modifier.fillMaxWidth()
            )
            Row(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = user, onValueChange = { user = it }, singleLine = true,
                    label = { Text("账号") }, modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = pass, onValueChange = { pass = it }, singleLine = true,
                    label = { Text("密码") }, modifier = Modifier.weight(1f)
                )
            }
            OutlinedTextField(
                value = dir, onValueChange = { dir = it }, singleLine = true,
                label = { Text("远程目录") },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
            Text("自动备份频率", fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                listOf(0 to "手动", 1 to "每天", 3 to "每3天", 7 to "每周", 15 to "每15天", 30 to "每月")
                    .forEach { (d, label) ->
                        FilterChip(
                            selected = autoDays == d,
                            onClick = { scope.launch { BackupSync.saveInterval(context, d) } },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
            }
            Row(modifier = Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy && url.isNotBlank(),
                    onClick = {
                        scope.launch {
                            busy = true; result = null
                            result = runCatching {
                                val cfg = WebDavConfig(url, user, pass, dir.ifBlank { "calm" })
                                CloudSync.saveConfig(context, cfg)
                                CloudSync.push(context, cfg)
                            }.getOrElse { "上传失败:" + (it.message ?: it.javaClass.simpleName) }
                            busy = false
                        }
                    }
                ) { Text(if (busy) "处理中…" else "上传") }
                OutlinedButton(
                    enabled = !busy && url.isNotBlank(),
                    onClick = {
                        scope.launch {
                            busy = true; result = null
                            result = runCatching {
                                val cfg = WebDavConfig(url, user, pass, dir.ifBlank { "calm" })
                                CloudSync.saveConfig(context, cfg)
                                CloudSync.pullAndMerge(context, cfg)
                            }.getOrElse { "拉取失败:" + (it.message ?: it.javaClass.simpleName) }
                            busy = false
                        }
                    }
                ) { Text("拉取合并") }
            }
            result?.let {
                Text(
                    it,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 10.dp),
                    color = if (it.contains("失败")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }
            if (lastSync.isNotBlank()) {
                Text(
                    "上次同步:$lastSync",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 6.dp, bottom = 24.dp)
                )
            } else {
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
