package com.example.calm.reader.tts

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.calm.NetworkClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.util.Locale

/** TTS 朗读源 */
sealed class TtsSource {

    /** 系统 TTS：enginePackage 为 null 时用系统默认；指定包名则用本机第三方引擎（MultiTTS/讯飞等） */
    data class System(
        val enginePackage: String? = null,
        val rate: Float = 1.0f          // 语速 0.5~3.0，1.0 正常
    ) : TtsSource()

    /**
     * 自定义网络 TTS API
     * - urlTemplate / bodyTemplate 支持 {{text}} 与 {{rate}} 占位符（{{rate}} 替换为 rate 字符串）
     * - GET：{{text}} 建议放在 urlTemplate 并自行 urlencode（替换时已自动 URL 编码）
     * - POST：bodyTemplate 为请求体模板
     */
    data class Network(
        val method: String = "GET",     // GET / POST
        val urlTemplate: String,
        val headers: Map<String, String> = emptyMap(),
        val bodyTemplate: String = "",
        val rate: Float = 1.0f
    ) : TtsSource()
}

/**
 * 全能三源 TTS 听书引擎（单例）
 * - 系统默认 TTS / 本机第三方引擎（指定包名）/ 自定义网络 TTS API 无缝切换
 * - 网络源经 NetworkClient.okHttpClient 拉取音频流，Media3 ExoPlayer 播放，预加载下一句消除停顿
 * - 朗读进度以段落为单位回调（currentParagraph），UI 据此高亮当前段并自动滚动
 * - 定时关闭（分钟数，0 取消），到点自动停止朗读
 */
class CalmTtsManager private constructor(private val appContext: Context) {

    companion object {
        @Volatile
        private var instance: CalmTtsManager? = null

        fun getInstance(context: Context): CalmTtsManager =
            instance ?: synchronized(this) {
                instance ?: CalmTtsManager(context.applicationContext).also { instance = it }
            }
    }

    // ================= 可观察状态 =================
    var source: TtsSource by mutableStateOf(loadPersistedSource())
        private set
    var isPlaying by mutableStateOf(false)      // 正在朗读
        private set
    var isPaused by mutableStateOf(false)       // 已暂停（可续播）
        private set
    var hasTask by mutableStateOf(false)        // 是否装载了听书任务
        private set
    var currentParagraph by mutableIntStateOf(-1) // 当前朗读段落（UI 高亮/滚动依据）
        private set
    var sleepUntil by mutableStateOf<Long?>(null) // 定时关闭截止时间戳（UI 倒计时）
        private set

    // ================= 任务与队列 =================
    private data class Sentence(val text: String, val paragraph: Int)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var sentences: List<Sentence> = emptyList()
    private var sentenceIndex = 0
    private var sleepJob: Job? = null

    // 系统 / 第三方引擎 TTS
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsEnginePackage: String? = null

    // 网络 TTS（ExoPlayer 播放音频缓存文件）
    private var player: ExoPlayer? = null
    private val audioCache = File(appContext.cacheDir, "tts_audio")

    private fun post(block: () -> Unit) = scope.launch { block() }

    // ================= 公共控制接口 =================

    /** 装载听书任务并从指定段落开始朗读 */
    fun speak(paragraphs: List<String>, startParagraph: Int = 0) {
        stopSpeakingOnly()
        sentences = paragraphs.flatMapIndexed { p, text ->
            splitSentences(text).map { Sentence(it, p) }
        }
        hasTask = sentences.isNotEmpty()
        sentenceIndex = sentences.indexOfFirst { it.paragraph >= startParagraph }
        if (sentenceIndex < 0) sentenceIndex = 0
        // 清理网络 TTS 句子缓存（文本可能已变化）
        runCatching { audioCache.deleteRecursively() }
        audioCache.mkdirs()
        if (hasTask) startCurrent()
    }

    /** 从指定段落重新开始 */
    fun seekToParagraph(paragraph: Int) {
        if (!hasTask) return
        stopSpeakingOnly()
        val idx = sentences.indexOfFirst { it.paragraph >= paragraph }
        if (idx >= 0) {
            sentenceIndex = idx
            startCurrent()
        }
    }

    /** 暂停（系统源：停止当前句记住进度；网络源：ExoPlayer 暂停） */
    fun pause() {
        if (!isPlaying) return
        when (source) {
            is TtsSource.System -> {
                tts?.stop()
                isPlaying = false
                isPaused = true
            }
            is TtsSource.Network -> {
                player?.pause()
                isPlaying = false
                isPaused = true
            }
        }
    }

