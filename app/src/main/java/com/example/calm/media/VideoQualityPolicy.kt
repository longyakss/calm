package com.example.calm.media

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 视频清晰度优先策略（设置 → 播放 可选）。
 * 决定播放器在解析出多码率轨道后默认选哪一档；播放器内仍可临时手动切换「自动/具体档位」。
 */
object VideoQualityPolicy {

    enum class Mode(val key: String, val label: String, val desc: String) {
        AUTO("auto", "自动", "跟随网络自适应，不强制选轨"),
        QUALITY("quality", "清晰度优先", "优先最高分辨率"),
        SAVE_DATA("save_data", "省流优先", "优先最低码率，节省流量"),
        FLUENCY("fluency", "流畅度优先", "优先 720P 以内的稳定档，减少卡顿")
    }

    private const val SP = "calm_settings_prefs"
    private const val KEY = "videoQualityPolicy"
    private var prefs: android.content.SharedPreferences? = null

    var mode by mutableStateOf(Mode.AUTO)
        private set

    /** 在 Activity 创建期调用（幂等） */
    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.getSharedPreferences(SP, Context.MODE_PRIVATE)
        mode = modeOf(prefs!!.getString(KEY, Mode.AUTO.key))
    }

    fun apply(mode: Mode) {
        this.mode = mode
        prefs?.edit()?.putString(KEY, mode.key)?.apply()
    }

    fun modeOf(key: String?): Mode = Mode.values().firstOrNull { it.key == key } ?: Mode.AUTO
}
