package com.example.calm.reader

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import coil.compose.AsyncImage
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.foundation.horizontalScroll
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
fun UnifiedTextReaderView(
    paragraphs: List<String>,
    style: ReaderStyle,
    modifier: Modifier = Modifier,
    currentHighlight: Int = -1,
    autoScrollOnHighlight: Boolean = false,
    resetScrollKey: Any? = null
) {
    val typeface = rememberReaderTypeface(style.customFontPath)
    val listState = rememberLazyListState()

    // 听书高亮自动滚动跟随
    LaunchedEffect(currentHighlight, autoScrollOnHighlight, paragraphs.size) {
        if (autoScrollOnHighlight && currentHighlight in 0 until paragraphs.size) {
            listState.animateScrollToItem(currentHighlight, scrollOffset = -100)
        }
    }

    androidx.compose.runtime.key(resetScrollKey) {
        LazyColumn(
            state = listState,
            modifier = modifier
                .fillMaxSize()
                .background(Color(style.skin.background))
                .padding(
                    horizontal = style.horizontalPadding.dp,
                    vertical = 24.dp
                )
        ) {
            itemsIndexed(paragraphs) { index, para ->
                val highlighted = index == currentHighlight
                // 表格：连续 {{tbl:}} 行合并为一张表（docx 目录表等），渲染成真正的网格
                if (para.startsWith("{{tbl:")) {
                    val startIdx = index
                    var endIdx = index
                    while (endIdx + 1 < paragraphs.size && paragraphs[endIdx + 1].startsWith("{{tbl:")) endIdx++
                    val rows = (startIdx..endIdx).map { i ->
                        paragraphs[i].removePrefix("{{tbl:").removeSuffix("}}")
                            .split('	').filterIndexed { ci, cell -> cell.isNotBlank() || ci == 0 }
                    }
                    ReaderTable(
                        rows = rows,
                        style = style,
                        fontFamily = typeface?.let { FontFamily(it) } ?: FontFamily.Default,
                        modifier = Modifier.padding(bottom = style.paragraphSpacing.dp)
                    )
                    return@itemsIndexed
                }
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
                        .background(
                            color = if (highlighted) {
                                Color(style.skin.textColor).copy(alpha = 0.12f)
                            } else {
                                Color.Transparent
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
    onDismiss: () -> Unit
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


/**
 * 阅读器内表格渲染（docx 表格）：首行作表头，等宽列自适应，带边框底色。
 * 列宽 1fr 均分；单元格文字超出自动换行。
 */
@Composable
private fun ReaderTable(
    rows: List<List<String>>,
    style: ReaderStyle,
    fontFamily: FontFamily,
    modifier: Modifier = Modifier
) {
    if (rows.isEmpty()) return
    val colCount = rows.maxOf { it.size }.coerceAtLeast(1)
    val textColor = Color(style.skin.textColor)
    val headerBg = textColor.copy(alpha = 0.10f)
    val border = textColor.copy(alpha = 0.35f)
    val cellFont = (style.fontSize - 1).coerceAtLeast(11).sp

    Column(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp),
    ) {
        rows.forEachIndexed { r, row ->
            val isHeader = r == 0 && rows.size > 1
            Row(modifier = Modifier.fillMaxWidth()) {
                for (c in 0 until colCount) {
                    val text = row.getOrNull(c).orEmpty()
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 72.dp)
                            .border(0.6.dp, border)
                            .background(if (isHeader) headerBg else Color.Transparent)
                            .padding(horizontal = 6.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = text,
                            color = textColor,
                            fontSize = cellFont,
                            lineHeight = (cellFont.value * 1.4f).sp,
                            fontFamily = fontFamily,
                            fontWeight = if (isHeader) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }
}
