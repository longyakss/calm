package com.example.calm.files

import com.example.calm.ui.icons.CalmIcons
import com.example.calm.core.Formatters

import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.calm.media.CalmVideoPlayerScreen
import com.example.calm.requestAllFilesPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.HorizontalDivider

private enum class SortMode(val label: String) { NAME("按名称"), TIME("按时间"), SIZE("按大小") }
internal enum class PasteMode { COPY, MOVE }
private data class ClipboardState(val mode: PasteMode, val files: List<File>)
private data class InputAction(val title: String, val initial: String, val onConfirm: (String) -> Unit)

/** 文件冲突策略（定版清单 #13 · F6）：覆盖 / 跳过 / 重命名 / 全部覆盖 / 全部跳过 */
internal enum class ConflictAction {
    OVERWRITE, SKIP, RENAME, OVERWRITE_ALL, SKIP_ALL
}

/**
 * 全盘文件管理器
 * - 根路径 /storage/emulated/0，面包屑跳转、排序、搜索
 * - 新建文件夹 / 重命名 / 复制 / 移动 / 删除 / 多选压缩 ZIP
 * - 压缩包（zip/cbz/jar/epub）免解压浏览与一键解压
 * - 智能分发：小说/漫画（回调预留）、音视频（CalmVideoPlayerScreen）、图片全屏预览
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileManagerScreen(
    onClose: () -> Unit,
    onOpenNovel: (File) -> Unit = {},
    onOpenComic: (File) -> Unit = {},
    embedded: Boolean = false
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val root = remember { Environment.getExternalStorageDirectory() }

    var currentDir by remember { mutableStateOf(root) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var sortMode by remember { mutableStateOf(SortMode.NAME) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var clipboard by remember { mutableStateOf<ClipboardState?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }

    // 视图模式：home 分类首页 / dir 目录浏览 / category:xx 分类聚合列表
    var browseMode by remember { mutableStateOf("home") }
    var categoryFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var categoryLoading by remember { mutableStateOf(false) }
    // 目录列表的滚动位置。换目录 / 搜索词变化时回到顶部：LazyColumn 的条目带 key，
    // 清空搜索词后条目从 1 个变回全部，它会「保持原可见条目还在原位」，列表就停在中段
    // （2026-12-08 实测：搜 linovelib 再清除，首行停在该文件而不是目录第一项）。
    // 刷新（refreshTick，删除/粘贴后）不回顶，避免删一项列表就跳走。
    // 注意时机：目录/搜索词变化那一刻 entries 还是旧数据，此时滚到顶部等于没滚；
    // 必须挂起一个「待回顶」标记，等新列表加载完（entries 变化）再滚。
    val dirListState = androidx.compose.foundation.lazy.rememberLazyListState()
    var scrollToTopPending by remember { mutableStateOf(false) }
    LaunchedEffect(browseMode, currentDir, query) { scrollToTopPending = true }
    LaunchedEffect(entries) {
        if (scrollToTopPending) {
            scrollToTopPending = false
            dirListState.scrollToItem(0)
        }
    }

    var showSortMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showTrash by remember { mutableStateOf(false) }
    // 全盘搜索开关：开启后递归扫描当前目录及子目录（F1），off = 仅当前目录名过滤
    var deepSearch by remember { mutableStateOf(false) }
    var searchTruncated by remember { mutableStateOf(false) }
    var inputAction by remember { mutableStateOf<InputAction?>(null) }
    var confirmDelete by remember { mutableStateOf<List<File>?>(null) }
    // 粘贴冲突（F6）：检测到目标有同名时，pending 存「冲突文件名」，弹框拿用户选择
    var pendingPasteConflict by remember { mutableStateOf<ClipboardState?>(null) }
    var archiveBrowse by remember { mutableStateOf<File?>(null) }
    var imagePreview by remember { mutableStateOf<Pair<List<File>, Int>?>(null) }
    var videoPlay by remember { mutableStateOf<File?>(null) }
    var pdfView by remember { mutableStateOf<File?>(null) }
    // 长按操作菜单目标 / 属性对话框目标
    var actionTarget by remember { mutableStateOf<File?>(null) }
    var propertyFile by remember { mutableStateOf<File?>(null) }

    // 当前可见列表：分类聚合页看 categoryFiles，目录浏览看 entries。
    // 2026-12-05 修复多选失效时引入：全选与 selectedFiles 都必须按「当前在看的那个列表」算，
    // 否则从分类页全选会选到目录里的文件（或一个都选不到）。
    fun currentList(): List<File> =
        if (browseMode.startsWith("category:")) categoryFiles else entries

    fun selectedFiles(): List<File> {
        val pool = currentList()
        return selected.mapNotNull { path ->
            pool.firstOrNull { it.absolutePath == path }
                ?: entries.firstOrNull { it.absolutePath == path }
        }
    }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    // 执行粘贴（F6 冲突策略选定后调用）。conflict 决定同名项处理方式。
    fun doPaste(clip: ClipboardState, conflict: ConflictAction) {
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                clip.files.all { file -> pasteFile(file, currentDir, clip.mode, conflict) }
            }
            busy = false
            if (ok) {
                toast("粘贴完成")
                refreshTick++
            } else toast("部分文件粘贴失败")
            if (clip.mode == PasteMode.MOVE) clipboard = null
        }
    }

    fun dispatch(file: File, siblings: List<File> = emptyList()) {
        val types = com.example.calm.core.FileTypes
        val ext = file.extension.lowercase()
        when {
            file.isDirectory -> currentDir = file // 打开文件夹就是进入文件夹浏览
            ext == "pdf" -> pdfView = file // PDF → 内置 PdfRenderer 查看器
            // 小说格式优先于压缩包判断:epub/jar 同时是 zip 容器,
            // 若先走压缩包分支会打开"免解压预览"而不是阅读器
            ext in types.ebook -> onOpenNovel(file)
            ArchiveHelper.isArchive(file) -> {
                // 单击压缩包一律免解压预览（漫画模式请长按压缩包）
                busy = true
                scope.launch {
                    val imageCount = withContext(Dispatchers.IO) {
                        ArchiveHelper.countImageEntries(ArchiveHelper.listEntries(file))
                    }
                    busy = false
                    archiveBrowse = file
                }
            }
            // 视频/音频：用 playable（不含 mpd）——mpd 是 DASH 清单，项目没接 media3-dash 解码器
            ext in types.playable || ext == "m3u8" || ext in types.audio -> videoPlay = file
            ext in types.image -> {
                // 图片预览：收集同级图片列表，支持左右滑动切换
                busy = true
                scope.launch {
                    val images = withContext(Dispatchers.IO) {
                        file.parentFile?.listFiles()
                            ?.filter { it.isFile && it.extension.lowercase() in types.image }
                            ?.sortedWith { a, b -> types.naturalCompare(a.name, b.name) }
                            ?: listOf(file)
                    }
                    busy = false
                    val idx = images.indexOfFirst { it.absolutePath == file.absolutePath }
                    imagePreview = images to idx.coerceAtLeast(0)
                }
            }
            else -> toast("暂不支持打开此类型文件")
        }
    }

    // 点击一行：多选态切勾选，否则按类型分发
    fun onRowClick(file: File) {
        if (selected.isNotEmpty()) {
            val path = file.absolutePath
            selected = if (path in selected) selected - path else selected + path
        } else {
            dispatch(file)
        }
    }

    // 长按一行：多选态也算「追加/取消勾选」，只有非多选态才弹操作菜单。
    // 原来写成 `if (selected.isEmpty()) actionTarget = file`，多选态下长按被彻底吞掉。
    fun onRowLongClick(file: File) {
        if (selected.isNotEmpty()) {
            val path = file.absolutePath
            selected = if (path in selected) selected - path else selected + path
        } else {
            actionTarget = file
        }
    }

    // 返回手势：清空多选 → 分类聚合列表回首页 → root 浏览回首页 → 目录上一级（根目录交外层）
    androidx.activity.compose.BackHandler(
        enabled = selected.isNotEmpty() || browseMode != "home" || currentDir != root
    ) {
        when {
            selected.isNotEmpty() -> selected = emptySet()
            browseMode.startsWith("category:") -> browseMode = "home"
            browseMode == "dir" && currentDir == root -> browseMode = "home"
            browseMode == "dir" -> currentDir = currentDir.parentFile ?: root
        }
    }

    // 进入时自动申请全盘存储权限
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            !com.example.calm.core.StorageDirs.hasFullAccess(context)
        ) {
            requestAllFilesPermission(context)
        }
    }

    // 分类聚合扫描
    fun openCategory(cat: FileCategory) {
        browseMode = "category:" + cat.key
    }

    // 2026-12-05 修复：分类页删除/移动后列表不刷新。
    // 原实现只在 openCategory() 里扫一次，删除走的是 refreshTick++（只驱动目录分支重读 entries），
    // 于是分类页会残留「0 B · 1970-01-01」的幽灵条目、计数也不减。
    // 改成跟随 browseMode + refreshTick 重扫，与目录分支同一套刷新信号。
    LaunchedEffect(browseMode, refreshTick) {
        if (!browseMode.startsWith("category:")) return@LaunchedEffect
        val catKey = browseMode.removePrefix("category:")
        val cat = fileCategories().firstOrNull { it.key == catKey } ?: return@LaunchedEffect
        categoryLoading = true
        categoryFiles = withContext(Dispatchers.IO) { scanCategory(root, cat) }
        categoryLoading = false
        // 重扫后把已选集合收敛到仍然存在的文件，避免残留已删除路径
        val alive = categoryFiles.mapTo(HashSet()) { it.absolutePath }
        selected = selected.filterTo(HashSet()) { it in alive }
    }

    // 目录读取（IO + 排序 + 搜索过滤）。
    // deepSearch 开启时递归扫子目录（全盘搜索 F1）。LaunchedEffect 本身在 key 变化时
    // 自动取消上一个协程，天然满足「可取消」——用户改词/退出即中断上一次扫描。
    LaunchedEffect(currentDir, sortMode, query, refreshTick, deepSearch) {
        loading = true
        searchTruncated = false
        val result = withContext(Dispatchers.IO) {
            val term = query.trim()
            val list: List<File> = if (deepSearch && term.isNotEmpty()) {
                // 递归搜索：从 currentDir 出发，含子目录；500 条上限（截断则置 searchTruncated）
                val out = mutableListOf<File>()
                deepSearch(dir = currentDir, term = term, out = out, maxResults = 500)
                out
            } else {
                currentDir.listFiles()?.toList() ?: emptyList()
            }
            val filtered = if (deepSearch && term.isNotEmpty()) {
                list // 递归结果已在 deepSearch 内按 term 过滤
            } else {
                list.filter { it.name.contains(term, ignoreCase = true) }
            }
            if (deepSearch && term.isNotEmpty() && filtered.size >= 500) searchTruncated = true
            filtered.sortedWith(
                compareByDescending<File> { it.isDirectory }
                    .then(
                        when (sortMode) {
                            SortMode.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                            SortMode.TIME -> compareByDescending<File> { it.lastModified() }
                            SortMode.SIZE -> compareByDescending<File> { if (it.isFile) it.length() else 0L }
                        }
                    )
            )
        }
        entries = result
        loading = false
    }

    // 多选操作栏：分类聚合页与目录浏览共用（2026-12-05 修复多选失效时上提）
    // 控件较多，分两行——首行状态与选择控制，次行具体动作，避免在窄屏溢出被裁掉。
    @Composable
    fun SelectionActionBar() {
        if (selected.isEmpty()) return
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "已选 ${selected.size} 项",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { selected = currentList().map { it.absolutePath }.toSet() }) {
                        Text("全选", fontSize = 12.sp)
                    }
                    IconButton(onClick = { selected = emptySet() }) {
                        Icon(Icons.Default.Close, contentDescription = "取消多选", Modifier.size(18.dp))
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = 2.dp)
                ) {
                    TextButton(
                        enabled = selected.size >= 2,
                        onClick = {
                            val files = selectedFiles()
                            val base = files.firstOrNull()?.nameWithoutExtension ?: "archive"
                            busy = true
                            scope.launch {
                                val dest = withContext(Dispatchers.IO) { uniqueChild(currentDir, "$base.zip") }
                                val ok = withContext(Dispatchers.IO) { ArchiveHelper.zipFiles(files, dest) }
                                busy = false
                                if (ok) {
                                    toast("已压缩为 ${dest.name}")
                                    selected = emptySet()
                                    refreshTick++
                                } else toast("压缩失败")
                            }
                        }
                    ) { Text("压缩ZIP", fontSize = 12.sp) }
                    TextButton(
                        onClick = {
                            clipboard = ClipboardState(PasteMode.COPY, selectedFiles())
                            selected = emptySet()
                            toast("已复制 ${clipboard?.files?.size ?: 0} 项，到目标目录粘贴")
                        }
                    ) { Text("复制", fontSize = 12.sp) }
                    TextButton(
                        onClick = {
                            clipboard = ClipboardState(PasteMode.MOVE, selectedFiles())
                            selected = emptySet()
                            toast("已剪切 ${clipboard?.files?.size ?: 0} 项，到目标目录粘贴")
                        }
                    ) { Text("移动", fontSize = 12.sp) }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { confirmDelete = selectedFiles() }) {
                        Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        when {
            // ================= 分类首页 =================
            browseMode == "home" -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    // 嵌入态（下载中心内）没有独立关闭语义，隐藏返回键，避免点了没反应
                    if (!embedded) {
                        IconButton(onClick = onClose) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    }
                    Text(
                        text = "文件管理",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { requestAllFilesPermission(context) }) {
                        Icon(CalmIcons.Key, contentDescription = "权限", Modifier.size(18.dp))
                    }
                }

                var categoryCounts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
                LaunchedEffect(Unit) {
                    categoryCounts = withContext(Dispatchers.IO) {
                        fileCategories().drop(1).associate { it.key to scanCategory(root, it).size }
                    }
                }
                LazyColumn {
                    val categories = fileCategories()
                    item {
                        CategoryRow(
                            icon = CalmIcons.Folder,
                            label = "全部文件",
                            subtitle = "浏览内部存储全部文件",
                            onClick = {
                                currentDir = root
                                browseMode = "dir"
                            }
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                    }
                    items(categories.drop(1), key = { it.key }) { cat ->
                        val count = categoryCounts[cat.key]
                        CategoryRow(
                            icon = cat.icon,
                            label = cat.label,
                            subtitle = count?.let { "$it 个文件" } ?: "…",
                            onClick = { openCategory(cat) }
                        )
                    }
                }
            }

            // ================= 分类聚合列表 =================
            browseMode.startsWith("category:") -> {
                val catKey = browseMode.removePrefix("category:")
                val cat = fileCategories().firstOrNull { it.key == catKey }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    IconButton(onClick = { browseMode = "home" }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回分类")
                    }
                    Text(
                        text = "${cat?.label ?: "分类"}（${categoryFiles.size}）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                }
                when {
                    categoryLoading -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Spacer(Modifier.height(8.dp))
                                Text("正在扫描全盘…", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                            }
                        }
                    }
                    categoryFiles.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("未找到该类型的文件", color = MaterialTheme.colorScheme.outline, fontSize = 13.sp)
                        }
                    }
                    else -> {
                        // 多选操作栏对分类页同样生效（2026-12-05：原先只有目录浏览分支有，
                        // 从分类页进入多选会「点了完全没反应」）
                        SelectionActionBar()
                        LazyColumn(contentPadding = PaddingValues(vertical = 4.dp)) {
                            items(categoryFiles, key = { it.absolutePath }) { file ->
                                FileRow(
                                    file = file,
                                    isSelected = file.absolutePath in selected,
                                    onClick = { onRowClick(file) },
                                    onLongClick = { onRowLongClick(file) }
                                )
                            }
                        }
                    }
                }
            }

            // ================= 目录浏览 =================
            else -> {
        // 顶部栏：返回 / 面包屑 / 排序 / 更多
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            IconButton(onClick = {
                if (selected.isNotEmpty()) {
                    selected = emptySet()
                } else if (currentDir != root) {
                    currentDir = currentDir.parentFile ?: root
                } else {
                    onClose()
                }
            }) {
                Icon(
                    if (embedded) Icons.Default.Home else Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = if (embedded) "根目录" else "返回"
                )
            }

            // 面包屑路径
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
            ) {
                var crumb: File? = currentDir
                val crumbs = mutableListOf<File>()
                while (crumb != null) {
                    crumbs.add(0, crumb)
                    crumb = crumb.parentFile
                }
                crumbs.forEachIndexed { index, dir ->
                    if (index > 0) {
                        Text(" / ", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                    }
                    Text(
                        text = dir.name.ifEmpty { "内部存储" },
                        fontSize = 13.sp,
                        fontWeight = if (dir == currentDir) FontWeight.Bold else FontWeight.Normal,
                        color = if (dir == currentDir) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.clickableNoRipple { currentDir = dir }
                    )
                }
            }

            Box {
                IconButton(onClick = { showSortMenu = true }) {
                    Icon(CalmIcons.Sort, contentDescription = "排序")
                }
                DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                    SortMode.entries.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(mode.label) },
                            trailingIcon = {
                                if (mode == sortMode) {
                                    Icon(Icons.Default.Check, contentDescription = null, Modifier.size(16.dp))
                                }
                            },
                            onClick = {
                                sortMode = mode
                                showSortMenu = false
                            }
                        )
                    }
                }
            }

            Box {
                IconButton(onClick = { showMoreMenu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "更多")
                }
                DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("新建文件夹") },
                        leadingIcon = { Icon(CalmIcons.CreateNewFolder, contentDescription = null, Modifier.size(18.dp)) },
                        onClick = {
                            showMoreMenu = false
                            inputAction = InputAction("新建文件夹", "") { name ->
                                val dir = File(currentDir, name.trim())
                                busy = true
                                scope.launch {
                                    val ok = withContext(Dispatchers.IO) { dir.mkdirs() }
                                    busy = false
                                    if (ok) {
                                        toast("已创建 ${dir.name}")
                                        refreshTick++
                                    } else toast("创建失败（名称重复或无权限）")
                                }
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("粘贴（${clipboard?.mode?.name ?: "-"} ${clipboard?.files?.size ?: 0} 项）") },
                        leadingIcon = { Icon(CalmIcons.ContentPaste, contentDescription = null, Modifier.size(18.dp)) },
                        enabled = clipboard != null,
                        onClick = {
                            showMoreMenu = false
                            val clip = clipboard ?: return@DropdownMenuItem
                            scope.launch {
                                // 冲突检测：目标目录是否有同名项（F6）
                                val hasConflict = withContext(Dispatchers.IO) {
                                    clip.files.any { File(currentDir, it.name).exists() }
                                }
                                if (hasConflict) {
                                    pendingPasteConflict = clip
                                } else {
                                    doPaste(clip, ConflictAction.RENAME)
                                }
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("回收站") },
                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, Modifier.size(18.dp)) },
                        onClick = {
                            showMoreMenu = false
                            showTrash = true
                        }
                    )
                }
            }
        }

        // 搜索框（含全盘搜索开关 F1）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(if (deepSearch) "搜索当前目录及子目录" else "搜索当前目录", fontSize = 13.sp) },
                singleLine = true,
                shape = MaterialTheme.shapes.extraLarge,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, Modifier.size(18.dp)) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "清除", Modifier.size(16.dp))
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(start = 6.dp)) {
                Text(
                    if (deepSearch) "深度" else "深度",
                    fontSize = 9.sp,
                    color = if (deepSearch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                )
                Switch(
                    checked = deepSearch,
                    onCheckedChange = { deepSearch = it },
                    modifier = Modifier.scale(0.8f)
                )
            }
        }
        if (searchTruncated) {
            Text(
                text = "结果已截断（最多 500 条），请细化关键词",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            )
        }

        SelectionActionBar()

        // 文件列表
        when {
            loading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            entries.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        // 有搜索词时空列表是「没搜到」，不是权限问题——原先两种情况共用授权提示，
                        // 搜不到文件也会引导用户去授权（2026-12-08 回归发现）
                        if (query.isNotBlank()) {
                            Text(
                                text = if (deepSearch) "子目录中没有匹配的文件" else "当前目录没有匹配的文件",
                                color = MaterialTheme.colorScheme.outline,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        } else {
                            Text(
                                text = "无法读取该目录（可能未授予全盘存储权限）",
                                color = MaterialTheme.colorScheme.outline,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { requestAllFilesPermission(context) }) {
                                Text("去授权")
                            }
                        }
                    }
                }
            }
            else -> {
                LazyColumn(state = dirListState, modifier = Modifier.fillMaxSize()) {
                    items(entries, key = { it.absolutePath }) { file ->
                        FileRow(
                            file = file,
                            isSelected = file.absolutePath in selected,
                            onClick = { onRowClick(file) },
                            onLongClick = { onRowLongClick(file) }
                        )
                    }
                }
            }
        }
        } // 目录浏览分支
        } // browseMode when
    }

    // busy 遮罩
    if (busy) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.25f)),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator()
        }
    }

    // 新建文件夹 / 重命名弹窗
    inputAction?.let { action ->
        var text by remember(action) { mutableStateOf(action.initial) }
        AlertDialog(
            onDismissRequest = { inputAction = null },
            title = { Text(action.title) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = text.isNotBlank(),
                    onClick = {
                        inputAction = null
                        action.onConfirm(text)
                    }
                ) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { inputAction = null }) { Text("取消") }
            }
        )
    }

    // 删除确认（移入回收站，可还原）
    confirmDelete?.let { files ->
        var permanent by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("删除 ${files.size} 项") },
            text = {
                Column {
                    Text(
                        if (permanent) {
                            "彻底删除后无法恢复，确定要永久删除所选文件/文件夹吗？"
                        } else {
                            "所选文件/文件夹将移入回收站，可在回收站中还原。"
                        }
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = permanent, onCheckedChange = { permanent = it })
                        Text(
                            "彻底删除（不进回收站）",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.clickable { permanent = !permanent }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    busy = true
                    scope.launch {
                        if (permanent) {
                            withContext(Dispatchers.IO) { files.forEach { it.deleteRecursively() } }
                            toast("已彻底删除")
                        } else {
                            val moved = TrashStore.moveToTrash(context, files)
                            toast("已移入回收站 $moved 项")
                        }
                        busy = false
                        selected = emptySet()
                        refreshTick++
                    }
                }) { Text(if (permanent) "彻底删除" else "移入回收站", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) { Text("取消") }
            }
        )
    }

    // 粘贴冲突选择（F6）：目标已有同名文件时弹四选。
    // 「全部应用」= OVERWRITE_ALL / SKIP_ALL，对本批所有文件统一生效。
    pendingPasteConflict?.let { clip ->
        val conflictNames = remember(clip) {
            clip.files.filter { File(currentDir, it.name).exists() }.map { it.name }
        }
        AlertDialog(
            onDismissRequest = { pendingPasteConflict = null },
            title = { Text("文件已存在") },
            text = {
                Column {
                    Text(
                        "以下 ${conflictNames.size} 项与目标目录同名，如何处理？",
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        conflictNames.joinToString("\n") { "· $it" },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    Row {
                        TextButton(onClick = {
                            pendingPasteConflict = null
                            doPaste(clip, ConflictAction.OVERWRITE)
                        }) { Text("覆盖", fontSize = 13.sp) }
                        TextButton(onClick = {
                            pendingPasteConflict = null
                            doPaste(clip, ConflictAction.SKIP)
                        }) { Text("跳过", fontSize = 13.sp) }
                    }
                    Row {
                        TextButton(onClick = {
                            pendingPasteConflict = null
                            doPaste(clip, ConflictAction.RENAME)
                        }) { Text("重命名", fontSize = 13.sp) }
                        TextButton(onClick = {
                            pendingPasteConflict = null
                            doPaste(clip, ConflictAction.OVERWRITE_ALL)
                        }) { Text("全部覆盖", fontSize = 13.sp) }
                    }
                    TextButton(onClick = {
                        pendingPasteConflict = null
                        doPaste(clip, ConflictAction.SKIP_ALL)
                    }) { Text("全部跳过", fontSize = 13.sp) }
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPasteConflict = null }) { Text("取消") }
            }
        )
    }

    // ================= 长按操作菜单 =================
    // 打开方式 / 复制 / 移动 / 重命名 / 多选 / 删除 / 压缩 / 属性 / 分享
    // （「以漫画模式打开」归入「打开方式」子菜单，不再单独长按触发）
    actionTarget?.let { target ->
        FileActionSheet(
            file = target,
            canComic = !target.isDirectory &&
                target.extension.lowercase() in setOf("zip", "cbz", "epub", "jar", "rar", "7z"),
            onDismiss = { actionTarget = null },
            onOpenAsComic = {
                actionTarget = null
                onOpenComic(target)
            },
            onDefaultOpen = { f ->
                actionTarget = null
                dispatch(f)
            },
            onCopy = {
                actionTarget = null
                clipboard = ClipboardState(PasteMode.COPY, listOf(target))
                toast("已复制 1 项，到目标目录「更多 → 粘贴」")
            },
            onMove = {
                actionTarget = null
                clipboard = ClipboardState(PasteMode.MOVE, listOf(target))
                toast("已剪切 1 项，到目标目录「更多 → 粘贴」")
            },
            onRename = {
                actionTarget = null
                inputAction = InputAction("重命名", target.name) { name ->
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty() && trimmed != target.name) {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                target.renameTo(File(target.parentFile, trimmed))
                            }
                            if (ok) { refreshTick++; toast("已重命名") }
                            else toast("重命名失败（重名或无权限）")
                        }
                    }
                }
            },
            onMultiSelect = {
                actionTarget = null
                selected = setOf(target.absolutePath)
            },
            onDelete = {
                actionTarget = null
                confirmDelete = listOf(target)
            },
            onCompress = {
                actionTarget = null
                busy = true
                scope.launch {
                    val base = target.nameWithoutExtension.ifBlank { target.name }
                    val dest = withContext(Dispatchers.IO) { uniqueChild(currentDir, "$base.zip") }
                    val ok = withContext(Dispatchers.IO) { ArchiveHelper.zipFiles(listOf(target), dest) }
                    busy = false
                    if (ok) { toast("已压缩为 ${dest.name}"); refreshTick++ }
                    else toast("压缩失败")
                }
            },
            onExtract = {
                actionTarget = null
                busy = true
                scope.launch {
                    val dest = withContext(Dispatchers.IO) {
                        uniqueChild(currentDir, target.nameWithoutExtension.ifBlank { target.name })
                    }
                    val ok = withContext(Dispatchers.IO) { ArchiveHelper.extractAll(target, dest) }
                    busy = false
                    if (ok) { toast("已解压到 ${dest.name}"); refreshTick++ }
                    else toast("解压失败")
                }
            },
            onProperties = {
                actionTarget = null
                propertyFile = target
            },
            onShare = {
                actionTarget = null
                shareFile(context, target, ::toast)
            }
        )
    }

    // 属性对话框（目录大小需遍历，放后台算）
    propertyFile?.let { f ->
        var props by remember(f) { mutableStateOf<FileProps?>(null) }
        LaunchedEffect(f) {
            props = withContext(Dispatchers.IO) {
                FileProps(
                    name = f.name,
                    path = f.absolutePath,
                    isDir = f.isDirectory,
                    size = if (f.isDirectory) dirSize(f) else f.length(),
                    fileCount = if (f.isDirectory) f.walkTopDown().count { it.isFile } else 1,
                    lastModified = f.lastModified(),
                    mime = if (f.isDirectory) "文件夹" else mimeOf(f.name)
                )
            }
        }
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        AlertDialog(
            onDismissRequest = { propertyFile = null },
            title = { Text("属性") },
            text = {
                val p = props
                if (p == null) {
                    Text("正在计算…")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        propRow("名称", p.name)
                        propRow("位置", p.path.substringBeforeLast('/'))
                        propRow("类型", p.mime)
                        propRow("大小", Formatters.bytes(p.size))
                        if (p.isDir) propRow("包含", "${p.fileCount} 个文件")
                        propRow("修改时间", df.format(Date(p.lastModified)))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { propertyFile = null }) { Text("关闭") } }
        )
    }

    // 压缩包免解压浏览
    archiveBrowse?.let { zip ->
        ArchiveBrowserOverlay(
            archive = zip,
            onDismiss = { archiveBrowse = null },
            onExtracted = {
                archiveBrowse = null
                refreshTick++
            }
        )
    }

    // 图片全屏预览（同级图片左右滑动切换）
    imagePreview?.let { (images, startIndex) ->
        ImagePreviewOverlay(images = images, startIndex = startIndex, onDismiss = { imagePreview = null })
    }

    // PDF 查看器
    pdfView?.let { file ->
        PdfViewerOverlay(file = file, onDismiss = { pdfView = null })
    }

    // 音视频播放
    videoPlay?.let { file ->
        CalmVideoPlayerScreen(
            videoUrl = Uri.fromFile(file).toString(),
            videoTitle = file.name,
            onBack = { videoPlay = null }
        )
    }

    // 回收站
    if (showTrash) {
        TrashScreen(onClose = { showTrash = false; refreshTick++ })
    }
}

// ================= 单个文件行 =================
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    file: File,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val (icon, tint) = iconFor(file)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = file.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (file.isDirectory) {
                    "文件夹"
                } else {
                    "${Formatters.bytes(file.length())} · ${formatDate(file.lastModified())}"
                },
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline
            )
        }
        if (isSelected) {
            Icon(
                Icons.Default.CheckCircle,
                contentDescription = "已选中",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

// ================= 压缩包免解压浏览（图片支持左右滑动切换） =================
@Composable
internal fun ArchiveBrowserOverlay(
    archive: File,
    onDismiss: () -> Unit,
    onExtracted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries = remember(archive) {
        ArchiveHelper.listEntries(archive).filter { !it.isDirectory }.sortedBy { it.path }
    }
    val imageEntries = remember(archive) {
        entries.filter { it.path.substringAfterLast('.', "").lowercase() in ArchiveHelper.imageExtensions }
    }
    var previewIndex by remember { mutableStateOf(-1) }   // 图片滑动预览（条目索引）
    var previewText by remember { mutableStateOf<String?>(null) }
    var extracting by remember { mutableStateOf(false) }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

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
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "关闭")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = archive.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "免解压预览 · ${entries.size} 个文件",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                TextButton(
                    enabled = !extracting,
                    onClick = {
                        extracting = true
                        scope.launch {
                            val dest = File(archive.parentFile, archive.nameWithoutExtension)
                            val ok = withContext(Dispatchers.IO) { ArchiveHelper.extractAll(archive, dest) }
                            extracting = false
                            if (ok) {
                                toast("已解压到 ${dest.name}")
                                onExtracted()
                            } else toast("解压失败")
                        }
                    }
                ) { Text(if (extracting) "解压中…" else "解压到当前目录") }
            }

            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(entries, key = { it.path }) { entry ->
                    val ext = entry.path.substringAfterLast('.', "").lowercase()
                    val imgIdx = imageEntries.indexOfFirst { it.path == entry.path }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                when {
                                    imgIdx >= 0 -> previewIndex = imgIdx
                                    ext in ArchiveHelper.textExtensions -> {
                                        scope.launch {
                                            previewText = withContext(Dispatchers.IO) {
                                                ArchiveHelper.readTextEntry(archive, entry.path)
                                            } ?: "（读取失败）"
                                        }
                                    }
                                    else -> toast("点击「解压到当前目录」后可用系统方式打开")
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            when {
                                imgIdx >= 0 -> CalmIcons.Image
                                ext in ArchiveHelper.textExtensions -> CalmIcons.Description
                                else -> CalmIcons.Description
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.path.substringAfterLast('/'),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = entry.path.substringBeforeLast('/'),
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = Formatters.bytes(entry.size),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }
        }

        // 图片滑动预览（左右切换压缩包内图片，按需提取缓存）
        if (previewIndex >= 0 && imageEntries.isNotEmpty()) {
            ArchiveImagePager(
                archive = archive,
                entries = imageEntries,
                startIndex = previewIndex,
                onDismiss = { previewIndex = -1 }
            )
        }

        // 压缩包内文本预览
        previewText?.let { text ->
            AlertDialog(
                onDismissRequest = { previewText = null },
                title = { Text("文本预览") },
                text = {
                    SelectionContainer {
                        Text(
                            text = text,
                            fontSize = 12.sp,
                            modifier = Modifier.heightIn(max = 360.dp)
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { previewText = null }) { Text("关闭") }
                }
            )
        }
    }
}

/** 压缩包图片滑动预览：HorizontalPager 按需提取 + 左右切换 + 页码 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ArchiveImagePager(
    archive: File,
    entries: List<ArchiveEntry>,
    startIndex: Int,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val pagerState = androidx.compose.foundation.pager.rememberPagerState(
        initialPage = startIndex.coerceIn(0, maxOf(entries.size - 1, 0))
    ) { entries.size }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            androidx.compose.foundation.pager.HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { index ->
                val entry = entries.getOrNull(index) ?: return@HorizontalPager
                var model by remember(entry.path) { mutableStateOf<File?>(null) }
                LaunchedEffect(entry.path) {
                    model = withContext(Dispatchers.IO) {
                        val dir = File(
                            context.cacheDir,
                            "archive_preview/" + archive.name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_") +
                                "_" + archive.length() % 1000000
                        )
                        val dest = File(dir, entry.path.replace('/', '_'))
                        if (!dest.exists() || dest.length() == 0L) {
                            ArchiveHelper.extractEntry(archive, entry.path, dest)
                        }
                        dest.takeIf { it.exists() && it.length() > 0 }
                    }
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val f = model
                    if (f != null) {
                        AsyncImage(
                            model = f,
                            contentDescription = entry.path,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp))
                    }
                }
            }

            // 顶部关闭 + 页码
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 4.dp)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "关闭", tint = Color.White)
                }
                Text(
                    text = "${pagerState.currentPage + 1}/${entries.size}",
                    color = Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
            }
        }
    }
}

// ================= 图片全屏预览（左右滑动切换） =================
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ImagePreviewOverlay(images: List<File>, startIndex: Int, onDismiss: () -> Unit) {
    if (images.isEmpty()) {
        onDismiss()
        return
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val pagerState = androidx.compose.foundation.pager.rememberPagerState(
        initialPage = startIndex.coerceIn(0, images.size - 1)
    ) { images.size }
    val current = images.getOrNull(pagerState.currentPage) ?: images.first()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickableNoRipple { onDismiss() }
        ) {
            androidx.compose.foundation.pager.HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { index ->
                AsyncImage(
                    model = images[index],
                    contentDescription = images[index].name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(12.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
            ) {
                Text(
                    text = "${pagerState.currentPage + 1}/${images.size} · ${current.name}",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .padding(horizontal = 12.dp)
                )
                IconButton(onClick = {
                    scope.launch {
                        val ok = saveImageFileToGallery(context, current)
                        Toast.makeText(
                            context,
                            if (ok) "已保存到相册 Pictures/Calm" else "保存失败",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }) {
                    Icon(CalmIcons.Save, contentDescription = "保存到相册", tint = Color.White, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = { shareImageFile(context, current) }) {
                    Icon(Icons.Default.Share, contentDescription = "分享", tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** 保存本地图片到相册 Pictures/Calm（Android 10+ MediaStore 免权限） */
