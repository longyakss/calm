package com.example.calm.browser

import com.example.calm.core.ThreadSafeDate

import com.example.calm.ui.icons.CalmIcons

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack

import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete

import androidx.compose.material.icons.filled.Edit

import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.example.calm.core.rememberFlow


/**
 * 书签列表：按文件夹分组展示
 * - 单击：主页时当前页加载，非主页时新建标签页加载（回调由上层决定）
 * - 条目尾部 ⋮ 标记：后台打开 / 新标签页打开 / 编辑 / 同步到主页 / 删除
 */
@Composable
fun BookmarkScreen(
    onClose: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenNewTab: (String) -> Unit = onOpenUrl,
    onOpenBackground: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bookmarks by rememberFlow(context) { BookmarkHistoryStore.bookmarksFlow(it) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var menuTarget by remember { mutableStateOf<BookmarkItem?>(null) }
    var editorTarget by remember { mutableStateOf<BookmarkItem?>(null) }
    // 删除书签二次确认（与「历史记录清空」保持一致的确认语义）
    var deleteTarget by remember { mutableStateOf<BookmarkItem?>(null) }

    val groups = remember(bookmarks) { bookmarks.groupBy { it.folder }.toList() }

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
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                text = "书签（${bookmarks.size}）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
        }

        if (bookmarks.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = "暂无书签\n浏览网页时点击网址栏旁的 ⭐ 即可收藏",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(vertical = 4.dp)) {
                groups.forEach { (folder, items) ->
                    if (groups.size > 1 || folder.isNotBlank()) {
                        item(key = "folder_" + folder) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    CalmIcons.Folder,
                                    contentDescription = null,
                                    Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = folder.ifBlank { "未分组" },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                    items(items, key = { it.url }) { item ->
                        BookmarkRow(
                            item = item,
                            onClick = { onOpenUrl(item.url) },
                            onMenu = { menuTarget = item }
                        )
                    }
                }
            }
        }
    }

    // 条目操作菜单（⋮ 标记）
    menuTarget?.let { item ->
        DropdownMenu(expanded = true, onDismissRequest = { menuTarget = null }) {
            DropdownMenuItem(
                text = { Text("后台打开", fontSize = 13.sp) },
                leadingIcon = { Icon(CalmIcons.Folder, contentDescription = null, Modifier.size(16.dp)) },
                onClick = {
                    menuTarget = null
                    onOpenBackground(item.url)
                    Toast.makeText(context, "已在后台标签页打开", Toast.LENGTH_SHORT).show()
                }
            )
            DropdownMenuItem(
                text = { Text("新标签页打开", fontSize = 13.sp) },
                leadingIcon = {
                    Icon(CalmIcons.OpenInNew, contentDescription = null, Modifier.size(16.dp))
                },
                onClick = {
                    menuTarget = null
                    onOpenNewTab(item.url)
                }
            )
            DropdownMenuItem(
                text = { Text("编辑", fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, Modifier.size(16.dp)) },
                onClick = {
                    menuTarget = null
                    editorTarget = item
                }
            )
            // 同步到主页 / 取消同步：原来只能加不能撤
            val quickSites by rememberFlow(context) { BookmarkHistoryStore.quickSitesFlow(it) }
                .collectAsStateWithLifecycle(initialValue = emptyList())
            val syncedHome = quickSites.any { it.url == item.url }
            DropdownMenuItem(
                text = { Text(if (syncedHome) "取消主页同步" else "同步到主页") },
                leadingIcon = { Icon(Icons.Default.Home, contentDescription = null, Modifier.size(16.dp)) },
                onClick = {
                    menuTarget = null
                    scope.launch {
                        if (syncedHome) {
                            BookmarkHistoryStore.removeQuickSite(context, item.url)
                            Toast.makeText(context, "已取消主页同步", Toast.LENGTH_SHORT).show()
                        } else {
                            BookmarkHistoryStore.addQuickSite(
                                context,
                                item.title.ifBlank { item.url },
                                item.url
                            )
                            Toast.makeText(context, "已同步到主页常用网站", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
            DropdownMenuItem(
                text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                leadingIcon = {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = null,
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                },
                onClick = {
                    menuTarget = null
                    deleteTarget = item
                }
            )
        }
    }

    // 书签编辑页（全屏新页面）
    editorTarget?.let { item ->
        BookmarkEditorScreen(
            item = item,
            onClose = { editorTarget = null },
            onSaved = { saved, syncToHome ->
                // 原子更新在外层作用域执行（编辑器销毁不影响保存）
                scope.launch {
                    BookmarkHistoryStore.updateBookmark(context, item.url, saved)
                    if (syncToHome) {
                        BookmarkHistoryStore.addQuickSite(
                            context,
                            saved.title.ifBlank { saved.url },
                            saved.url
                        )
                    }
                }
                editorTarget = null
            }
        )
    }

    // 删除书签二次确认
    deleteTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除书签") },
            text = {
                Text(
                    "确定删除「${item.title.ifBlank { item.url }}」？删除后不可恢复。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val url = item.url
                    deleteTarget = null
                    scope.launch {
                        BookmarkHistoryStore.removeBookmark(context, url)
                        Toast.makeText(context, "已删除书签", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            }
        )
    }
}

// ================= 书签编辑页（全屏新页面） =================
@Composable
private fun BookmarkEditorScreen(
    item: BookmarkItem,
    onClose: () -> Unit,
    onSaved: (BookmarkItem, syncToHome: Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allFolders = rememberFlow(context) { BookmarkHistoryStore.bookmarksFlow(it) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
        .value
        .map { it.folder }
        .filter { it.isNotBlank() }
        .distinct()

    var title by remember { mutableStateOf(TextFieldValue(item.title)) }
    var url by remember { mutableStateOf(TextFieldValue(item.url)) }
    var syncToHome by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf(TextFieldValue(item.folder)) }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .statusBarsPadding()
        ) {
            // 顶部：左上返回 / 标题 / 右上完成
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                Text(
                    text = "编辑书签",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = {
                    val saved = item.copy(
                        title = title.text.trim(),
                        url = url.text.trim(),
                        folder = folder.text.trim()
                    )
                    // 只回调外部保存（外部作用域存活），编辑器随即销毁
                    onSaved(saved, syncToHome)
                }) { Text("完成", fontWeight = FontWeight.Bold) }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // 编辑图标
                Icon(
                    Icons.Default.Star,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .size(64.dp)
                        .padding(8.dp)
                )
                Text(
                    text = item.url,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 16.dp)
                )

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("标题") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .cursorJumpKeys({ title }) { title = it }
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("网址") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .cursorJumpKeys({ url }) { url = it }
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("同步到主页", fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Switch(checked = syncToHome, onCheckedChange = { syncToHome = it })
                }
                Text(
                    text = "开启后该站点会显示在主页常用网站宫格",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))

                // 文件夹
                Text("文件夹", fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
                if (allFolders.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        allFolders.take(4).forEach { f ->
                            FilterChip(
                                selected = folder.text == f,
                                onClick = { folder = TextFieldValue(f) },
                                label = { Text(f, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    label = { Text("文件夹名称（留空 = 未分组）") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .cursorJumpKeys({ folder }) { folder = it }
                )
            }
        }
    }
}

/**
 * 输入法「一键拉至开头/末尾」支持：编辑器外层 verticalScroll 会把
 * MOVE_HOME/MOVE_END/方向键事件抢走用于滚动，导致光标跳转失效。
 * 在输入框上用 onPreviewKeyEvent（隧道阶段先于滚动容器）拦截并直接设置光标。
 */
private fun Modifier.cursorJumpKeys(
    getValue: () -> TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit
): Modifier = this.onPreviewKeyEvent { e ->
    val v = getValue()
    when (e.nativeKeyEvent.keyCode) {
        android.view.KeyEvent.KEYCODE_MOVE_HOME -> {
            onValueChange(v.copy(selection = TextRange(0)))
            true
        }
        android.view.KeyEvent.KEYCODE_MOVE_END -> {
            onValueChange(v.copy(selection = TextRange(v.text.length)))
            true
        }
        else -> false
    }
}

// ================= 单条书签行 =================
@Composable
private fun BookmarkRow(item: BookmarkItem, onClick: () -> Unit, onMenu: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                item.title.ifBlank { item.url },
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                item.url,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        // ⋮ 标记
        IconButton(onClick = onMenu) {
            Icon(
                Icons.Default.MoreVert,
                contentDescription = "操作",
                Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.outline
            )
        }
    }
}

/**
 * 历史记录列表：按时间倒序、点击重新打开、单条删除、一键清空
 */
@Composable
fun HistoryScreen(onClose: () -> Unit, onOpenUrl: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val history by rememberFlow(context) { BookmarkHistoryStore.historyFlow(it) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var showClearConfirm by remember { mutableStateOf(false) }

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
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                text = "历史记录（${history.size}）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                enabled = history.isNotEmpty(),
                onClick = { showClearConfirm = true }
            ) {
                Icon(CalmIcons.DeleteSweep, contentDescription = null, Modifier.size(16.dp))
                Text("清空", fontSize = 12.sp)
            }
        }

        if (history.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = "暂无浏览记录\n隐私无痕身份的访问不会被记录",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(vertical = 4.dp)) {
                items(history, key = { "${it.url}_${it.visitedAt}" }) { item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenUrl(item.url) }
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.title.ifBlank { item.url },
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = item.url,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                ThreadSafeDate.ymdHm(item.visitedAt),
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        // 稍后读：存进书签「稍后读」分组，书签页按文件夹自动归组
                        IconButton(onClick = {
                            scope.launch {
                                BookmarkHistoryStore.addBookmark(
                                    context,
                                    BookmarkItem(
                                        url = item.url,
                                        title = item.title.ifBlank { item.url },
                                        addedAt = System.currentTimeMillis(),
                                        folder = "稍后读"
                                    )
                                )
                                Toast.makeText(context, "已加入稍后读", Toast.LENGTH_SHORT).show()
                            }
                        }) {
                            Icon(CalmIcons.Bookmarks, contentDescription = "稍后读", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
                        }
                        IconButton(onClick = {
                            scope.launch { BookmarkHistoryStore.removeHistory(context, item.url) }
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "删除该条", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清空历史记录") },
            text = { Text("将删除全部 ${history.size} 条浏览记录，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { BookmarkHistoryStore.clearHistory(context) }
                    showClearConfirm = false
                }) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("取消") }
            }
        )
    }
}
