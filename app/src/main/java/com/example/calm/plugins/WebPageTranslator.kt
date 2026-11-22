package com.example.calm.plugins

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.calm.browser.BrowserTabManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONTokener
import kotlin.coroutines.resume

/** 可选源语言（目标语言固定简体中文） */
private val sourceLanguages = linkedMapOf(
    "auto" to "自动检测",
    "en" to "英语", "ja" to "日语", "ko" to "韩语", "fr" to "法语",
    "de" to "德语", "es" to "西班牙语", "ru" to "俄语", "vi" to "越南语",
    "th" to "泰语", "pt" to "葡萄牙语", "ar" to "阿拉伯语", "it" to "意大利语"
)

private fun langCodeToOption(code: String): String? = when (code) {
    "en" -> TranslateLanguage.ENGLISH
    "ja" -> TranslateLanguage.JAPANESE
    "ko" -> TranslateLanguage.KOREAN
    "fr" -> TranslateLanguage.FRENCH
    "de" -> TranslateLanguage.GERMAN
    "es" -> TranslateLanguage.SPANISH
    "ru" -> TranslateLanguage.RUSSIAN
    "vi" -> TranslateLanguage.VIETNAMESE
    "th" -> TranslateLanguage.THAI
    "pt" -> TranslateLanguage.PORTUGUESE
    "ar" -> TranslateLanguage.ARABIC
    "it" -> TranslateLanguage.ITALIAN
    else -> TranslateLanguage.ENGLISH
}

/** 划词单文本翻译（自动检测源语言 → 简体中文，首次自动下载语言包），失败返回 null */
suspend fun translateTextToChinese(text: String): String? = kotlinx.coroutines.withContext(
    kotlinx.coroutines.Dispatchers.Main
) {
    kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        val identifier = com.google.mlkit.nl.languageid.LanguageIdentification.getClient()
        identifier.identifyLanguage(text)
            .addOnSuccessListener { code ->
                val source = langCodeToOption(code) ?: TranslateLanguage.ENGLISH
                val options = TranslatorOptions.Builder()
                    .setSourceLanguage(source)
                    .setTargetLanguage(TranslateLanguage.CHINESE)
                    .build()
                val translator = Translation.getClient(options)
                translator.downloadModelIfNeeded()
                    .addOnSuccessListener {
                        translator.translate(text)
                            .addOnSuccessListener { result ->
                                translator.close()
                                cont.resume(result)
                            }
                            .addOnFailureListener {
                                translator.close()
                                cont.resume(null)
                            }
                    }
                    .addOnFailureListener {
                        translator.close()
                        cont.resume(null)
                    }
            }
            .addOnFailureListener { cont.resume(null) }
    }
}

/** 抓取叶子文本节点（与注入脚本 selector 完全一致，保证索引对齐） */
private const val TRANSLATE_COLLECT_JS =
    "javascript:(function(){" +
        "var nodes=[];" +
        "document.querySelectorAll('p,h1,h2,h3,h4,h5,h6,li,span').forEach(function(el){" +
        "if(el.closest('.calm-trans'))return;" +
        "var t=(el.childElementCount===0?el.textContent:'').trim();" +
        "if(t&&t.length>0&&t.length<500)nodes.push(t);" +
        "});" +
        "return JSON.stringify(nodes.slice(0,150));" +
        "})();"

/** 双语对照注入：原文节点下方插入淡色译文（按索引对齐） */
private fun buildInjectJs(translations: List<String>): String {
    val arr = JSONArray()
    translations.forEach { arr.put(it) }
    val encoded = android.util.Base64.encodeToString(
        arr.toString().toByteArray(Charsets.UTF_8),
        android.util.Base64.NO_WRAP
    )
    return "javascript:(function(){" +
        "var texts=JSON.parse(decodeURIComponent(escape(atob('$encoded'))));" +
        "var idx=0;" +
        "document.querySelectorAll('p,h1,h2,h3,h4,h5,h6,li,span').forEach(function(el){" +
        "if(el.closest('.calm-trans'))return;" +
        "var t=(el.childElementCount===0?el.textContent:'').trim();" +
        "if(t&&t.length>0&&t.length<500){" +
        "var i=idx++;" +
        "if(i<texts.length&&texts[i]&&texts[i]!==t){" +
        "var d=document.createElement('div');" +
        "d.className='calm-trans';" +
        "d.style.color='#7aa7c7';" +
        "d.style.fontSize='0.9em';" +
        "d.style.margin='2px 0';" +
        "d.textContent=texts[i];" +
        "el.insertAdjacentElement('afterend',d);" +
        "}}});})();"
}

/** 恢复原文脚本：移除全部译文节点 */
private const val TRANSLATE_RESTORE_JS =
    "javascript:(function(){document.querySelectorAll('.calm-trans').forEach(function(d){d.remove();});})();"