private suspend fun saveImageFileToGallery(context: android.content.Context, file: File): Boolean =
    withContext(Dispatchers.IO) {
        runCatching {
            val mime = when (file.extension.lowercase()) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                else -> "image/jpeg"
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, file.name)
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, mime)
                    put(
                        android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/Calm"
                    )
                }
                val uri = context.contentResolver.insert(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                ) ?: return@withContext false
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                } ?: return@withContext false
            } else {
                val dir = com.example.calm.core.StorageDirs.appPicturesDir(context)
                file.copyTo(File(dir, file.name), overwrite = true)
            }
            true
        }.getOrDefault(false)
    }

/** 通过 FileProvider 分享本地图片 */
private fun shareImageFile(context: android.content.Context, file: File) {
    runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "com.example.calm.fileprovider", file)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(android.content.Intent.createChooser(send, "分享图片"))
    }
}

// ================= 工具函数 =================

/** 分类条目定义 */
private data class FileCategory(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val dirs: List<File> = emptyList(),
    val exts: Set<String>? = null
)

/** 分类首页定义（全部文件 + 常规聚合分类） */
private fun fileCategories(): List<FileCategory> {
    val dl = com.example.calm.core.StorageDirs.publicDownloads()
    @Suppress("DEPRECATION") val movies = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
    @Suppress("DEPRECATION") val dcim = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
    @Suppress("DEPRECATION") val music = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
    @Suppress("DEPRECATION") val docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
    @Suppress("DEPRECATION") val pictures = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
    @Suppress("DEPRECATION") val alarms = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_ALARMS)
    // 扩展名分类全部取自 core/FileTypes 单一真源；视频含 mpd（分类/图标对，但点击仍提示不支持，见 dispatch）
    val types = com.example.calm.core.FileTypes
    return listOf(
        FileCategory("all", "全部文件", CalmIcons.Folder),
        FileCategory("download", "下载", CalmIcons.Download, dirs = listOf(dl)),
        FileCategory("video", "视频", CalmIcons.Movie, dirs = listOf(movies, File(dcim, "Camera")), exts = types.video),
        FileCategory("audio", "音频", CalmIcons.Headphones, dirs = listOf(music, alarms), exts = types.audio),
        FileCategory("doc", "文档", CalmIcons.Description, dirs = listOf(docs), exts = types.document),
        FileCategory("image", "图片", CalmIcons.Image, dirs = listOf(pictures, dcim), exts = types.image),
        FileCategory("archive", "压缩包", CalmIcons.FolderZip, dirs = listOf(dl, docs), exts = types.archive),
        FileCategory("apk", "安装包", CalmIcons.Android, dirs = listOf(dl), exts = types.packageFile)
    )
}

