package com.example.calm.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载分段逻辑 SegmentCodec 的纯 JVM 单测（2026-12-08 补测：downloader 此前单测为 0）。
 *
 * 覆盖三个可独立改坏的行为点：
 * - 布局切分：段首尾相邻、不重叠、拼回来正好是文件，余数分配稳定
 * - 编解码：往返后 index 有序、done 保留；坏 JSON 返回 null（调用方据此重排）
 * - 段数策略：每段至少 2MB、上限 8、至少 1
 */
class SegmentsTest {

    @Test
    fun planLayout_coversWholeFileWithoutGapsOrOverlap() {
        val total = 1_000L
        val segs = SegmentCodec.planLayout(total, 8)
        assertEquals(8, segs.size)
        assertEquals(0L, segs.first().start)
        assertEquals(total - 1, segs.last().end)
        segs.zipWithNext().forEach { (a, b) ->
            assertEquals("段 ${a.index} 与 ${b.index} 之间有缝隙或重叠", a.end + 1, b.start)
        }
        assertEquals(total, segs.sumOf { it.end - it.start + 1 })
        // 段号连续
        assertEquals((0 until 8).toList(), segs.map { it.index })
    }

    @Test
    fun planLayout_remainderGoesToFirstSegments() {
        // 10 字节分 3 段：base=3 余 1 → 第一段 4 字节，其余各 3
        val lens = SegmentCodec.planLayout(10, 3).map { it.end - it.start + 1 }
        assertEquals(listOf(4L, 3L, 3L), lens)
    }

    @Test
    fun planLayout_evenlyDivisible_allSegmentsEqual() {
        val lens = SegmentCodec.planLayout(900, 3).map { it.end - it.start + 1 }
        assertEquals(listOf(300L, 300L, 300L), lens)
    }

    @Test
    fun encodeThenDecode_roundTrip() {
        val original = listOf(
            Segment(0, 0, 99, 40),
            Segment(1, 100, 199, 199 - 100 + 1), // 已完成
            Segment(2, 200, 299, 0),
        )
        val json = SegmentCodec.encode(original)
        val back = SegmentCodec.decode(json)
        assertEquals(original, back)
    }

    @Test
    fun decode_sortsByIndex() {
        val json = SegmentCodec.encode(
            listOf(Segment(2, 200, 299, 0), Segment(0, 0, 99, 0), Segment(1, 100, 199, 0))
        )
        assertEquals(listOf(0, 1, 2), SegmentCodec.decode(json)!!.map { it.index })
    }

    @Test
    fun decode_invalidOrBlank_returnsNull() {
        assertNull(SegmentCodec.decode(""))
        assertNull(SegmentCodec.decode("   "))
        assertNull(SegmentCodec.decode("not json"))
        assertNull(SegmentCodec.decode("[{\"i\":0}]")) // 缺字段
    }

    @Test
    fun segmentCountFor_respectsMinSizeAndCap() {
        val mb = 1024L * 1024
        assertEquals(1, SegmentCodec.segmentCountFor(1 * mb))        // 小文件不分段
        assertEquals(1, SegmentCodec.segmentCountFor(2 * mb))        // 正好 2MB → 1 段
        assertEquals(1, SegmentCodec.segmentCountFor((2 * mb) - 1))  // 差 1 字节仍 1 段
        assertEquals(2, SegmentCodec.segmentCountFor(5 * mb))
        assertEquals(8, SegmentCodec.segmentCountFor(16 * mb))
        assertEquals(8, SegmentCodec.segmentCountFor(500 * mb))      // 上限 8，不随文件增大
    }

    @Test
    fun segmentCountFor_zeroOrNegative_returnsOne() {
        // 非正数（未知大小）必须给 1 段而不是 0 或负数
        assertEquals(1, SegmentCodec.segmentCountFor(0))
        assertEquals(1, SegmentCodec.segmentCountFor(-5))
    }

    @Test
    fun planLayout_usedWithSegmentCountFor_neverProducesNegativeLength() {
        // 防御性交叉检查：segmentCountFor 给出的段数下切任何大小，段长都必须为正
        val sizes = listOf(0L, 1L, 100L, 2 * 1024L * 1024 - 1, 2 * 1024L * 1024, 3 * 1024L * 1024, 500L * 1024 * 1024)
        sizes.forEach { total ->
            val count = SegmentCodec.segmentCountFor(total)
            if (total <= 0) return@forEach // 非正数由调用方在下载前拒绝，不进入分段
            val segs = SegmentCodec.planLayout(total, count)
            segs.forEach { seg ->
                assertTrue("total=$total len=${seg.end - seg.start + 1}", seg.end - seg.start + 1 > 0)
            }
            assertEquals(total, segs.sumOf { it.end - it.start + 1 })
        }
    }

    @Test
    fun remaining_countsUndownloadedBytes() {
        assertEquals(60L, Segment(0, 0, 99, 40).remaining)
        assertEquals(0L, Segment(0, 0, 99, 100).remaining)
    }

    @Test
    fun planLayout_countLargerThanTotal_neverProducesNonPositiveLength() {
        // 3 字节要求切 8 段：旧实现会切出 5 个长度 0（end = start-1）的分段
        listOf(1, 2, 3).forEach { total ->
            val segs = SegmentCodec.planLayout(total.toLong(), 8)
            segs.forEach { assertTrue("total=$total ${it.index}: 长度必须为正", it.end - it.start + 1 > 0) }
            assertEquals(total.toLong(), segs.sumOf { it.end - it.start + 1 })
            assertEquals((0 until segs.size).toList(), segs.map { it.index })
        }
    }

    @Test
    fun planLayout_zeroBytes_givesSingleEmptySegment() {
        val segs = SegmentCodec.planLayout(0, 8)
        assertEquals(1, segs.size)
        assertEquals(0, segs[0].remaining)
    }
}