/**
 * ML Kit 离线双语网页翻译
 * - 自动检测或指定源语言 → 简体中文（首次自动下载离线语言包）
 * - 可见文本段落逐条离线翻译，原文下方插入淡色双语对照
 * - 一键恢复原文
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun WebTranslateSheet(manager: BrowserTabManager, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tab = manager.currentTab()

    var selectedSource by remember { mutableStateOf("en") } // auto 或语言码
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var translated by remember { mutableStateOf(false) }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    fun translate() {
        val webView = tab?.webView
        if (webView == null) {
            toast("请先打开网页")
            return
        }
        busy = true
        status = "正在提取页面文本…"
        webView.evaluateJavascript(TRANSLATE_COLLECT_JS) { json ->
            val texts = runCatching {
                val raw = JSONTokener(json ?: "null").nextValue().toString()
                val arr = JSONArray(raw)
                (0 until arr.length()).map { arr.optString(it) }
            }.getOrDefault(emptyList())
            if (texts.isEmpty()) {
                busy = false
                toast("未提取到可翻译文本")
                return@evaluateJavascript
            }
            scope.launch {
                status = if (selectedSource == "auto") "正在检测语言…" else "正在下载离线语言包…"
                val ok = withContextWrapper {
                    runTranslate(tab.webView!!, texts, selectedSource) { s -> status = s }
                }
                busy = false
                if (ok) {
                    translated = true
                    toast("翻译完成（${texts.size} 段）")
                    onDismiss()
                } else {
                    toast("翻译失败：请检查网络后重试")
                }
            }
        }
    }

    fun restore() {
        tab?.webView?.evaluateJavascript(TRANSLATE_RESTORE_JS, null)
        translated = false
        toast("已恢复原文")
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Text("双语离线翻译", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                text = "ML Kit 离线引擎：目标语言 简体中文，首次使用自动下载语言包",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(vertical = 4.dp)
            )

            // 源语言选择
            Text("源语言", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(4.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(sourceLanguages.size) { index ->
                    val (code, label) = sourceLanguages.entries.toList()[index]
                    FilterChip(
                        selected = selectedSource == code,
                        onClick = { selectedSource = code },
                        label = { Text(label, fontSize = 12.sp) }
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(status, fontSize = 12.sp)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { translate() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Translate, contentDescription = null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (translated) "重新翻译" else "翻译本页")
                    }
                    OutlinedButton(
                        enabled = translated,
                        onClick = { restore() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Restore, contentDescription = null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("恢复原文")
                    }
                }
            }
        }
    }
}

/** 执行翻译流程：模型下载 → 批量翻译 → 双语注入 */
private suspend fun runTranslate(
    webView: android.webkit.WebView,
    texts: List<String>,
    sourceCode: String,
    onStatus: (String) -> Unit
): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
    runCatching {
        // 1. 确定源语言
        val sourceLang = if (sourceCode == "auto") {
            onStatus("正在检测语言…")
            val detected = suspendCancellableCoroutine { cont ->
                LanguageIdentification.getClient()
                    .identifyLanguage(texts.firstOrNull() ?: "hello")
                    .addOnSuccessListener { code ->
                        cont.resume(if (code == "und") "en" else code)
                    }
                    .addOnFailureListener { cont.resume("en") }
            }
            langCodeToOption(detected) ?: TranslateLanguage.ENGLISH
        } else {
            langCodeToOption(sourceCode) ?: TranslateLanguage.ENGLISH
        }

        // 2. 构建翻译器（目标：简体中文）
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceLang)
            .setTargetLanguage(TranslateLanguage.CHINESE)
            .build()
        val translator = Translation.getClient(options)

        // 3. 下载离线语言模型（首次需要联网下载，之后完全离线）
        onStatus("正在下载离线语言包…")
        val modelReady = suspendCancellableCoroutine { cont ->
            translator.downloadModelIfNeeded()
                .addOnSuccessListener { cont.resume(true) }
                .addOnFailureListener { cont.resume(false) }
        }
        if (!modelReady) {
            translator.close()
            return@withContext false
        }

        // 4. 批量逐条翻译
        val results = mutableListOf<String>()
        texts.forEachIndexed { index, text ->
            onStatus("翻译中 ${index + 1}/${texts.size}")
            val translatedText = suspendCancellableCoroutine { cont ->
                translator.translate(text)
                    .addOnSuccessListener { cont.resume(it) }
                    .addOnFailureListener { cont.resume(text) }
            }
            results.add(translatedText)
        }
        translator.close()

        // 5. 注入双语对照
        onStatus("正在注入译文…")
        webView.evaluateJavascript(buildInjectJs(results), null)
        true
    }.getOrDefault(false)
}

private suspend fun <T> withContextWrapper(block: suspend () -> T): T =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { block() }