/** 聚合扫描：目录型收集目录内文件；扩展名型递归搜索（限深防全盘扫描过慢） */
private fun scanCategory(root: File, cat: FileCategory): List<File> {
    val result = LinkedHashSet<File>()
    if (cat.exts == null) {
        cat.dirs.forEach { collectFiles(it, result, 1) }
        if (cat.key == "download") root.listFiles()?.filter { it.isFile }?.forEach { result.add(it) }
        return result.sortedByDescending { it.lastModified() }
    }
    root.listFiles()?.filter { it.isDirectory }?.forEach { scanForExts(it, cat.exts!!, result, 1) }
    cat.dirs.forEach { scanForExts(it, cat.exts!!, result, 1) }
    return result.sortedByDescending { it.lastModified() }
}

private fun collectFiles(dir: File, out: MutableSet<File>, depth: Int) {
    if (depth < 0) return
    dir.listFiles()?.forEach { f ->
        if (f.isFile) out.add(f) else if (f.isDirectory) collectFiles(f, out, depth - 1)
    }
}

private fun scanForExts(dir: File, exts: Set<String>, out: MutableSet<File>, depth: Int) {
    if (depth < 0) return
    dir.listFiles()?.forEach { f ->
        if (f.isFile && f.extension.lowercase() in exts) out.add(f)
        else if (f.isDirectory && !f.name.startsWith(".")) scanForExts(f, exts, out, depth - 1)
    }
}

