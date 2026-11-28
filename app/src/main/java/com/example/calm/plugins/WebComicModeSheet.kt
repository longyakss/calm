package com.example.calm.plugins

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.calm.browser.BrowserTabManager
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONTokener

/** 网页漫画模式扫描脚本：与批量抓图一致（去重 + 过滤小图标） */
private const val COMIC_SCAN_JS = IMAGE_SCAN_JS

/**
 * 网页漫画模式（仅网页浏览态）：提取当前网页全部图片，条漫式上下无缝连续滚动
 */
@Composable
fun WebComicModeSheet(manager: BrowserTabManager, onDismiss: () -> Unit) {
    // 返回键：退出漫画模式回到当前网页
    androidx.activity.compose.BackHandler { onDismiss() }
    val context = LocalContext.current
    val tab = manager.currentTab()

    var urls by remember { mutableStateOf<List<String>>(emptyList()) }
    var scanning by remember { mutableStateOf(true) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val currentPage by remember {
        androidx.compose.runtime.derivedStateOf { listState.firstVisibleItemIndex + 1 }
    }
    var showJumpDialog by remember { mutableStateOf(false) }
    var jumpInput by remember { mutableStateOf("") }
    var sliderPos by remember { mutableStateOf(1f) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    fun scan() {
        val webView = tab?.webView
        if (webView == null) {
            scanning = false
            return
        }
        scanning = true
        webView.evaluateJavascript(COMIC_SCAN_JS) { json ->
            urls = runCatching {
                val raw = JSONTokener(json ?: "null").nextValue().toString()
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
            }.getOrDefault(emptyList())
            scanning = false
        }
    }

    LaunchedEffect(tab?.id) { scan() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "退出", tint = Color.White)
                }
                Text(
                    text = if (urls.isEmpty()) "漫画模式" else "$currentPage / ${urls.size}",
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f).clickable {
                        if (urls.isNotEmpty()) {
                            jumpInput = currentPage.toString()
                            showJumpDialog = true
                        }
                    }
                )
                IconButton(onClick = { scan() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "重新扫描", tint = Color.White)
                }
            }

            when {
                scanning -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Color.White)
                    }
                }
                urls.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("未发现网页图片", color = Color.White)
                    }
                }
                else -> {
                    Column(Modifier.fillMaxSize()) {
                    // 底部进度条：拖动跳页
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "$currentPage",
                            color = Color.White,
                            fontSize = 11.sp
                        )
                        Slider(
                            value = sliderPos.coerceIn(1f, urls.size.toFloat()),
                            onValueChange = { sliderPos = it },
                            onValueChangeFinished = {
                                scope.launch {
                                    listState.scrollToItem(
                                        (sliderPos.toInt() - 1).coerceIn(0, urls.size - 1)
                                    )
                                }
                            },
                            valueRange = 1f..urls.size.toFloat(),
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                        )
                        Text(
                            text = "${urls.size}",
                            color = Color.White,
                            fontSize = 11.sp
                        )
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        items(urls, key = { it }) { url ->
                            ZoomableComicImage(
                                url = url,
                                contentDescription = "第 $currentPage 页"
                            )
                        }
                    }
                    }
                }
            }
        }

        // 跳页输入对话框：点击顶栏页码弹出
        if (showJumpDialog) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showJumpDialog = false },
                title = { Text("跳转到页") },
                text = {
                    androidx.compose.material3.OutlinedTextField(
                        value = jumpInput,
                        onValueChange = { jumpInput = it.filter { ch -> ch.isDigit() } },
                        label = { Text("页码（1-${urls.size}）") },
                        singleLine = true
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            val target = jumpInput.toIntOrNull()
                            if (target != null && urls.isNotEmpty()) {
                                scope.launch {
                                    listState.scrollToItem(
                                        (target - 1).coerceIn(0, urls.size - 1)
                                    )
                                }
                            }
                            showJumpDialog = false
                        }
                    ) { Text("跳转") }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { showJumpDialog = false }) {
                        Text("取消")
                    }
                }
            )
        }
    }
}

/**
 * 条漫单图：双指捏合缩放（1x-5x）+ 放大后拖动平移 + 双击放大/复位。
 * 与 ComicReaderScreen 同手感：未放大时手势不消费，LazyColumn 正常滚动；
 * 放大后消费全部事件（单指拖动=平移图片，列表不滚动），缩回 1x 复位并恢复滚动。
 */
@Composable
private fun ZoomableComicImage(url: String, contentDescription: String) {
    var scale by remember(url) { mutableStateOf(1f) }
    var offset by remember(url) { mutableStateOf(Offset.Zero) }
    var boxSize by remember(url) { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }

    AsyncImage(
        model = url,
        contentDescription = contentDescription,
        contentScale = ContentScale.FillWidth,
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { boxSize = it }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            }
            .pointerInput(url) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        // 缩放中或已放大:接管全部事件(阻断列表滚动);1x 纯滚动不消费
                        if (zoom != 1f || scale > 1f) {
                            scale = (scale * zoom).coerceIn(1f, 5f)
                            if (scale > 1f) {
                                // 平移边界:最多把图片边缘拖到与容器边缘对齐,不让画面拖丢
                                val maxX = boxSize.width * (scale - 1f) / 2f
                                val maxY = boxSize.height * (scale - 1f) / 2f
                                offset = Offset(
                                    (offset.x + pan.x).coerceIn(-maxX, maxX),
                                    (offset.y + pan.y).coerceIn(-maxY, maxY)
                                )
                            } else {
                                offset = Offset.Zero // 缩回 1x 复位,恢复列表滚动
                            }
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(url) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    }
                )
            }
    )
}
