package com.example.calm.core

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.calm.reader.CloudSync
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit

private val Context.backupSyncStore by preferencesDataStore("calm_backup_sync")

/**
 * 云同步自动备份（阶段 D）：间隔天数存储 + 周期 Worker 调度。
 * 0 = 仅手动；>0 = 每 N 天自动上传本地全量数据到 WebDAV。
 */
object BackupSync {

    private val KEY_INTERVAL = intPreferencesKey("auto_interval_days")
    private const val WORK_NAME = "calm_backup_sync"

    fun intervalFlow(context: Context) = context.applicationContext.backupSyncStore.data
        .map { it[KEY_INTERVAL] ?: 0 }

    suspend fun saveInterval(context: Context, days: Int) {
        context.applicationContext.backupSyncStore.edit { it[KEY_INTERVAL] = days }
        schedule(context, days)
    }

    /** 按间隔天数调度/取消周期备份（0 取消；仅联网时运行） */
    fun schedule(context: Context, days: Int) {
        val wm = WorkManager.getInstance(context.applicationContext)
        wm.cancelUniqueWork(WORK_NAME)
        if (days <= 0) return
        val req = PeriodicWorkRequestBuilder<BackupSyncWorker>(days.toLong(), TimeUnit.DAYS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.REPLACE, req)
    }
}

/** 周期备份：把本地全量数据上传到 WebDAV（失败重试） */
class BackupSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val cfg = CloudSync.configFlow(ctx).first()
        if (!cfg.enabled) return Result.success()
        return try {
            CloudSync.push(ctx, cfg)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}