/**
 * 递归全盘搜索（定版清单 #13 · F1 的底层实现）：从 [dir] 向下遍历，
 * 文件名命中 [term]（忽略大小写）则加入 [out]，达到 [maxResults] 即截断返回。
 * 跳过点开头目录（.trash 等）与无法读取的目录（listFiles 返回 null 静默跳过）。
 */
internal fun deepSearch(dir: File, term: String, out: MutableList<File>, maxResults: Int) {
    if (out.size >= maxResults) return
    if (!dir.isDirectory) return
    val children = runCatching { dir.listFiles() }.getOrNull() ?: return
    for (f in children) {
        if (out.size >= maxResults) return
        if (f.isDirectory) {
            if (!f.name.startsWith(".")) deepSearch(f, term, out, maxResults)
        } else if (f.name.contains(term, ignoreCase = true)) {
            out.add(f)
        }
    }
}

/** 分类首页行 */
@Composable
private fun CategoryRow(icon: ImageVector, label: String, subtitle: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickableNoRipple(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(14.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
        }
    }
}

/**
 * 无水波纹点击（面包屑 / 图片预览遮罩用）。
 *
 * 修复 2026-12-04 Code Review 问题 4：原实现是 `this.clickable(onClick)`——名字写「无水波纹」，
 * 实际带着 Material 水波纹，注释与实现相反。这里用 `LocalIndication = null` 显式关掉指示器。
 */
