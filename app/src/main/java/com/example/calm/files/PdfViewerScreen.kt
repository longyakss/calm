package com.example.calm.files

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * PDF 查看器（只读）：PdfRenderer 顺序渲染 + HorizontalPager 左右翻页。
 * - 每页双倍分辨率渲染；页内双指缩放/拖动，双击放大/复原
 * - 左右滑动翻页（缩放状态下手势优先页内操作，复原后恢复翻页）
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PdfViewerOverlay(
    file: File,
    onDismiss: () -> Unit
) {
    // 原实现把全部页渲染成 Bitmap 存进列表（A4 2x ≈ 8MB/页，100 页 ≈ 800MB，必然 OOM）。
    // 现改为：只记录页数，每页按需渲染成磁盘缓存 JPEG（复用 ComicReaderScreen 的成熟做法），
    // UI 层用 AsyncImage 加载 —— 内存里只有当前 1~2 页的解码位图，且由 Coil 自己回收。
    val context = LocalContext.current
    var pageCount by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val pagerState = rememberPagerState(pageCount = { pageCount })

    LaunchedEffect(file) {
        pageCount = withContext(Dispatchers.IO) { openPdfAndCount(file) }
            .also { if (it <= 0) error = "无法打开 PDF（可能已加密或文件损坏）" }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            // 顶部栏：返回 + 文件名 + 页码
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "关闭")
                }
                Column(modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1
                    )
                    Text(
                        text = when {
                            error != null -> "打开失败"
                            pageCount <= 0 -> "正在打开…"
                            else -> "第 ${pagerState.currentPage + 1} / $pageCount 页（左右滑动翻页）"
                        },
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }

            if (error != null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(error!!, color = MaterialTheme.colorScheme.error)
                }
            } else {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize()
                ) { index ->
                    ZoomablePdfPage(
                        file = file,
                        pageIndex = index,
                        contentDescription = "第 ${index + 1} 页"
                    )
                }
            }
        }
    }
}

/**
 * 单页：双指缩放/拖动；双击放大↔复原（1x 时手势穿透给 Pager 翻页）。
 * 图片来自磁盘缓存（按需渲染），由 Coil 负责解码与内存回收。
 */
@Composable
private fun ZoomablePdfPage(file: File, pageIndex: Int, contentDescription: String) {
    val context = LocalContext.current
    // 缓存文件路径；未渲染时先显示占位，渲染完成后重新组合加载
    var pageFile by remember(file, pageIndex) { mutableStateOf<java.io.File?>(null) }
    var renderFailed by remember(file, pageIndex) { mutableStateOf(false) }
    LaunchedEffect(file, pageIndex) {
        pageFile = withContext(Dispatchers.IO) { renderPdfPageToCacheFile(context, file, pageIndex) }
        renderFailed = pageFile == null
    }

    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(vertical = 4.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        // 加载磁盘缓存的页面图（Coil 负责解码/内存回收）；渲染中显示占位、失败给可见提示
        when {
            pageFile == null && !renderFailed -> CircularProgressIndicator(
                modifier = Modifier.size(32.dp),
                strokeWidth = 3.dp
            )
            renderFailed -> Text(
                "第 ${pageIndex + 1} 页渲染失败",
                color = MaterialTheme.colorScheme.error,
                fontSize = 13.sp
            )
        }
        if (pageFile != null) coil.compose.AsyncImage(
            model = pageFile,
            contentDescription = contentDescription,
            // Fit 而非 FillWidth:横屏时 FillWidth 会按长边撑满宽度,竖版页高度溢出屏幕
            // 导致看不到完整页面;Fit 保证任意方向下整页完整可见(双击/双指放大看细节)
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                // 仅在放大时接管手势；1x 时不挂变换手势，滑动翻页不受影响
                .pointerInput(scale > 1.01f) {
                    if (scale > 1.01f) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 8f)
                            offset = offset + pan
                            if (scale <= 1.01f) reset()
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1.01f) reset() else scale = 2.5f
                        }
                    )
                }
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                }
        )
    }
}

/** 打开 PDF 读取页数（不做任何渲染，开销极小）；失败返回 0 */
private fun openPdfAndCount(pdfFile: File): Int = runCatching {
    android.os.ParcelFileDescriptor.open(pdfFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        android.graphics.pdf.PdfRenderer(pfd).use { it.pageCount }
    }
}.getOrDefault(0)

/**
 * 按需渲染单页到磁盘缓存 JPEG（2x 缩放保证清晰度）。
 * 与 ComicReaderScreen.renderPdfPageToCache 同思路：渲染后立即 recycle 位图，
 * 内存里不留 Bitmap，只留文件。缓存目录按「文件名 + 文件大小」区分，换书自动分目录。
 */
private fun renderPdfPageToCacheFile(
    context: android.content.Context,
    pdfFile: File,
    pageIndex: Int
): File? = runCatching {
    val safeName = pdfFile.name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
    val cacheDir = File(context.cacheDir, "pdf_view/" + safeName + "_" + pdfFile.length() % 1000000)
    cacheDir.mkdirs()
    val dest = File(cacheDir, "page_$pageIndex.jpg")
    if (dest.exists() && dest.length() > 0) return dest

    android.os.ParcelFileDescriptor.open(pdfFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        android.graphics.pdf.PdfRenderer(pfd).use { renderer ->
            if (pageIndex >= renderer.pageCount) return null
            renderer.openPage(pageIndex).use { page ->
                val scale = 2f
                val w = (page.width * scale).toInt()
                val h = (page.height * scale).toInt()
                val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    val matrix = android.graphics.Matrix().apply { setScale(scale, scale) }
                    page.render(bmp, null, matrix, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    dest.outputStream().use { out ->
                        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
                    }
                } finally {
                    bmp.recycle() // 渲染完立刻释放，内存里不留整页位图
                }
            }
        }
    }
    dest.takeIf { it.exists() && it.length() > 0 }
}.getOrNull()
