package com.example.calm.reader

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/** 阅读场景：同一引擎，各场景排版配置相互独立 */
enum class ReaderScene(val key: String, val label: String) {
    NOVEL("novel", "小说"),
    WEB("web", "网页阅读"),
    RSS("rss", "RSS")
}

/** 预设皮肤：背景色 + 正文字色 */
enum class ReaderSkin(val label: String, val background: Long, val textColor: Long) {
    PARCHMENT("羊皮纸", 0xFFF4E8CB, 0xFF4E3B2A),
    EYE_GREEN("护眼绿", 0xFFC7EDCC, 0xFF2B3D2E),
    NIGHT("纯黑夜间", 0xFF141414, 0xFFA6A6A6),
    PAPER_WHITE("纯白", 0xFFFAFAFA, 0xFF222222),
    SKY_BLUE("淡蓝", 0xFFD6E9F5, 0xFF24364A)
}

/** 排版样式（按场景独立持久化） */
data class ReaderStyle(
    val fontSize: Int = 18,            // sp
    val lineSpacing: Float = 1.6f,     // 行距倍数
    val paragraphSpacing: Int = 10,    // dp 段间距
    val horizontalPadding: Int = 20,   // dp 左右边距
    val skin: ReaderSkin = ReaderSkin.PARCHMENT,
    val customFontPath: String? = null, // 本地 .ttf/.otf 自定义字体路径
    val firstLineIndent: Boolean = false // 首行全角空格缩进（小说/阅读场景）
)

/** DataStore 单例（顶层扩展委托，全局唯一实例） */
private val Context.readerStore by preferencesDataStore(name = "calm_reader_settings")

/**
 * 阅读排版配置中心（DataStore 持久化，key 形如 "novel.fontSize"）
 * - styleFlow(context, scene)：某场景的实时配置流
 * - load / save：一次性读取与保存（场景间互不影响）
 */
object ReaderSettings {

    private fun k(scene: ReaderScene, field: String) = "${scene.key}.$field"

    /** 某场景的实时样式流 */
    fun styleFlow(context: Context, scene: ReaderScene): Flow<ReaderStyle> =
        context.applicationContext.readerStore.data
            .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
            .map { prefs ->
                ReaderStyle(
                    fontSize = prefs[intPreferencesKey(k(scene, "fontSize"))] ?: 18,
                    lineSpacing = prefs[floatPreferencesKey(k(scene, "lineSpacing"))] ?: 1.6f,
                    paragraphSpacing = prefs[intPreferencesKey(k(scene, "paraSpacing"))] ?: 10,
                    horizontalPadding = prefs[intPreferencesKey(k(scene, "hPadding"))] ?: 20,
                    skin = prefs[stringPreferencesKey(k(scene, "skin"))]
                        ?.let { name -> ReaderSkin.entries.firstOrNull { it.name == name } }
                        ?: ReaderSkin.PARCHMENT,
                    customFontPath = prefs[stringPreferencesKey(k(scene, "fontPath"))],
                    firstLineIndent = prefs[booleanPreferencesKey(k(scene, "firstIndent"))] ?: false
                )
            }

    /** 读取当前样式（一次性） */
    suspend fun load(context: Context, scene: ReaderScene): ReaderStyle =
        styleFlow(context, scene).first()

    /** 保存某场景样式 */
    suspend fun save(context: Context, scene: ReaderScene, style: ReaderStyle) {
        context.applicationContext.readerStore.edit { prefs ->
            prefs[intPreferencesKey(k(scene, "fontSize"))] = style.fontSize
            prefs[floatPreferencesKey(k(scene, "lineSpacing"))] = style.lineSpacing
            prefs[intPreferencesKey(k(scene, "paraSpacing"))] = style.paragraphSpacing
            prefs[intPreferencesKey(k(scene, "hPadding"))] = style.horizontalPadding
            prefs[stringPreferencesKey(k(scene, "skin"))] = style.skin.name
            val fontKey = stringPreferencesKey(k(scene, "fontPath"))
            style.customFontPath?.let { prefs[fontKey] = it } ?: prefs.remove(fontKey)
            prefs[booleanPreferencesKey(k(scene, "firstIndent"))] = style.firstLineIndent
        }
    }
}