@Composable
private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return this.clickable(interactionSource = source, indication = null, onClick = onClick)
}

/** 按类型返回图标与配色 */
private fun iconFor(file: File): Pair<ImageVector, Color> {
    return if (file.isDirectory) {
        CalmIcons.Folder to Color(0xFFFFB300)
    } else {
        val ext = file.extension.lowercase()
        val types = com.example.calm.core.FileTypes
        when {
            ext in types.image -> CalmIcons.Image to Color(0xFF43A047)
            ext in types.video -> CalmIcons.Movie to Color(0xFF8E24AA)
            ext in types.audio -> CalmIcons.Headphones to Color(0xFF1E88E5)
            // 电子书(含 epub/jar 这类 zip 容器)先判书,再判压缩包,图标才不会显示成压缩包
            ext in types.ebook -> CalmIcons.MenuBook to Color(0xFF6D4C41)
            ArchiveHelper.isArchive(file) -> CalmIcons.FolderZip to Color(0xFFF4511E)
            else -> CalmIcons.Description to Color(0xFF78909C)
        }
    }
}

/** 目标目录内生成不重名子项 */
private fun uniqueChild(dir: File, name: String): File {
    var candidate = File(dir, name)
    if (!candidate.exists()) return candidate
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var i = 1
    while (candidate.exists()) {
        candidate = File(dir, "$base($i)$ext")
        i++
    }
    return candidate
}

