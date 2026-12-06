package com.example.calm.reader

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import android.widget.Toast
import androidx.compose.foundation.background
import coil.compose.AsyncImage
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.defaultMinSize

/**
 * 统一纯文本阅读渲染组件（纯 UI，无业务依赖）
 * 小说阅读器 / 阶段六「网页阅读模式」/「RSS 阅读器」直接复用：
 * 传入分段正文 + ReaderStyle 即可渲染；排版设置用 [ReaderStyleSheet]。
 * - currentHighlight：听书当前段高亮（配合 autoScrollOnHighlight 自动滚动跟随）
 * - resetScrollKey：变化时滚动位置重置回顶部（如切换章节）
 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun UnifiedTextReaderView(
    paragraphs: List<String>,
    style: ReaderStyle,
    modifier: Modifier = Modifier,
    currentHighlight: Int = -1,
    autoScrollOnHighlight: Boolean = false,
    resetScrollKey: Any? = null,
    listState: LazyListState? = null,
    markedParagraphs: Set<Int> = emptySet(),
    onMark: ((paraIndex: Int, text: String) -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    // 点正文（段落或空白处）回调；阅读器用它切换顶/底栏显隐。有操作浮条时，单击先关浮条
    onTap: (() -> Unit)? = null
) {
    val typeface = rememberReaderTypeface(style.customFontPath)
    // 外部可传入共享 listState（进度条/书签定位用），未传则内部自持
    val internalListState = rememberLazyListState()
    val listState = listState ?: internalListState

    // 切换章节/文章时回到顶部。首次组合不处理，避免覆盖阅读器的「恢复上次位置」。
    // 注意不能只靠 key(resetScrollKey)：listState 在 key 之外 remember，
    // key 重建的只是 LazyColumn 组合，滚动位置仍留在旧内容上。
    var lastResetKey by remember { mutableStateOf(resetScrollKey) }
    LaunchedEffect(resetScrollKey) {
        if (resetScrollKey != lastResetKey) {
            lastResetKey = resetScrollKey
            listState.scrollToItem(0)
        }
    }

    // 听书高亮自动滚动跟随
    LaunchedEffect(currentHighlight, autoScrollOnHighlight, paragraphs.size) {
        if (autoScrollOnHighlight && currentHighlight in 0 until paragraphs.size) {
            listState.animateScrollToItem(currentHighlight, scrollOffset = -100)
        }
    }

    // 划词闭环：长按段落浮出操作条（翻译 / AI 解释 / 复制）
    val readerContext = LocalContext.current
    val readerScope = rememberCoroutineScope()
    var barPara by remember { mutableStateOf<String?>(null) }
    var barParaIdx by remember { mutableStateOf(-1) }
    var aiDialogText by remember { mutableStateOf<String?>(null) }
    var aiDialogMode by remember { mutableStateOf("ai") }
    // 被长按段落在正文容器里的上下边界（px），操作条据此锚定；容器高度用于判断上下方是否放得下
    var pressedTopPx by remember { mutableStateOf(0f) }
    var pressedBottomPx by remember { mutableStateOf(0f) }
    var containerHeightPx by remember { mutableIntStateOf(0) }
    val listDensity = LocalDensity.current
    // 段落在正文容器里的位置 = 外层 24dp padding + contentPadding.top + item.offset
    //（LazyListItemInfo.offset 相对「内容区起点」计，不含 beforeContentPadding，必须补回）
    fun locateParagraph(index: Int): Pair<Float, Float>? {
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
        val topPad = with(listDensity) { (24.dp + contentPadding.calculateTopPadding()).toPx() }
        return (topPad + info.offset) to (topPad + info.offset + info.size)
    }

    androidx.compose.runtime.key(resetScrollKey) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onSizeChanged { containerHeightPx = it.height }
                .background(Color(style.skin.background))
        ) {
        // 整列共享一个 SelectionContainer（原先每段一个，段落多时选择机制开销大）。
        // 系统自带的「复制/全选」气泡换成空实现：长按只弹 Calm 自己的操作条
        //（翻译/AI解释/复制/书签），避免两个菜单同时出现；拖拽选区手柄仍可用。
        CompositionLocalProvider(LocalTextToolbar provides NoOpTextToolbar) {
        SelectionContainer {
        LazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = style.horizontalPadding.dp,
                    vertical = 24.dp
                )
                // 空白处（上下留白）的点击：段落上的点击被 combinedClickable 先消费，不会重复触发
                .tapGestures(onTap)
        ) {
            itemsIndexed(paragraphs) { index, para ->
                val highlighted = index == currentHighlight
                if (para.startsWith("{{img:") && para.endsWith("}}")) {
                    AsyncImage(
                        model = para.removePrefix("{{img:").removeSuffix("}}"),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp)
                            .padding(bottom = style.paragraphSpacing.dp),
                        contentScale = androidx.compose.ui.layout.ContentScale.FillWidth
                    )
                    return@itemsIndexed
                }
                // 首行全角空格缩进（两个全角空格）
                val displayText = if (style.firstLineIndent && !para.startsWith("\u3000")) {
                    "\u3000\u3000$para"
                } else {
                    para
                }
                Text(
                    text = displayText,
                    color = Color(style.skin.textColor),
                    fontSize = style.fontSize.sp,
                    lineHeight = (style.fontSize * style.lineSpacing).sp,
                    fontFamily = typeface?.let { FontFamily(it) } ?: FontFamily.Default,
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = { if (barPara != null) barPara = null else onTap?.invoke() },
                            onLongClick = {
                                barPara = para; barParaIdx = index
                                locateParagraph(index)?.let { (t, b) -> pressedTopPx = t; pressedBottomPx = b }

                            }
                        )
                        .background(
                            color = when {
                                highlighted -> Color(style.skin.textColor).copy(alpha = 0.12f)
                                index in markedParagraphs -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                else -> Color.Transparent
                            },
                            shape = RoundedCornerShape(6.dp)
                        )
                        .padding(horizontal = 4.dp)
                        .padding(bottom = style.paragraphSpacing.dp)
                )
            }
        }
        }
        }
        // 划词操作浮条：锚定在被长按的段落旁（上方优先，放不下则下方），
        // 不再固定在底部——底部有进度条/功能栏，会被压住看不到。
        barPara?.let { paraText ->
            ParagraphActionBar(
                paragraphTopPx = pressedTopPx,
                paragraphBottomPx = pressedBottomPx,
                containerHeightPx = containerHeightPx,
                topLimitPx = with(listDensity) { contentPadding.calculateTopPadding().toPx() },
                bottomLimitPx = (containerHeightPx - with(listDensity) {
                    contentPadding.calculateBottomPadding().toPx()
                }).coerceAtLeast(0f)
            ) {
                TextButton(onClick = {
                    aiDialogText = paraText; aiDialogMode = "translate"; barPara = null
                }) { Text("翻译", color = Color.White, fontSize = 13.sp) }
                TextButton(onClick = {
                    aiDialogText = paraText; aiDialogMode = "ai"; barPara = null
                }) { Text("AI 解释", color = Color.White, fontSize = 13.sp) }
                TextButton(onClick = {
                    val cm = readerContext.getSystemService(Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("calm", paraText))
                    Toast.makeText(readerContext, "已复制", Toast.LENGTH_SHORT).show()
                    barPara = null
                }) { Text("复制", color = Color.White, fontSize = 13.sp) }
                if (onMark != null && barParaIdx >= 0) {
                    TextButton(onClick = {
                        onMark(barParaIdx, paraText)
                        barPara = null
                    }) { Text("书签", color = Color.White, fontSize = 13.sp) }
                }
                TextButton(onClick = { barPara = null }) {
                    Text("关闭", color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp)
                }
            }
        }
        }

        aiDialogText?.let { sel ->
            ReaderTextActionDialog(
                text = sel,
                mode = aiDialogMode,
                onDismiss = { aiDialogText = null }
            )
        }
    }
}

/** 可空的点击手势：onTap 为 null 时不挂 pointerInput，避免无谓的手势节点 */
private fun Modifier.tapGestures(onTap: (() -> Unit)?): Modifier =
    if (onTap == null) this else pointerInput(onTap) { detectTapGestures { onTap() } }

