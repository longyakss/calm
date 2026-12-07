package com.example.calm.media

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * 网页视频「悬浮播放图标」（定版 #9 · 参考 Alook）。
 *
 * 行为：网页里检测到视频播放（直链或 YouTube blob）后，**不再自动弹窗**，
 * 而是在页面浮出一个播放图标；用户点它才拉起统一播放器。图标可拖动，避免看网页时被弹窗打断。
 *
 * 两种源：
 * - url（直链）：拉起 CalmVideoPlayerScreen（带下载键 + 跨 App PiP）
 * - embedUrl（YouTube 等 SABR 流无直链）：拉起 embed 小窗
 */
object WebVideoBadge {

    var url by mutableStateOf<String?>(null)
        private set
    var embedUrl by mutableStateOf<String?>(null)
        private set
    var title by mutableStateOf("")
        private set
    var pageUrl by mutableStateOf("")
        private set

    val has: Boolean get() = url != null || embedUrl != null

    /** 直链视频（B 站 playurl、普通 mp4/m3u8 等可下载直链）。 */
    fun showDirect(directUrl: String, videoTitle: String) {
        url = directUrl
        embedUrl = null
        title = videoTitle
    }

    /** 无直链的视频（YouTube SABR/DASH）：用官方 embed 页兜底播放。 */
    fun showEmbed(embed: String, page: String, videoTitle: String) {
        url = null
        embedUrl = embed
        pageUrl = page
        title = videoTitle
    }

    fun clear() {
        url = null
        embedUrl = null
    }
}

/**
 * 悬浮播放图标：圆钮，点按/长按均拉起播放器；拖动改变位置。
 * 外层应在 Box 中给 `Modifier.align(Alignment.BottomEnd)` 之类定位。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun WebVideoBadgeFab(modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val context = LocalContext.current
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }
    val screenW = context.resources.displayMetrics.widthPixels.toFloat()
    val screenH = context.resources.displayMetrics.heightPixels.toFloat()
    val density = context.resources.displayMetrics.density
    val sizePx = 56 * density
    val marginPx = 16 * density

    Box(
        modifier = modifier
            .graphicsLayer {
                translationX = offsetX
                translationY = offsetY
            }
            .size(56.dp)
            .clip(CircleShape)
            .background(Color(0xEE1E1E22))
            .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.9f), CircleShape)
            // 点按与长按都拉起播放器（Alook 式：长按视频画面出入口，这里图标本身就是入口）
            .combinedClickable(onClick = onOpen, onLongClick = onOpen)
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    offsetX = (offsetX + dragAmount.x)
                        .coerceIn(-(screenW - sizePx - marginPx), marginPx)
                    offsetY = (offsetY + dragAmount.y)
                        .coerceIn(-(screenH - sizePx - 160 * density), 120 * density)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Default.PlayArrow,
            contentDescription = "播放视频",
            tint = Color.White,
            modifier = Modifier.size(28.dp)
        )
    }
}