/**
 * 复制/移动单个文件到目标目录。
 *
 * 冲突策略（F6）：[conflict] 决定同名时的行为——
 * - RENAME（默认，向后兼容）：自动加序号，不覆盖
 * - OVERWRITE：覆盖目标
 * - SKIP：跳过该文件（返回 false 表示「未执行」，由调用方计数）
 * - OVERWRITE_ALL / SKIP_ALL：与 OVERWRITE / SKIP 同行为，语义由调用方在循环外统一应用
 */
internal fun pasteFile(
    source: File,
    targetDir: File,
    mode: PasteMode,
    conflict: ConflictAction = ConflictAction.RENAME
): Boolean = runCatching {
    val destRaw = File(targetDir, source.name)
    val exists = destRaw.exists()
    // SKIP 是「主动不粘贴」，返回 true 表示处理完成（不算失败）
    if ((conflict == ConflictAction.SKIP || conflict == ConflictAction.SKIP_ALL) && exists) {
        return@runCatching true
    }
    val overwrite = conflict == ConflictAction.OVERWRITE || conflict == ConflictAction.OVERWRITE_ALL
    // 同目录复制且源就是目标：「覆盖」等于把自己删掉，无事可做，按处理完成返回。
    if (overwrite && mode == PasteMode.COPY && exists &&
        source.canonicalPath == destRaw.canonicalPath
    ) {
        return@runCatching true
    }
    val dest = when (conflict) {
        ConflictAction.SKIP, ConflictAction.SKIP_ALL -> destRaw
        ConflictAction.OVERWRITE, ConflictAction.OVERWRITE_ALL -> destRaw
        ConflictAction.RENAME -> uniqueChild(targetDir, source.name)
    }
    // 移动优先 renameTo：文件系统层原子替换，同卷不经过「删了再拷」。
    if (mode == PasteMode.MOVE && source.renameTo(dest)) return@runCatching true
    // 覆盖时不能先删目标：复制中途失败（空间不足 / IO 错误）会把原有文件一并丢掉
    // （2026-12-08 回归发现）。先落到临时名，复制成功后再替换，失败只留下临时文件。
    val replace = overwrite && exists
    val staged = if (replace) uniqueChild(targetDir, dest.name + ".calm-tmp") else dest
    try {
        if (source.isDirectory) source.copyRecursively(staged, overwrite = false)
        else source.copyTo(staged, overwrite = false)
    } catch (e: Exception) {
        if (replace) staged.deleteRecursively()
        throw e
    }
    if (replace) {
        dest.deleteRecursively()
        if (!staged.renameTo(dest)) {
            staged.deleteRecursively()
            return@runCatching false
        }
    }
    if (mode == PasteMode.MOVE) source.deleteRecursively()
    true
}.getOrDefault(false)

