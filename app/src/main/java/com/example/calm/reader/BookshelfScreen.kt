package com.example.calm.reader

import com.example.calm.ui.icons.CalmIcons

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

/** 书架条目 */
data class ShelfBook(
    val path: String,             // 文件/文件夹绝对路径
    val name: String,
    val type: String,             // "novel" | "comic"
    val lastChapter: Int = 0,     // 小说：章节序号
    val lastPosition: Int = 0,    // 漫画：页序号
    val addedAt: Long = System.currentTimeMillis()
)

/** 书架持久化（DataStore + org.json，key: books_json） */
object BookshelfStore {
    const val TYPE_NOVEL = "novel"
    const val TYPE_COMIC = "comic"
    const val TYPE_DOC = "doc"   // PDF 等文档（跨格式统一书架，功能清单 #14）

    private val Context.bookshelfStore by preferencesDataStore(name = "calm_bookshelf")
    private val KEY_BOOKS = stringPreferencesKey("books_json")

    fun booksFlow(context: Context): Flow<List<ShelfBook>> =
        context.applicationContext.bookshelfStore.data.map { prefs -> decode(prefs[KEY_BOOKS]) }

    suspend fun currentBooks(context: Context): List<ShelfBook> =
        booksFlow(context).first()

    /** 添加（按路径去重，已存在则忽略） */
    suspend fun addBook(context: Context, book: ShelfBook) {
        context.applicationContext.bookshelfStore.edit { prefs ->
            val list = decode(prefs[KEY_BOOKS]).filterNot { it.path == book.path }
            prefs[KEY_BOOKS] = encode(list + book)
        }
    }

    suspend fun removeBook(context: Context, path: String) {
        context.applicationContext.bookshelfStore.edit { prefs ->
            prefs[KEY_BOOKS] = encode(decode(prefs[KEY_BOOKS]).filterNot { it.path == path })
        }
    }

    /** 更新阅读进度 */
    suspend fun updateProgress(context: Context, path: String, lastChapter: Int, lastPosition: Int) {
        context.applicationContext.bookshelfStore.edit { prefs ->
            val updated = decode(prefs[KEY_BOOKS]).map {
                if (it.path == path) it.copy(lastChapter = lastChapter, lastPosition = lastPosition) else it
            }
            prefs[KEY_BOOKS] = encode(updated)
        }
    }

    private fun encode(books: List<ShelfBook>): String {
        val array = JSONArray()
        books.forEach { b ->
            array.put(
                JSONObject()
                    .put("path", b.path)
                    .put("name", b.name)
                    .put("type", b.type)
                    .put("lastChapter", b.lastChapter)
                    .put("lastPosition", b.lastPosition)
                    .put("addedAt", b.addedAt)
            )
        }
        return array.toString()
    }

    private fun decode(json: String?): List<ShelfBook> = runCatching {
        val array = JSONArray(json ?: "[]")
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            ShelfBook(
                path = o.optString("path"),
                name = o.optString("name"),
                type = o.optString("type", TYPE_NOVEL),
                lastChapter = o.optInt("lastChapter", 0),
                lastPosition = o.optInt("lastPosition", 0),
                addedAt = o.optLong("addedAt", 0L)
            )
        }
    }.getOrDefault(emptyList())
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
    val books by BookshelfStore.booksFlow(context)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var tab by rememberSaveable { mutableIntStateOf(0) } // 0 小说 / 1 漫画
    var showMoreMenu by remember { mutableStateOf(false) }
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
                    text = "书架空空如也\n从「文件管理」打开小说或漫画后会自动加入书架",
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
            var deleteFilesChecked by remember(book.path) { mutableStateOf(true) }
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
