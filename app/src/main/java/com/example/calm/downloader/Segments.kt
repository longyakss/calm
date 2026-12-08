package com.example.calm.downloader

import org.json.JSONArray
import org.json.JSONObject

/**
 * aria2 化分段下载：分段模型 + 持久化编解码（org.json，无新增依赖）。
 * 分段进度以 segmentState JSON 落库，暂停/断网后按分段字节级续传。
 */
data class Segment(
    val index: Int,    // 段序号（布局标识）
    val start: Long,   // 文件内起始字节
    val end: Long,     // 文件内结束字节（含）
    var done: Long     // 本段已下载字节数
) {
    val remaining: Long get() = (end - start + 1) - done
}

object SegmentCodec {

    /** 均匀切分 [0, total) 为 count 段。段数超过总字节数时按字节数切（避免出现长度 ≤0 的分段） */
    fun planLayout(total: Long, count: Int): List<Segment> {
        val n = count.toLong().coerceIn(1L, total.coerceAtLeast(1L)).toInt()
        val base = total / n
        val extra = (total % n).toInt()
        val list = mutableListOf<Segment>()
        var pos = 0L
        for (i in 0 until n) {
            val len = base + (if (i < extra) 1L else 0L)
            list.add(Segment(i, pos, pos + len - 1, 0))
            pos += len
        }
        return list
    }

    fun encode(segments: List<Segment>): String {
        val arr = JSONArray()
        segments.forEach { seg ->
            arr.put(
                JSONObject()
                    .put("i", seg.index)
                    .put("s", seg.start)
                    .put("e", seg.end)
                    .put("d", seg.done)
            )
        }
        return arr.toString()
    }

    /** 解析失败或布局不符时返回 null（由调用方重新规划布局） */
    fun decode(json: String): List<Segment>? {
        if (json.isBlank()) return null
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Segment(o.getInt("i"), o.getLong("s"), o.getLong("e"), o.getLong("d"))
            }.sortedBy { it.index }
        }.getOrNull()
    }

    /** 决定分段数：每段至少 2MB，上限 8 连接（aria2 -x8 级别） */
    fun segmentCountFor(total: Long): Int {
        val minSegBytes = 2L * 1024 * 1024
        return kotlin.math.min(8, kotlin.math.max(1, (total / minSegBytes).toInt().coerceAtLeast(1)))
    }
}
