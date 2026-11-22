package com.example.calm.browser

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 网页视频播放策略：强制拦截网页内视频点击 → Calm 内置播放器小窗（设置页可关） */
object VideoPlayPolicy {

    private const val SP = "calm_settings_prefs"
    private var prefs: android.content.SharedPreferences? = null

    var forceInternalPlayer by mutableStateOf(true)
        private set

    /** 在 Application/Activity 创建期调用（幂等） */
    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.getSharedPreferences(SP, Context.MODE_PRIVATE)
        forceInternalPlayer = prefs!!.getBoolean("forceInternalPlayer", true)
    }

    fun applyForceInternalPlayer(enabled: Boolean) {
        forceInternalPlayer = enabled
        prefs?.edit()?.putBoolean("forceInternalPlayer", enabled)?.apply()
    }
}
