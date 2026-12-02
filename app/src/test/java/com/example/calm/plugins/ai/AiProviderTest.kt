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
    fun fromId_unknownFallsBackToOpenAI() {
        assertEquals(AiProvider.OPENAI, AiProvider.fromId(null))
        assertEquals(AiProvider.OPENAI, AiProvider.fromId("nope"))
        assertEquals(AiProvider.OLLAMA, AiProvider.fromId(AiProvider.OLLAMA.id))
    }
}
