package com.example.calm.core

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/**
 * 全局主题与防蓝光护眼遮罩管理器
 * - 深色模式三态：跟随系统 / 强制亮色 / 强制深色
 * - 全部设置 SharedPreferences 持久化
 */
object ThemeManager {

    /**
     * 8 套预置主题色（复刻旧版 TH-001，命名沿用旧版）。
     * lightPrimary / darkPrimary 分别用于亮色与深色模式（深色取 Material 200 系亮值）。
     */
    enum class AppThemeColor(val label: String, val lightPrimary: Color, val darkPrimary: Color) {
        BLUE("静谧蓝", Color(0xFF1976D2), Color(0xFF90CAF9)),
        GREEN("翡翠绿", Color(0xFF2E7D32), Color(0xFFA5D6A7)),
        ORANGE("琥珀橙", Color(0xFFE65100), Color(0xFFFFCC80)),
        RED("玫瑰红", Color(0xFFC62828), Color(0xFFEF9A9A)),
        PURPLE("薰衣草紫", Color(0xFF6A1B9A), Color(0xFFCE93D8)),
        BROWN("巧克力棕", Color(0xFF3E2723), Color(0xFFBCAAA4)),
        MINT("薄荷绿", Color(0xFF00695C), Color(0xFF80CBC4)),
        PINK("樱花粉", Color(0xFFAD1457), Color(0xFFF48FB1)),
    }

    const val MODE_SYSTEM = "system"
    const val MODE_LIGHT = "light"
    const val MODE_DARK = "dark"

    var darkModeMode by mutableStateOf(MODE_SYSTEM)
    var themeColor by mutableStateOf(AppThemeColor.BLUE)
    var eyeShieldEnabled by mutableStateOf(false)
    var eyeShieldAlpha by mutableStateOf(0.25f)

    private val eyeShieldTint = Color(0xFFFFB74D)
    private var prefs: android.content.SharedPreferences? = null

    /** 在 Application/Activity 创建期调用（幂等），加载持久化配置 */
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.getSharedPreferences("calm_theme_prefs", Context.MODE_PRIVATE)
        prefs = p
        darkModeMode = p.getString("darkModeMode", MODE_SYSTEM) ?: MODE_SYSTEM
        themeColor = AppThemeColor.entries.firstOrNull { it.name == p.getString("themeColor", null) }
            ?: AppThemeColor.BLUE
        eyeShieldEnabled = p.getBoolean("eyeShieldEnabled", false)
        eyeShieldAlpha = p.getFloat("eyeShieldAlpha", 0.25f)
    }

    private fun persist() {
        prefs?.edit()
            ?.putString("darkModeMode", darkModeMode)
            ?.putString("themeColor", themeColor.name)
            ?.putBoolean("eyeShieldEnabled", eyeShieldEnabled)
            ?.putFloat("eyeShieldAlpha", eyeShieldAlpha)
            ?.apply()
    }

    fun applyDarkModeMode(mode: String) {
        darkModeMode = mode
        persist()
    }

    fun applyThemeColor(color: AppThemeColor) {
        themeColor = color
        persist()
    }

    fun applyEyeShieldEnabled(enabled: Boolean) {
        eyeShieldEnabled = enabled
        persist()
    }

    fun applyEyeShieldAlpha(alpha: Float) {
        eyeShieldAlpha = alpha.coerceIn(0.05f, 0.70f)
        persist()
    }

    @Composable
    fun AppThemeWrapper(content: @Composable () -> Unit) {
        val systemDark = isSystemInDarkTheme()
        val dark = when (darkModeMode) {
            MODE_DARK -> true
            MODE_LIGHT -> false
            else -> systemDark
        }
        // remember：ColorScheme 对象只在暗色/主题色变化时重建。
        // 否则护眼蒙层 alpha 滑动等任何重组都会 new 一份 ColorScheme，
        // 进而让整棵 MaterialTheme 内容判定为变化而重组。
        val colorScheme = remember(dark, themeColor) {
            if (dark) darkColorScheme(primary = themeColor.darkPrimary)
            else lightColorScheme(primary = themeColor.lightPrimary)
        }

        MaterialTheme(colorScheme = colorScheme) {
            Box(modifier = Modifier.fillMaxSize()) {
                content()
                if (eyeShieldEnabled) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(eyeShieldTint.copy(alpha = eyeShieldAlpha))
                    )
                }
            }
        }
    }
}
