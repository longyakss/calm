package com.example.calm.downloader

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(task: DownloadEntity): Long

    @Update
    suspend fun update(task: DownloadEntity)

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun getById(id: Long): DownloadEntity?

    @Query("SELECT * FROM downloads ORDER BY id DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads")
    suspend fun getAllOnce(): List<DownloadEntity>

    /** 排队中且优先级更高的任务数（优先级调度依据） */
    @Query("SELECT COUNT(*) FROM downloads WHERE status = :waitingStatus AND priority > :priority")
    suspend fun countHigherWaiting(waitingStatus: Int, priority: Int): Int

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: Long)

    /**
     * 只改状态（不动进度等字段）。
     * 2026-12-05：`@Update` 是全字段覆盖，暂停收尾时若与心跳交错，读-改-写会把刚写的 PAUSED
     * 又覆盖回 DOWNLOADING（MuMu 实测：UI 已暂停、DB 仍是下载中）。状态迁移用这条定向 SQL 更安全。
     */
    @Query("UPDATE downloads SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: Long, status: Int)
}