    /** 继续（系统源：重读当前句；网络源：恢复播放） */
    fun resume() {
        if (!isPaused || !hasTask) return
        when (source) {
            is TtsSource.System -> {
                isPaused = false
                speakSystemCurrent()
            }
            is TtsSource.Network -> {
                player?.play()
                isPlaying = true
                isPaused = false
            }
        }
    }

    /** 完全停止并清空任务 */
    fun stop() {
        stopSpeakingOnly()
        sentences = emptyList()
        hasTask = false
        sentenceIndex = 0
        currentParagraph = -1
    }

    /** 无缝切换朗读源（切换后自动从当前句继续），并持久化设置 */
    fun applySource(next: TtsSource) {
        if (next == source) return
        val hasProgress = hasTask && sentenceIndex < sentences.size
        stopSpeakingOnly()
        source = next
        persistSource(next)
        if (next is TtsSource.Network) destroyTts() else destroyPlayer()
        if (hasProgress) startCurrent()
    }

    // ================= 朗读源设置持久化 =================

    private val settingsPrefs by lazy {
        appContext.getSharedPreferences("calm_tts_settings", Context.MODE_PRIVATE)
    }

    private fun persistSource(src: TtsSource) {
        runCatching {
            val o = JSONObject()
            when (src) {
                is TtsSource.System -> {
                    o.put("type", "system")
                    o.put("engine", src.enginePackage ?: "")
                    o.put("rate", src.rate.toDouble())
                }
                is TtsSource.Network -> {
                    o.put("type", "network")
                    o.put("method", src.method)
                    o.put("url", src.urlTemplate)
                    o.put("body", src.bodyTemplate)
                    o.put("rate", src.rate.toDouble())
                    o.put("headers", JSONObject(src.headers))
                }
            }
            settingsPrefs.edit().putString("source", o.toString()).apply()
        }
    }

    private fun loadPersistedSource(): TtsSource = runCatching {
        val appContext = this.appContext
        val prefs = appContext.getSharedPreferences("calm_tts_settings", Context.MODE_PRIVATE)
        val o = JSONObject(prefs.getString("source", "") ?: return TtsSource.System())
        val rate = o.optDouble("rate", 1.0).toFloat()
        when (o.optString("type")) {
            "network" -> TtsSource.Network(
                method = o.optString("method", "GET"),
                urlTemplate = o.optString("url"),
                headers = runCatching {
                    val h = o.optJSONObject("headers") ?: JSONObject()
                    val map = mutableMapOf<String, String>()
                    h.keys().forEach { k -> map[k] = h.optString(k) }
                    map
                }.getOrDefault(emptyMap()),
                bodyTemplate = o.optString("body"),
                rate = rate
            )
            else -> TtsSource.System(
                enginePackage = o.optString("engine").takeIf { it.isNotBlank() },
                rate = rate
            )
        }
    }.getOrDefault(TtsSource.System())

