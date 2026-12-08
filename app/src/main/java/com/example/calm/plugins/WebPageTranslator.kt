package com.example.calm.plugins

import com.example.calm.ui.icons.CalmIcons

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons


import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.calm.browser.BrowserTabManager
import com.example.calm.core.Assets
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

/**
 * 批量翻译的合并/拆分（定版 #11 · P1/P3 核心，纯函数可单测）。
 *
 * ML Kit 离线翻译没有「批量」API，每次 translate 只收一段。为消除 P1「逐条无上下文」，
 * 用罕见分隔符 [SEP] 把相邻多段拼成一批，一次 translate，再按分隔符拆回——这样前后段落
 * 在模型请求里互为上下文（沉浸式翻译同款思路）。分隔符用 `\n%%\n` 减少与正文撞车的概率。
 */
internal object BatchText {

    /** 罕见分隔符：整批 translate 时段与段的边界。 */
    const val SEP = "\n%%\n"

    /** 一批：拼好的待翻字符串 + 这批对应的原文段落（拆回时对齐用）。 */
    data class Batch(val text: String, val sources: List<String>)

    /**
     * 把超长的段落列表切分成若干批，每批拼成一个字符串（段落间用 [SEP] 分隔），
     * 同时记录每批的原文段落。跳过空段。
     * @param maxChars 单批合并后的最大字符数（ML Kit 对超长输入不稳，控制上限）
     */
    fun batch(texts: List<String>, maxChars: Int = 4000): List<Batch> {
        val batches = mutableListOf<Batch>()
        val cur = StringBuilder()
        val curSrc = mutableListOf<String>()
        for (t in texts) {
            val chunk = t.trim()
            if (chunk.isEmpty()) continue
            if (cur.isNotEmpty() && cur.length + SEP.length + chunk.length > maxChars) {
                batches.add(Batch(cur.toString(), curSrc.toList()))
                cur.setLength(0)
                curSrc.clear()
            }
            if (cur.isNotEmpty()) cur.append(SEP)
            cur.append(chunk)
            curSrc.add(chunk)
        }
        if (cur.isNotEmpty()) batches.add(Batch(cur.toString(), curSrc.toList()))
        return batches
    }

    /**
     * 拆分用的分隔符识别：比 [SEP] 宽松——离线模型可能把换行吃掉、把半角 `%` 写成全角、
     * 或多吐一个 `%`，只认 `\n%%\n` 字面量的话一批都拆不回来。
     */
    private val SEP_RE = Regex("""\s*[％%]{2,}\s*""")

    private fun parts(batchResult: String): List<String> = batchResult.split(SEP_RE).map { it.trim() }

    /** 一批结果里识别出的段数（供诊断）。 */
    fun partCount(batchResult: String): Int = parts(batchResult).count { it.isNotEmpty() }

    /** 把一批翻译结果按分隔符拆回段落列表；数量不足时用原文兜底补足（失败可见的降级）。 */
    fun split(batchResult: String, original: List<String>): List<String> {
        val parts = parts(batchResult)
        return original.mapIndexed { i, orig ->
            parts.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: orig
        }
    }

    /**
     * 模型返回的段数是否与原文一致。
     * 不一致时 [split] 按下标对位就是整批错位——调用方应先用它判断，
     * 不一致则不要用这批结果（逐段兜底或保留原文）。
     */
    fun aligned(batchResult: String, original: List<String>): Boolean = partCount(batchResult) == original.size
}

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

/**
 * 双语对照注入：译文插到原文段落旁边。
 *
 * 按 translate_collect.js 打的 `data-calm-tid` 标记找节点，**不按选择器顺序数下标**。
 * 2026-12-08 回归：这里原先用 `p,h1-6,li,span` +「无子元素的叶子节点」另数一套下标，
 * 与采集端（块级段落、含内联链接）根本不是同一批节点，译文整体错位到页面工具栏上。
 * 现在节点在采集时就定死：标记在、序号对得上才插入；页面在翻译期间被改写导致标记丢失的段落直接跳过。
 *
 * - p / h1-6 / blockquote：译文作为独立块插在原文后面
 * - td / th / li / dd / dt / figcaption：译文追加到该元素内部（在表格单元格后面插兄弟节点会被浏览器挪到表格外）
 * - 译文与原文相同（该批翻译失败、回落了原文）则不插，避免出现一行重复的原文
 */
