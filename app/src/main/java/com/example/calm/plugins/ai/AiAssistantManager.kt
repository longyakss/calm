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

/** AI 服务配置（OpenAI 兼容接口，用户自填） */
data class AiConfig(
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "gpt-4o-mini",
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
        .put("baseUrl", config.baseUrl)
        .put("apiKey", config.apiKey)
        .put("model", config.model)
        .put("systemPrompt", config.systemPrompt)
        .toString()

    private fun decode(json: String?): AiConfig = runCatching {
        val o = JSONObject(json ?: "")
        AiConfig(
            baseUrl = o.optString("baseUrl", AiConfig().baseUrl),
            apiKey = o.optString("apiKey"),
            model = o.optString("model", AiConfig().model),
            systemPrompt = o.optString("systemPrompt", AiConfig().systemPrompt)
        )
    }.getOrDefault(AiConfig())
}