    /** 定时关闭：minutes<=0 取消；到点自动停止朗读 */
    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        sleepJob = null
        if (minutes <= 0) {
            sleepUntil = null
            return
        }
        sleepUntil = System.currentTimeMillis() + minutes * 60_000L
        sleepJob = scope.launch {
            delay(minutes * 60_000L)
            stop()
            sleepUntil = null
        }
    }

    /** 枚举本机可用的 TTS 引擎（含系统与第三方：MultiTTS、讯飞等） */
    fun availableEngines(context: Context): List<TextToSpeech.EngineInfo> = runCatching {
        val temp = TextToSpeech(context, null)
        val engines = temp.engines ?: emptyList()
        temp.shutdown()
        engines
    }.getOrDefault(emptyList())

    // ================= 内部：队列推进 =================

    private fun startCurrent() {
        if (sentenceIndex >= sentences.size) {
            stop()
            return
        }
        currentParagraph = sentences[sentenceIndex].paragraph
        when (val src = source) {
            is TtsSource.System -> ensureTts(src) { speakSystemCurrent() }
            is TtsSource.Network -> scope.launch { playNetworkCurrent(src) }
        }
    }

    private fun onSentenceDone() {
        if (!isPlaying) return // stop/pause 触发的中断回调不推进进度
        sentenceIndex++
        startCurrent()
    }

    /** 段落 → 句子切分（按中英标点），无标点整段为一句 */
    private fun splitSentences(text: String): List<String> =
        text.split(Regex("(?<=[。！？!?；;\n])"))
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .ifEmpty { listOf(text.trim()) }

    // ================= 内部：系统 / 第三方引擎 TTS =================

    private fun ensureTts(src: TtsSource.System, onReady: () -> Unit) {
        if (ttsReady && tts != null && ttsEnginePackage == src.enginePackage) {
            onReady()
            return
        }
        destroyTts()
        val initListener = TextToSpeech.OnInitListener { status ->
            post {
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.SIMPLIFIED_CHINESE
                    tts?.setSpeechRate(src.rate.coerceIn(0.5f, 3.0f))
                    tts?.setOnUtteranceProgressListener(progressListener)
                    ttsEnginePackage = src.enginePackage
                    ttsReady = true
                    onReady()
                } else {
                    // 引擎初始化失败：跳过当前句防卡死
                    sentenceIndex++
                    startCurrent()
                }
            }
        }
        tts = if (src.enginePackage != null) {
            TextToSpeech(appContext, initListener, src.enginePackage)
        } else {
            TextToSpeech(appContext, initListener)
        }
    }

    private fun speakSystemCurrent() {
        val sentence = sentences.getOrNull(sentenceIndex) ?: return
        val params = Bundle()
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        tts?.speak(sentence.text, TextToSpeech.QUEUE_FLUSH, params, "calm_utt_$sentenceIndex")
        isPlaying = true
        isPaused = false
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}
        override fun onDone(utteranceId: String?) {
            post { onSentenceDone() }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            post { onSentenceDone() }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            post { onSentenceDone() }
        }
    }

    private fun destroyTts() {
        ttsReady = false
        ttsEnginePackage = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
    }

    // ================= 内部：网络 TTS（OkHttp 拉流 + ExoPlayer） =================

    private suspend fun playNetworkCurrent(src: TtsSource.Network) {
        val sentence = sentences.getOrNull(sentenceIndex) ?: return
        isPlaying = true
        isPaused = false
        // 预加载下一句缓存，消除句间停顿
        prefetchNext(src, sentenceIndex + 1)
        val file = fetchSentenceAudio(src, sentence.text, sentenceIndex)
        if (file == null) {
            // 拉取失败跳过当前句，防卡死
            sentenceIndex++
            startCurrent()
            return
        }
        val p = ensurePlayer()
        if (!isPlaying) return // 中途被暂停/停止
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        p.prepare()
        p.play()
    }

    private fun ensurePlayer(): ExoPlayer {
        return player ?: ExoPlayer.Builder(appContext).build().apply {
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        post { onSentenceDone() }
                    }
                }
            })
            player = this
        }
    }

    private fun prefetchNext(src: TtsSource.Network, index: Int) {
        val next = sentences.getOrNull(index) ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { fetchSentenceAudio(src, next.text, index) }
        }
    }

    /** 下载句子音频到缓存文件（命中缓存直接返回），失败返回 null */
    private suspend fun fetchSentenceAudio(
        src: TtsSource.Network,
        text: String,
        index: Int
    ): File? = withContext(Dispatchers.IO) {
        runCatching {
            audioCache.mkdirs()
            val cached = File(audioCache, "utt_$index.audio")
            if (cached.exists() && cached.length() > 0) return@runCatching cached

            val encodedText = URLEncoder.encode(text, "UTF-8")
            val rateText = src.rate.toString()
            val url = src.urlTemplate
                .replace("{{text}}", encodedText)
                .replace("{{rate}}", rateText)
            if (!url.startsWith("http")) return@runCatching null

            val builder = Request.Builder().url(url)
            src.headers.forEach { (k, v) -> builder.header(k, v) }

            val request = (if (src.method.equals("POST", true)) {
                val body = src.bodyTemplate
                    .replace("{{text}}", encodedText)
                    .replace("{{rate}}", rateText)
                builder.post(body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            } else {
                builder.get()
            }).build()

            NetworkClient.okHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body ?: return@runCatching null
                body.byteStream().use { input ->
                    cached.outputStream().use { output -> input.copyTo(output) }
                }
                cached.takeIf { it.length() > 0 }
            }
        }.getOrNull()
    }

    private fun destroyPlayer() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
    }

    // ================= 停止辅助 =================

    private fun stopSpeakingOnly() {
        isPlaying = false
        isPaused = false
        runCatching { tts?.stop() }
        runCatching {
            player?.pause()
            player?.clearMediaItems()
        }
    }
}