internal fun buildInjectJs(translations: List<String>): String {
    val arr = JSONArray()
    translations.forEach { arr.put(it) }
    // java.util.Base64 (API 26+, minSdk 26): android.util.Base64 is not stubbed in JVM unit tests
    val encoded = java.util.Base64.getEncoder().encodeToString(arr.toString().toByteArray(Charsets.UTF_8))
    return "javascript:(function(){" +
        "var texts=JSON.parse(decodeURIComponent(escape(atob('$encoded'))));" +
        "var INSIDE=/^(TD|TH|LI|DD|DT|FIGCAPTION)$/;" +
        "var norm=function(s){return (s||'').replace(/\\s+/g,' ').trim();};" +
        "document.querySelectorAll('[data-calm-tid]').forEach(function(el){" +
        "if(el.closest('.calm-trans'))return;" +
        "var i=parseInt(el.getAttribute('data-calm-tid'),10);" +
        "if(!(i>=0&&i<texts.length))return;" +
        "var t=norm(texts[i]);if(!t||t===norm(el.innerText||el.textContent||''))return;" +
        "var d=document.createElement('div');" +
        "d.className='calm-trans';" +
        "d.setAttribute('data-calm-for',String(i));" +
        "d.style.color='#7aa7c7';" +
        "d.style.fontSize='0.9em';" +
        "d.style.margin='2px 0';" +
        "d.textContent=t;" +
        "if(INSIDE.test(el.tagName))el.appendChild(d);" +
        "else el.insertAdjacentElement('afterend',d);" +
        "});})();"
}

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

    var selectedSource by remember { mutableStateOf("auto") } // auto 或语言码，默认自动检测
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // 已翻译的标签页记在面板之外：翻译成功后面板会关闭，若用面板内 remember，
    // 重开时恒为 false，「恢复原文」按钮永远是禁用的（2026-12-08 回归发现）
    val translated = tab != null && tab.id in translatedTabs

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    fun translate() {
        val webView = tab?.webView
        if (webView == null) {
            toast("请先打开网页")
            return
        }
        busy = true
        status = "正在提取页面文本…"
        webView.evaluateJavascript(Assets.loadJsCached(context, "translate_collect.js")) { json ->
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
                val failedParagraphs = withContextWrapper {
                    runTranslate(tab.webView!!, texts, selectedSource) { s -> status = s }
                }
                busy = false
                if (failedParagraphs < 0) {
                    toast("翻译失败：请检查网络后重试")
                } else {
                    tab?.let { if (it.id !in translatedTabs) translatedTabs.add(it.id) }
                    // 面板随即关闭，段落失败只能靠 Toast 让用户看见（原先只写进面板状态，没人看得到）
                    toast(
                        if (failedParagraphs > 0) "翻译完成，$failedParagraphs 段失败已保留原文（共 ${texts.size} 段）"
                        else "翻译完成（${texts.size} 段）"
                    )
                    onDismiss()
                }
            }
        }
    }

    fun restore() {
        tab?.webView?.let {
            it.evaluateJavascript(Assets.loadJsCached(it.context, "translate_restore.js"), null)
        }
        tab?.let { translatedTabs.remove(it.id) }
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
                        Icon(CalmIcons.Translate, contentDescription = null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (translated) "重新翻译" else "翻译本页")
                    }
                    OutlinedButton(
                        enabled = translated,
                        onClick = { restore() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(CalmIcons.Restore, contentDescription = null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("恢复原文")
                    }
                }
            }
        }
    }
}

/**
 * 执行翻译流程：模型下载 → 批量翻译 → 双语注入。
 * 返回翻译失败的批数（0 = 全部成功）；模型下载失败等整体失败返回 -1。
 */
private suspend fun runTranslate(
    webView: android.webkit.WebView,
    texts: List<String>,
    sourceCode: String,
    onStatus: (String) -> Unit
): Int = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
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
            return@withContext -1
        }

        // 4. 翻译：多段合并成批（%% 分隔）一次 translate，再拆回（段间互为上下文）。
        //    离线模型不保证原样保留分隔符——段数对得上才用整批结果；对不上就逐段兜底，
        //    宁可慢也绝不下标错位（2026-12-08 回归：此前硬按下标拆，译文整批串位）
        suspend fun translateOne(text: String): String? = suspendCancellableCoroutine { cont ->
            translator.translate(text)
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resume(null) }
        }
        val batches = BatchText.batch(texts)
        val results = mutableListOf<String>()
        var failedParagraphs = 0
        var alignedBatches = 0
        batches.forEach { batch ->
            onStatus("翻译中 ${results.size + 1}/${texts.size}")
            val translated = translateOne(batch.text)
            if (translated != null && BatchText.aligned(translated, batch.sources)) {
                alignedBatches++
                results.addAll(BatchText.split(translated, batch.sources))
            } else {
                android.util.Log.d("CalmTranslate", "batch not aligned: src=${batch.sources.size} parts=${translated?.let { BatchText.partCount(it) }} -> per-paragraph fallback")
                batch.sources.forEach { src ->
                    onStatus("翻译中 ${results.size + 1}/${texts.size}")
                    val one = translateOne(src)?.takeIf { it.isNotBlank() }
                    if (one == null) failedParagraphs++
                    results.add(one ?: src)   // 失败段落保留原文
                }
            }
        }
        translator.close()
        android.util.Log.d("CalmTranslate", "done: batches=${batches.size} aligned=$alignedBatches failedParagraphs=$failedParagraphs paragraphs=${texts.size}")

        // 5. 注入双语对照
        onStatus("正在注入译文…")
        webView.evaluateJavascript(buildInjectJs(results), null)
        failedParagraphs
    }.getOrDefault(-1)
}

/** 已注入译文的标签页 id（跨面板开关保留，「恢复原文」据此启用） */
private val translatedTabs = androidx.compose.runtime.mutableStateListOf<Long>()

private suspend fun <T> withContextWrapper(block: suspend () -> T): T =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { block() }
