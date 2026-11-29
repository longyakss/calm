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

    private var allowanceNanos = 0L
    private var lastNanos = System.nanoTime()

    /** 读循环每读到 bytes 字节调用一次；超速时同步休眠补齐。 */
    @Synchronized
    fun onBytes(bytes: Int) {
        val bps = limitKbps * 1024L
        if (bps <= 0 || bytes <= 0) return
        val now = System.nanoTime()
        allowanceNanos += now - lastNanos
        lastNanos = now
        allowanceNanos -= bytes * 1_000_000_000L / bps
        if (allowanceNanos < 0) {
            val sleepMs = (-allowanceNanos + 999_999L) / 1_000_000L
            if (sleepMs > 0) {
                Thread.sleep(sleepMs.coerceAtMost(2_000L))
                lastNanos = System.nanoTime()
            }
            allowanceNanos = 0
        } else if (allowanceNanos > 1_000_000_000L) {
            allowanceNanos = 1_000_000_000L // 桶上限 1 秒的突发余量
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
