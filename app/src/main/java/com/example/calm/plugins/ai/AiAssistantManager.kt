package com.example.calm.plugins.ai

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.calm.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** AI 服务商预设（地址/默认模型会自动填入，仍可手动修改；CUSTOM 不覆盖已有内容） */
enum class AiProvider(
    val id: String,
    val label: String,
    val baseUrl: String,
    val defaultModel: String,
    val hint: String
) {
    OPENAI(
        "openai", "OpenAI",
        "https://api.openai.com/v1", "gpt-4o-mini",
        "官方接口，Key 在 platform.openai.com 获取"
    ),
    DEEPSEEK(
        "deepseek", "DeepSeek",
        "https://api.deepseek.com/v1", "deepseek-chat",
        "官方接口，Key 在 platform.deepseek.com 获取"
    ),
    OLLAMA(
        "ollama", "Ollama",
        "http://10.0.2.2:11434/v1", "qwen3-coder:30b",
        "本地服务：MuMu/模拟器用 10.0.2.2，真机填电脑局域网 IP（如 http://192.168.1.10:11434/v1）"
    ),
    CUSTOM(
        "custom", "自定义",
        "", "",
        "任意 OpenAI 兼容接口（LM Studio / vLLM / 中转站等），地址和模型请手动填写"
    );

    /** 应用预设：覆盖地址与默认模型；自定义仅记录选择，保留用户已填内容 */
    fun applyTo(config: AiConfig): AiConfig =
        if (this == CUSTOM) config.copy(provider = id)
        else config.copy(provider = id, baseUrl = baseUrl, model = defaultModel)

    companion object {
        fun fromId(id: String?): AiProvider = entries.firstOrNull { it.id == id } ?: OPENAI
    }
}

/** AI 服务配置（OpenAI 兼容接口，用户自填） */
data class AiConfig(
    val provider: String = AiProvider.OPENAI.id,
    val baseUrl: String = AiProvider.OPENAI.baseUrl,
    val apiKey: String = "",
    val model: String = AiProvider.OPENAI.defaultModel,
    val systemPrompt: String = "你是简洁的中文助手。"
)

/**
 * AI 助手基础设施（OpenAI 兼容 /chat/completions）
 * - 配置 DataStore 持久化（baseURL / apiKey / model / systemPrompt）
 * - chatStream：SSE 流式对话，增量回调 onDelta，返回完整文本
 * - 走 NetworkClient.okHttpClient（长超时抗弱网）
 */
object AiAssistantManager {

    private val Context.aiStore by preferencesDataStore(name = "calm_ai")
    private val KEY_CONFIG = stringPreferencesKey("config_json")

    fun configFlow(context: Context): Flow<AiConfig> =
        context.applicationContext.aiStore.data.map { prefs -> decode(prefs[KEY_CONFIG]) }

    suspend fun loadConfig(context: Context): AiConfig = configFlow(context).first()

    suspend fun saveConfig(context: Context, config: AiConfig) {
        context.applicationContext.aiStore.edit { prefs -> prefs[KEY_CONFIG] = encode(config) }
    }

    fun isConfigured(config: AiConfig): Boolean =
        config.baseUrl.isNotBlank()   // 本地 Ollama 无 apiKey，只要地址即可


    /**
     * 拉取 OpenAI 兼容 /models 模型列表（含本地 Ollama）。
     * @return 模型 id 列表；失败抛 IOException（带服务端错误摘要）
     */
    suspend fun listModels(config: AiConfig): List<String> = withContext(Dispatchers.IO) {
        if (config.baseUrl.isBlank()) throw IOException("请先填写 API 地址")
        val url = config.baseUrl.trimEnd('/') + "/models"
        val request = Request.Builder()
            .url(url)
            .apply { if (config.apiKey.isNotBlank()) header("Authorization", "Bearer ${config.apiKey}") }
            .get()
            .build()
        NetworkClient.okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                val err = runCatching { resp.body?.string()?.take(200) }.getOrNull()
                throw IOException("HTTP ${resp.code}：${err ?: "请求失败"}")
            }
            val body = resp.body?.string() ?: throw IOException("空响应体")
            val arr = JSONObject(body).optJSONArray("data")
                ?: throw IOException("响应不含模型列表（data 字段缺失）")
            val ids = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optString("id").orEmpty()
                if (id.isNotBlank()) ids.add(id)
            }
            ids.sorted()
        }
    }

    /**
     * 流式对话
     * @param messages role/content 对列表（system/user/assistant）
     * @param onDelta 增量文本回调
     * @return 完整回复文本；失败抛 IOException
     */
    suspend fun chatStream(
        config: AiConfig,
        messages: List<Pair<String, String>>,
        onDelta: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        if (!isConfigured(config)) throw IOException("AI 未配置，请先在设置中填写 API 地址与密钥")
        val url = config.baseUrl.trimEnd('/') + "/chat/completions"
        val body = JSONObject().apply {
            put("model", config.model)
            put("stream", true)
            put("messages", JSONArray().apply {
                messages.forEach { (role, content) ->
                    put(JSONObject().put("role", role).put("content", content))
                }
            })
        }
        val request = Request.Builder()
            .url(url)
            .apply { if (config.apiKey.isNotBlank()) header("Authorization", "Bearer ${config.apiKey}") }
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        NetworkClient.okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                val err = runCatching { resp.body?.string()?.take(300) }.getOrNull()
                throw IOException("HTTP ${resp.code}：${err ?: "请求失败"}")
            }
            val source = resp.body?.source() ?: throw IOException("空响应体")
            val full = StringBuilder()
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val obj = runCatching { JSONObject(data) }.getOrNull() ?: continue
                if (obj.has("error")) {
                    val msg = obj.optJSONObject("error")?.optString("message") ?: "未知错误"
                    throw IOException("服务端错误：$msg")
                }
                val delta = obj.optJSONArray("choices")?.optJSONObject(0)
                    ?.optJSONObject("delta")?.optString("content").orEmpty()
                if (delta.isNotEmpty()) {
                    full.append(delta)
                    onDelta(delta)
                }
            }
            full.toString().ifBlank { throw IOException("AI 未返回内容") }
        }
    }

    private fun encode(config: AiConfig): String = JSONObject()
        .put("provider", config.provider)
        .put("baseUrl", config.baseUrl)
        .put("apiKey", config.apiKey)
        .put("model", config.model)
        .put("systemPrompt", config.systemPrompt)
        .toString()

    private fun decode(json: String?): AiConfig = runCatching {
        val o = JSONObject(json ?: "")
        val baseUrl = o.optString("baseUrl", AiConfig().baseUrl)
        AiConfig(
            // 旧配置没有 provider 字段：按地址推断，避免把自定义中转站显示成 OpenAI
            provider = o.optString("provider").ifBlank { inferProviderId(baseUrl) },
            baseUrl = baseUrl,
            apiKey = o.optString("apiKey"),
            model = o.optString("model", AiConfig().model),
            systemPrompt = o.optString("systemPrompt", AiConfig().systemPrompt)
        )
    }.getOrDefault(AiConfig())

    /** 旧配置迁移：根据已落盘的地址推断服务商 */
    private fun inferProviderId(baseUrl: String): String = when {
        baseUrl.contains("api.openai.com", ignoreCase = true) -> AiProvider.OPENAI.id
        baseUrl.contains("api.deepseek.com", ignoreCase = true) -> AiProvider.DEEPSEEK.id
        baseUrl.contains("11434", ignoreCase = true) ||
            baseUrl.contains("ollama", ignoreCase = true) -> AiProvider.OLLAMA.id
        else -> AiProvider.CUSTOM.id
    }
}
