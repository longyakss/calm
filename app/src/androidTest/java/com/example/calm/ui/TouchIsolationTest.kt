package com.example.calm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/**
 * 触摸隔离（ui/TouchIsolation.kt）回归：叠在前面的整页覆盖层，根节点带 blockTouchPassthrough 时，
 * 点在没有 pointer-input 的空白处（进度圈/文字）不能漏给同一 Box 里更靠后的兄弟节点。
 * 背景：阅读器加载中点屏幕会触发底下的浏览器网页（2026-12-03）。
 * 运行：./gradlew :app:connectedDebugAndroidTest（跑完会卸载 app，见 TESTING.md）
 */
@RunWith(AndroidJUnit4::class)
class TouchIsolationTest {

    @get:Rule
    val rule = createComposeRule()

    /** 后面的兄弟节点（相当于浏览器 WebView）+ 前面的覆盖层（加载态：只有一圈进度指示器） */
    private fun setLoadingOverlayScene(behindTaps: AtomicInteger, overlayModifier: Modifier) {
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().clickable { behindTaps.incrementAndGet() })
                Box(overlayModifier) {
                    CircularProgressIndicator()
                }
            }
        }
    }

    @Test
    fun blankOverlayWithoutShield_letsTapThroughToSiblingBehind() {
        // 对照：说明为什么需要隔离。Compose 命中测试只认带 pointer-input 的节点，
        // 这条挂了说明框架行为变了，blockTouchPassthrough 可以重新评估
        val behindTaps = AtomicInteger(0)
        setLoadingOverlayScene(behindTaps, Modifier.fillMaxSize().background(Color.Red))
        rule.onRoot().performClick()
        rule.waitForIdle()
        assertEquals(1, behindTaps.get())
    }

    @Test
    fun blankOverlayWithShield_blocksTapFromSiblingBehind() {
        val behindTaps = AtomicInteger(0)
        setLoadingOverlayScene(behindTaps, Modifier.fillMaxSize().blockTouchPassthrough().background(Color.Red))
        rule.onRoot().performClick()
        rule.waitForIdle()
        assertEquals(0, behindTaps.get())
    }

    @Test
    fun shield_doesNotBreakClicksInsideOverlay() {
        val behindTaps = AtomicInteger(0)
        val overlayClicks = AtomicInteger(0)
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().clickable { behindTaps.incrementAndGet() })
                Box(Modifier.fillMaxSize().blockTouchPassthrough()) {
                    Button(
                        onClick = { overlayClicks.incrementAndGet() },
                        modifier = Modifier.fillMaxSize()
                    ) { Text("overlay") }
                }
            }
        }
        rule.onNodeWithText("overlay").performClick()
        rule.waitForIdle()
        assertEquals(1, overlayClicks.get())
        assertEquals(0, behindTaps.get())
    }
}