private fun formatDate(ts: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ts))


// ================= 长按操作菜单 =================

/** 属性数据（目录大小遍历结果） */
private data class FileProps(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val fileCount: Int,
    val lastModified: Long,
    val mime: String
)

/** 属性对话框里的一行 */
@Composable
private fun propRow(label: String, value: String) {
    Row {
        Text("$label：", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
        Text(value, fontSize = 13.sp, modifier = Modifier.weight(1f))
    }
}

/** 目录递归统计大小（BFS 目录跳过符号链接，避免死循环） */
private fun dirSize(dir: File): Long {
    var total = 0L
    dir.walkTopDown().onFail { _, _ -> }.forEach { f ->
        if (f.isFile) total += runCatching { f.length() }.getOrDefault(0L)
    }
    return total
}

/** 按扩展名给出人类可读类型名 */
private fun mimeOf(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "epub" -> "EPUB 电子书"
        "txt" -> "纯文本"
        "mobi", "azw3" -> "Kindle 电子书"
        "umd" -> "UMD 电子书"
        "docx" -> "Word 文档"
        "pptx" -> "PowerPoint 文档"
        "pdf" -> "PDF 文档"
        "jpg", "jpeg", "png", "webp", "gif", "bmp" -> "图片"
        "mp4", "mkv", "webm", "avi", "mov", "ts" -> "视频"
        "mp3", "m4a", "wav", "ogg", "flac", "aac" -> "音频"
        "zip", "cbz" -> "ZIP 压缩包"
        "rar", "7z", "tar", "gz" -> "压缩包"
        "apk" -> "安卓安装包"
        "" -> "文件"
        else -> "${ext.uppercase()} 文件"
    }
}

/** 系统分享：单文件用 FileProvider，多文件/文件夹暂不支持 */
private fun shareFile(context: android.content.Context, file: File, toast: (String) -> Unit) {
    if (file.isDirectory) {
        toast("暂不支持分享文件夹（可先压缩）")
        return
    }
    runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", file
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "*/*"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(android.content.Intent.createChooser(intent, "分享 ${file.name}"))
    }.onFailure { toast("分享失败：${it.message ?: "无可用应用"}") }
}

