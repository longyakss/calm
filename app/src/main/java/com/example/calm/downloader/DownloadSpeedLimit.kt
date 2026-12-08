package com.example.calm.downloader

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.downloadSettingsStore by preferencesDataStore("calm_download_settings")

/**
 * 下载限速（功能清单 #16）：
 * - 全局令牌桶限速器，[DownloadSpeedLimit.onBytes] 在读循环里按实际读到的字节调用
 * - limitKbps 0 = 不限速；多任务/多分段并发共享同一个桶
 * - 设置持久化在 DataStore "calm_download_settings"，key speed_limit_kbps
 */
object DownloadSpeedLimit {

    @Volatile
    var limitKbps: Int = 0 // 0 = 不限速

    /** 令牌桶上限：1 秒的突发余量 */
    private const val MAX_ALLOWANCE_NANOS = 1_000_000_000L

    /** 仅测试可见的桶上限 */
    internal val MAX_ALLOWANCE_FOR_TEST: Long get() = MAX_ALLOWANCE_NANOS

    /** 单次最多睡 2 秒：限速调得极低时不能让读循环一次睡太久（会触发 OkHttp 读超时） */
    private const val MAX_SLEEP_MS = 2_000L

    private var allowanceNanos = 0L
    private var lastNanos = System.nanoTime()

    /** 读循环每读到 bytes 字节调用一次；超速时同步休眠补齐。 */
    @Synchronized
    fun onBytes(bytes: Int) {
        val now = System.nanoTime()
        val plan = plan(bytes, limitKbps, now - lastNanos, allowanceNanos)
        allowanceNanos = plan.allowanceAfter
        lastNanos = now
        if (plan.sleepMs > 0) {
            Thread.sleep(plan.sleepMs)
            // 睡完把时间基准推到「现在」：这段被睡掉的时间不应再当成攒下的额度
            lastNanos = System.nanoTime()
        }
    }

    /** [plan] 的结果：本次应睡多久 + 更新后的桶余量 */
    internal data class ThrottlePlan(val sleepMs: Long, val allowanceAfter: Long)

    /**
     * 令牌桶纯计算（不睡、不读时钟，便于单测）。
     *
     * @param elapsedNanos 距上次调用的时间，先按这段时间补额度
     * @param allowanceNanos 当前桶余量
     * 额度不足（负）→ 给出补齐所需睡眠毫秒数并清空桶；超额只保留 [MAX_ALLOWANCE_NANOS]。
     * 不限速或 bytes ≤ 0 时原样返回，不做任何计算。
     */
    internal fun plan(
        bytes: Int,
        limitKbps: Int,
        elapsedNanos: Long,
        allowanceNanos: Long,
    ): ThrottlePlan {
        val bps = limitKbps.toLong() * 1024L
        if (bps <= 0 || bytes <= 0) return ThrottlePlan(0, allowanceNanos)
        var allowance = allowanceNanos + elapsedNanos.coerceAtLeast(0)
        allowance -= bytes.toLong() * 1_000_000_000L / bps
        return when {
            allowance < 0 -> {
                val sleepMs = ((-allowance) + 999_999L) / 1_000_000L
                ThrottlePlan(sleepMs.coerceAtMost(MAX_SLEEP_MS), 0)
            }
            allowance > MAX_ALLOWANCE_NANOS -> ThrottlePlan(0, MAX_ALLOWANCE_NANOS)
            else -> ThrottlePlan(0, allowance)
        }
    }
}

object DownloadSettings {
    private val KEY_SPEED = intPreferencesKey("speed_limit_kbps")

    fun speedLimitFlow(context: Context): Flow<Int> =
        context.downloadSettingsStore.data.map { it[KEY_SPEED] ?: 0 }

    suspend fun saveSpeedLimit(context: Context, kbps: Int) {
        DownloadSpeedLimit.limitKbps = kbps
        context.downloadSettingsStore.edit { it[KEY_SPEED] = kbps }
    }

    /** Worker 启动时恢复（runBlocking 场景） */
    fun loadBlocking(context: Context): Int =
        kotlinx.coroutines.runBlocking { speedLimitFlow(context).first() }
            .also { DownloadSpeedLimit.limitKbps = it }
}
