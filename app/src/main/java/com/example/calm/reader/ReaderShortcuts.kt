package com.example.calm.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 阅读快捷键：阅读场景（漫画/小说）下音量键映射为翻页/翻章
 * - Activity dispatchKeyEvent 检测 [active] 后转发音量事件
 * - 阅读器界面 collect [pageDelta] 执行翻页（+1 下一页/章，-1 上一页/章）
 */
object ReaderShortcuts {

    @Volatile
    var active: Boolean = false

    private val _pageDelta = MutableSharedFlow<Int>(extraBufferCapacity = 16)
    val pageDelta: SharedFlow<Int> = _pageDelta.asSharedFlow()

    fun emit(delta: Int) {
        _pageDelta.tryEmit(delta)
    }

    fun markActive(value: Boolean) {
        active = value
    }
}

/** 阅读器界面挂载/卸载时标记音量键接管状态（在阅读器 Composable 内调用） */
@Composable
fun ReaderShortcutsActiveMarker() {
    DisposableEffect(Unit) {
        ReaderShortcuts.markActive(true)
        onDispose { ReaderShortcuts.markActive(false) }
    }
}
