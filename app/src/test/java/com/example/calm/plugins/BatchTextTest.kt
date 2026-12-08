package com.example.calm.plugins

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 批量翻译合并/拆分 BatchText 单测（定版 #11 · P1/P3）。
 * 核心契约：批内段落数不变、按分隔符拆回不串位、失败时原文兜底、超长自动分批。
 */
class BatchTextTest {

    @Test
    fun batch_smallInput_singleBatch_withSources() {
        val texts = listOf("第一段", "第二段", "第三段")
        val batches = BatchText.batch(texts)
        assertEquals(1, batches.size)
        assertEquals(texts, batches[0].sources)
        // 拼好的批字符串用 %% 分隔
        assertTrue(batches[0].text.contains(BatchText.SEP))
    }

    @Test
    fun batch_longInput_splitsIntoMultipleBatches() {
        // 每段 1200 字符，maxChars 2000 → 每批只能放 1 段（两段 2400 > 2000）
        val seg = "a".repeat(1200)
        val texts = listOf(seg, seg, seg, seg)
        val batches = BatchText.batch(texts, maxChars = 2000)
        assertEquals(4, batches.size)
        batches.forEach { assertEquals(1, it.sources.size) }
    }

    @Test
    fun batch_skipsEmptySegments() {
        val texts = listOf("甲", "  ", "乙", "", "丙")
        val batches = BatchText.batch(texts)
        assertEquals(1, batches.size)
        assertEquals(listOf("甲", "乙", "丙"), batches[0].sources)
    }

    @Test
    fun split_roundTrip_preservesCountAndContent() {
        val texts = listOf("hello", "world", "foo")
        val batch = BatchText.batch(texts).single()
        // 模拟「模型原样返回」（含分隔符）
        val result = BatchText.split(batch.text, batch.sources)
        assertEquals(texts, result)
    }

    @Test
    fun split_fewerParts_fallsBackToOriginal() {
        // 模型返回的段数少于原文 → 缺失段用原文兜底（失败可见，不空）
        val original = listOf("甲", "乙", "丙")
        val result = BatchText.split("翻甲\n%%\n翻乙", original)
        assertEquals(listOf("翻甲", "翻乙", "丙"), result)
    }

    @Test
    fun split_emptySegments_inResult_replacedByOriginal() {
        // 某段译文为空 → 用原文兜底
        val original = listOf("甲", "乙")
        val result = BatchText.split("翻甲\n%%\n  ", original)
        assertEquals(listOf("翻甲", "乙"), result)
    }

    @Test
    fun split_moreParts_ignoredBeyondOriginal() {
        // 模型返回多余段 → 只取前 N 段
        val original = listOf("甲", "乙")
        val result = BatchText.split("翻甲\n%%\n翻乙\n%%\n多余", original)
        assertEquals(listOf("翻甲", "翻乙"), result)
    }

    @Test
    fun batch_sourcesAreTrimmed() {
        val texts = listOf("  甲  ", "\n乙\n", "丙")
        val batch = BatchText.batch(texts).single()
        assertEquals(listOf("甲", "乙", "丙"), batch.sources)
    }

    @Test
    fun aligned_matchesSourceCount() {
        assertTrue(BatchText.aligned("翻甲" + BatchText.SEP + "翻乙" + BatchText.SEP + "翻丙", listOf("甲", "乙", "丙")))
        // 单段批次没有分隔符，也算对齐
        assertTrue(BatchText.aligned("翻甲", listOf("甲")))
    }

    @Test
    fun aligned_separatorMergedByModel_isRejected() {
        // 模型把两段并成一段 / 吃掉一段 → 段数不等 → 不能按下标对位
        assertTrue(!BatchText.aligned("翻甲翻乙", listOf("甲", "乙")))
        assertTrue(!BatchText.aligned("翻甲" + BatchText.SEP + "翻乙", listOf("甲", "乙", "丙")))
        assertTrue(!BatchText.aligned("翻甲" + BatchText.SEP + BatchText.SEP + "翻丙", listOf("甲", "乙", "丙")))
    }

    @Test
    fun injectJs_targetsCollectedMarkers_notLeafNodeOrder() {
        // 回归：注入端必须按采集时打的 data-calm-tid 找节点，不得另数一套叶子节点下标
        val js = buildInjectJs(listOf("译文一", "译文<b>二</b>"))
        assertTrue(js.contains("[data-calm-tid]"))
        assertTrue(!js.contains("childElementCount===0"))
        // 译文经 Base64 传入，含 HTML 也不会被当成标签执行
        assertTrue(!js.contains("<b>"))
        assertTrue(js.contains("atob("))
    }
}