/**
 * 长按操作菜单（ModalBottomSheet）：
 * 打开方式（含以漫画模式打开）/ 复制 / 移动 / 重命名 / 多选 / 删除 / 压缩 / 属性 / 分享
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileActionSheet(
    file: File,
    canComic: Boolean,
    onDismiss: () -> Unit,
    onOpenAsComic: () -> Unit,
    onDefaultOpen: (File) -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onRename: () -> Unit,
    onMultiSelect: () -> Unit,
    onDelete: () -> Unit,
    onCompress: () -> Unit,
    onExtract: () -> Unit,
    onProperties: () -> Unit,
    onShare: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showOpenAs by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.padding(bottom = 16.dp)) {
            // 标题：图标 + 文件名 + 大小/类型
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                val (icon, tint) = iconFor(file)
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(file.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (file.isDirectory) "文件夹"
                        else "${Formatters.bytes(file.length())} · ${mimeOf(file.name)}",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                    )
                }
            }
            HorizontalDivider()

            val itemModifier = Modifier.fillMaxWidth()
            // 打开方式（子菜单）
            ListItem(
                headlineContent = { Text("打开方式") },
                leadingContent = { Icon(CalmIcons.OpenInNew, contentDescription = null) },
                trailingContent = { Icon(CalmIcons.ChevronRight, contentDescription = null) },
                modifier = itemModifier.clickable { showOpenAs = !showOpenAs }
            )
            if (showOpenAs) {
                // 方式列表：label → 动作（null 表示走默认打开 = dispatch）
                val openRows = ArrayList<Pair<String, (() -> Unit)?>>()
                if (file.isDirectory) {
                    openRows.add("进入文件夹" to null)
                } else {
                    val ext = file.extension.lowercase()
                    val types = com.example.calm.core.FileTypes
                    val isNovel = ext in types.ebook
                    val isArchive = ArchiveHelper.isArchive(file)
                    // playable 而非 video：mpd 不提供「用播放器打开」，避免必然失败
                    val isVideo = ext in types.playable || ext == "m3u8"
                    val isAudio = ext in types.audio
                    val isImage = ext in types.image
                    if (isNovel) openRows.add("用阅读器打开" to null)
                    if (isVideo || isAudio) openRows.add("用播放器打开" to null)
                    if (isImage) openRows.add("用图片查看器打开" to null)
                    if (isArchive) openRows.add("免解压预览" to null)
                }
                if (canComic) openRows.add("以漫画模式打开" to onOpenAsComic)
                if (openRows.isEmpty()) openRows.add("暂无可用方式" to null)
                openRows.forEach { (label, action) ->
                    ListItem(
                        headlineContent = { Text("  $label", fontSize = 14.sp) },
                        modifier = Modifier.padding(start = 24.dp).clickable {
                            if (action != null) action()
                            else {
                                onDismiss()
                                onDefaultOpen(file)
                            }
                        }
                    )
                }
            }

            val items = listOf(
                Triple("复制", CalmIcons.ContentCopy, onCopy),
                Triple("移动", CalmIcons.DriveFileMove, onMove),
                Triple("重命名", CalmIcons.DriveFileRenameOutline, onRename),
                Triple("多选", CalmIcons.Checklist, onMultiSelect),
                Triple("删除", Icons.Default.Delete, onDelete),
                Triple("压缩为 ZIP", CalmIcons.Archive, onCompress),
                Triple("属性", Icons.Default.Info, onProperties),
                Triple("分享", Icons.Default.Share, onShare)
            )
            items.forEach { (label, icon, action) ->
                ListItem(
                    headlineContent = { Text(label) },
                    leadingContent = { Icon(icon, contentDescription = null) },
                    colors = if (label == "删除") ListItemDefaults.colors(
                        headlineColor = MaterialTheme.colorScheme.error,
                        leadingIconColor = MaterialTheme.colorScheme.error
                    ) else ListItemDefaults.colors(),
                    modifier = itemModifier.clickable { action() }
                )
            }

            // 压缩包：长按菜单直接给解压入口，不用先进「免解压预览」再点解压（少一跳）
            if (!file.isDirectory && ArchiveHelper.isArchive(file)) {
                ListItem(
                    headlineContent = { Text("解压到当前目录") },
                    leadingContent = { Icon(CalmIcons.Archive, contentDescription = null) },
                    modifier = itemModifier.clickable { onExtract() }
                )
            }
        }
    }
}

// ================= 回收站 =================

/**
 * 回收站界面（定版清单 #13 · F2）：列表 / 还原 / 彻底删除 / 清空 / 保留天数设置。
 * 以整屏 Dialog 弹出，关闭时回触发上层 `onClose`（刷新文件列表）。
 */
@Composable
private fun TrashScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<TrashStore.TrashItem>>(emptyList()) }
    var totalSize by remember { mutableStateOf(0L) }
    var loading by remember { mutableStateOf(true) }
    var confirmPurge by remember { mutableStateOf(false) }
    var confirmDeleteItem by remember { mutableStateOf<TrashStore.TrashItem?>(null) }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    fun reload() {
        loading = true
        scope.launch {
            items = TrashStore.list(context)
            totalSize = TrashStore.totalSize(context)
            loading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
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
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "关闭")
                }
                Text(
                    text = "回收站 · ${items.size} 项 · ${Formatters.bytes(totalSize)}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                if (items.isNotEmpty()) {
                    TextButton(onClick = { confirmPurge = true }) {
                        Text("清空", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            HorizontalDivider()

            when {
                loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                items.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("回收站为空", color = MaterialTheme.colorScheme.outline, fontSize = 13.sp)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "删除的文件会移动到这里，保留 ${TrashStore.retentionDays(context)} 天后自动清理",
                                color = MaterialTheme.colorScheme.outline,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
                else -> {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(items, key = { it.id }) { item ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    if (item.isDir) CalmIcons.Folder else CalmIcons.Description,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${Formatters.bytes(item.size)} · 删除于 ${formatDate(item.trashedAt)}",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.outline
                                    )
                                    Text(
                                        text = item.originalPath,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.outline,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(onClick = {
                                    scope.launch {
                                        val r = TrashStore.restore(context, item.id)
                                        toast(
                                            when (r) {
                                                TrashStore.RestoreResult.OK -> "已还原"
                                                TrashStore.RestoreResult.COLLISION_RENAMED -> "原路径已占用，已改名还原"
                                                TrashStore.RestoreResult.SOURCE_MISSING -> "还原失败：文件已不存在"
                                                TrashStore.RestoreResult.FAILED -> "还原失败"
                                            }
                                        )
                                        reload()
                                    }
                                }) {
                                    Icon(CalmIcons.Restore, contentDescription = "还原", tint = MaterialTheme.colorScheme.primary)
                                }
                                IconButton(onClick = { confirmDeleteItem = item }) {
                                    Icon(Icons.Default.Delete, contentDescription = "彻底删除", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 清空确认
        if (confirmPurge) {
            AlertDialog(
                onDismissRequest = { confirmPurge = false },
                title = { Text("清空回收站") },
                text = { Text("将彻底删除回收站中全部 ${items.size} 项，无法恢复。确定？") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmPurge = false
                        scope.launch { TrashStore.clearAll(context); reload(); toast("已清空") }
                    }) { Text("清空", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { confirmPurge = false }) { Text("取消") } }
            )
        }

        // 单项彻底删除确认
        confirmDeleteItem?.let { item ->
            AlertDialog(
                onDismissRequest = { confirmDeleteItem = null },
                title = { Text("彻底删除") },
                text = { Text("将永久删除「${item.name}」，无法恢复。确定？") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDeleteItem = null
                        scope.launch {
                            TrashStore.permanentDelete(context, item.id)
                            reload()
                            toast("已彻底删除")
                        }
                    }) { Text("彻底删除", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { confirmDeleteItem = null }) { Text("取消") } }
            )
        }
    }
}
