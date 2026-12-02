package com.example.calm.plugins.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI 服务商预设回归测试（纯 JVM，不触碰 DataStore/网络） */
class AiProviderTest {

    @Test
    fun presets_haveExpectedEndpointsAndModels() {
        assertEquals("https://api.openai.com/v1", AiProvider.OPENAI.baseUrl)
        assertEquals("gpt-4o-mini", AiProvider.OPENAI.defaultModel)
        assertEquals("https://api.deepseek.com/v1", AiProvider.DEEPSEEK.baseUrl)
        assertEquals("deepseek-chat", AiProvider.DEEPSEEK.defaultModel)
        assertEquals("", AiProvider.OLLAMA.defaultModel) // 模型靠地址自动检测，不预置
        assertTrue("Ollama 预设应指向 11434", AiProvider.OLLAMA.baseUrl.contains("11434"))
    }

    @Test
    fun applyTo_presetOverwritesEndpointAndModel_butKeepsKeyAndPrompt() {
        val base = AiConfig().copy(apiKey = "sk-test", systemPrompt = "sys")
        val deepseek = AiProvider.DEEPSEEK.applyTo(base)
        assertEquals(AiProvider.DEEPSEEK.id, deepseek.provider)
        assertEquals(AiProvider.DEEPSEEK.baseUrl, deepseek.baseUrl)
        assertEquals(AiProvider.DEEPSEEK.defaultModel, deepseek.model)
        assertEquals("sk-test", deepseek.apiKey)
        assertEquals("sys", deepseek.systemPrompt)
    }

    @Test
    fun applyTo_custom_keepsUserEnteredEndpointAndModel() {
        val current = AiConfig(
            provider = AiProvider.OPENAI.id,
            baseUrl = "https://my.proxy/v1",
            model = "my-model"
        )
        val custom = AiProvider.CUSTOM.applyTo(current)
        assertEquals(AiProvider.CUSTOM.id, custom.provider)
        assertEquals("https://my.proxy/v1", custom.baseUrl)
        assertEquals("my-model", custom.model)
    }

    @Test
    fun apiBase_ollamaAppendsV1_othersUntouched() {
        assertEquals("http://10.0.2.2:11434/v1", AiProvider.apiBase("ollama", "http://10.0.2.2:11434"))
        assertEquals("http://10.0.2.2:11434/v1", AiProvider.apiBase("ollama", "http://10.0.2.2:11434/v1/"))
        assertEquals("https://api.openai.com/v1", AiProvider.apiBase("openai", "https://api.openai.com/v1/"))
        assertEquals("https://my.proxy/v1", AiProvider.apiBase("custom", "https://my.proxy/v1"))
    }

    @Test
    fun ollamaAltHosts_swapsLoopbackAndEmulatorHost() {
        assertEquals(listOf("http://10.0.2.2:11434"), AiProvider.ollamaAltHosts("http://127.0.0.1:11434"))
        assertEquals(listOf("http://127.0.0.1:11434"), AiProvider.ollamaAltHosts("http://10.0.2.2:11434/"))
        assertEquals(emptyList<String>(), AiProvider.ollamaAltHosts("http://192.168.1.10:11434"))
    }

    @Test
    fun extraBodyParams_thinkFalse_onlyForOllamaWhenDisabled() {
        val ollamaOn = AiConfig(provider = "ollama", disableThinking = true)
        assertEquals(false, extraBodyParams(ollamaOn).get("think"))
        // 未开启开关 / 非 Ollama：不附加任何参数（兼容接口不一定认 think）
        assertEquals(0, extraBodyParams(ollamaOn.copy(disableThinking = false)).length())
        assertEquals(0, extraBodyParams(AiConfig(disableThinking = true)).length())
    }

    @Test
    fun fromId_unknownFallsBackToOpenAI() {
        assertEquals(AiProvider.OPENAI, AiProvider.fromId(null))
        assertEquals(AiProvider.OPENAI, AiProvider.fromId("nope"))
        assertEquals(AiProvider.OLLAMA, AiProvider.fromId(AiProvider.OLLAMA.id))
    }
}