/** 空的系统文本工具栏：屏蔽长按后安卓自带的「复制/全选」气泡 */
private object NoOpTextToolbar : TextToolbar {
    override val status: TextToolbarStatus = TextToolbarStatus.Hidden
    override fun showMenu(
        rect: androidx.compose.ui.geometry.Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?
    ) = Unit
    override fun hide() = Unit
}

/**
 * 段落操作浮条：优先贴在被长按段落上方，上方放不下则贴下方，都放不下则落在段落中部。
 * 底部固定位置会被进度条/功能栏盖住，所以不再使用。
 */
@Composable
private fun BoxScope.ParagraphActionBar(
    paragraphTopPx: Float,
    paragraphBottomPx: Float,
    containerHeightPx: Int,
    // 可用区间：正文留白区的上下界（避开顶栏/底栏），浮条不越界
    topLimitPx: Float,
    bottomLimitPx: Float,
    content: @Composable RowScope.() -> Unit
) {
    val density = LocalDensity.current
    var barHeightPx by remember { mutableIntStateOf(0) }
    val gap = with(density) { 6.dp.toPx() }
    val barH = barHeightPx.toFloat()
    val top = paragraphTopPx
    val bottom = paragraphBottomPx.takeIf { it > 0f } ?: top
    val y = when {
        containerHeightPx <= 0 || top <= 0f -> Float.NaN // 拿不到段落位置：退回底部居中
        top - gap - barH >= topLimitPx -> top - gap - barH
        bottom + gap + barH <= bottomLimitPx -> bottom + gap
        else -> ((top + bottom) / 2f - barH / 2f).coerceIn(topLimitPx, (bottomLimitPx - barH).coerceAtLeast(topLimitPx))
    }
    val barModifier = if (y.isNaN()) {
        Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
    } else {
        Modifier.align(Alignment.TopCenter).offset { IntOffset(0, y.toInt()) }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = barModifier
            .onSizeChanged { barHeightPx = it.height }
            .shadow(6.dp, RoundedCornerShape(24.dp))
            .background(Color.Black.copy(alpha = 0.92f), RoundedCornerShape(24.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
        content = content
    )
}

/**
 * 划词结果弹窗：mode="translate" 先走翻译服务，失败回落 AI 翻译；
 * mode="ai" 走 AI 流式解释。均可见失败原因（防御性设计）。
 */
@Composable
private fun ReaderTextActionDialog(text: String, mode: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(true) }

    LaunchedEffect(text, mode) {
        busy = true; error = null; result = ""
        if (mode == "translate") {
            val direct = runCatching { com.example.calm.plugins.translateTextToChinese(text) }
                .getOrNull()
            if (direct != null) {
                result = direct; busy = false
            } else {
                // 降级路径：翻译服务失败 → AI 翻译
                try {
                    val config = com.example.calm.plugins.ai.AiAssistantManager.loadConfig(context)
                    result = com.example.calm.plugins.ai.AiAssistantManager.chatStream(
                        config,
                        listOf(
                            "system" to "你是翻译引擎，把用户文本翻译成简体中文，只输出译文。",
                            "user" to text
                        )
                    ) { result = it }
                    busy = false
                } catch (e: Exception) {
                    error = "翻译失败，且未配置 AI 或 AI 也失败：${e.message ?: e.javaClass.simpleName}"
                    busy = false
                }
            }
        } else {
            try {
                val config = com.example.calm.plugins.ai.AiAssistantManager.loadConfig(context)
                result = com.example.calm.plugins.ai.AiAssistantManager.chatStream(
                    config,
                    listOf(
                        "system" to "你是阅读助手，用简体中文解释用户给出的文本（含义/背景/生词），简洁清晰。",
                        "user" to text
                    )
                ) { result = it }
                busy = false
            } catch (e: Exception) {
                error = "AI 未配置或请求失败：${e.message ?: e.javaClass.simpleName}"
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (mode == "translate") "翻译" else "AI 解释") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (busy && result.isEmpty()) {
                    Text("正在请求…", color = MaterialTheme.colorScheme.outline, fontSize = 14.sp)
                }
                if (result.isNotEmpty()) {
                    SelectionContainer {
                        Text(result, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                }
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    Text(
                        "可在 浏览器菜单 → AI 设置 配置模型",
                        color = MaterialTheme.colorScheme.outline, fontSize = 12.sp
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

/** 自定义字体实时加载（缓存，路径变化才重载；加载失败回退默认字体） */
@Composable
private fun rememberReaderTypeface(path: String?): Typeface? = remember(path) {
    path?.takeIf { it.isNotBlank() }?.let { p ->
        runCatching { Typeface.createFromFile(p) }.getOrNull()
    }
}

/**
 * 排版设置面板：预设皮肤 / 字号 / 行距 / 段距 / 边距 / 自定义字体导入（.ttf/.otf 实时渲染）
 * 配置按 [scene] 独立保存（DataStore），场景间互不影响。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ReaderStyleSheet(
    context: Context,
    scene: ReaderScene,
    style: ReaderStyle,
    onStyleChange: (ReaderStyle) -> Unit,
    onDismiss: () -> Unit,
    extraContent: (@Composable () -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }

    fun update(next: ReaderStyle) {
        onStyleChange(next)
        scope.launch { ReaderSettings.save(context, scene, next) }
    }

    // 本地字体文件选择器（SAF）：拷贝到应用私有目录后持久化路径
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val fontPath = withContext(Dispatchers.IO) {
                importFontFile(context, uri)
            }
            importing = false
            if (fontPath != null) {
                update(style.copy(customFontPath = fontPath))
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "排版设置 · ${scene.label}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { update(ReaderStyle(skin = style.skin, customFontPath = style.customFontPath)) }) {
                    Text("恢复默认", fontSize = 12.sp)
                }
            }

            // 预设皮肤
            Text("皮肤", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(ReaderSkin.entries.size) { index ->
                    val skin = ReaderSkin.entries[index]
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(skin.background))
                                .border(
                                    width = if (skin == style.skin) 2.dp else 1.dp,
                                    color = if (skin == style.skin) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                                    },
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable { update(style.copy(skin = skin)) }
                        ) {
                            Text("字", color = Color(skin.textColor), fontSize = 16.sp)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(skin.label, fontSize = 10.sp)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // 字号
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("字号", fontSize = 12.sp, modifier = Modifier.width(52.dp))
                IconButton(
                    onClick = { update(style.copy(fontSize = (style.fontSize - 1).coerceAtLeast(12))) }
                ) { Text("-", fontWeight = FontWeight.Bold) }
                Text("${style.fontSize}", modifier = Modifier.width(36.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                IconButton(
                    onClick = { update(style.copy(fontSize = (style.fontSize + 1).coerceAtMost(34))) }
                ) { Text("+", fontWeight = FontWeight.Bold) }
            }

            // 行距
            LabeledSlider("行距", style.lineSpacing, 1.0f, 2.4f) {
                update(style.copy(lineSpacing = it))
            }

            // 段间距
            LabeledIntSlider("段距", style.paragraphSpacing, 0, 32, "dp") {
                update(style.copy(paragraphSpacing = it))
            }

            // 左右边距
            LabeledIntSlider("边距", style.horizontalPadding, 8, 48, "dp") {
                update(style.copy(horizontalPadding = it))
            }

            // 首行缩进
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {
                Text("首行缩进（全角空格）", fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                Switch(
                    checked = style.firstLineIndent,
                    onCheckedChange = { update(style.copy(firstLineIndent = it)) }
                )
            }

            Spacer(Modifier.height(8.dp))

            // 自定义字体
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("字体", fontSize = 12.sp)
                    Text(
                        text = if (style.customFontPath != null) {
                            "自定义：" + File(style.customFontPath).name
                        } else {
                            "系统默认"
                        },
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1
                    )
                }
                TextButton(onClick = { fontPicker.launch(arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream")) }) {
                    Text(if (importing) "导入中…" else "导入字体", fontSize = 12.sp)
                }
                if (style.customFontPath != null) {
                    TextButton(onClick = { update(style.copy(customFontPath = null)) }) {
                        Text("默认", fontSize = 12.sp)
                    }
                }
            }

            if (extraContent != null) {
                Spacer(Modifier.height(8.dp))
                extraContent()
            }
        }
    }
}

/** SAF 选择字体 → 拷贝到 filesDir/reader_fonts → 返回持久化路径 */
private suspend fun importFontFile(context: Context, uri: Uri): String? = runCatching {
    val displayName = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
    } ?: "custom_font.ttf"
    val dir = File(context.filesDir, "reader_fonts").apply { mkdirs() }
    val safeName = displayName.substringAfterLast('/').ifBlank { "custom_font.ttf" }
    val target = File(dir, safeName)
    context.contentResolver.openInputStream(uri)?.use { input ->
        target.outputStream().use { output -> input.copyTo(output) }
    } ?: return null
    target.absolutePath
}.getOrNull()

@Composable
private fun LabeledSlider(label: String, value: Float, min: Float, max: Float, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, modifier = Modifier.width(52.dp))
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = min..max,
            modifier = Modifier.weight(1f)
        )
        Text(String.format("%.1f", value), fontSize = 12.sp, modifier = Modifier.width(40.dp))
    }
}

@Composable
private fun LabeledIntSlider(label: String, value: Int, min: Int, max: Int, unit: String, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, modifier = Modifier.width(52.dp))
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.toInt()) },
            valueRange = min.toFloat()..max.toFloat(),
            modifier = Modifier.weight(1f)
        )
        Text("$value$unit", fontSize = 12.sp, modifier = Modifier.width(44.dp))
    }
}


