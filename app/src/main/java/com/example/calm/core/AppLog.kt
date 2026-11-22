package com.example.calm.core

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** 操作日志实体（复刻旧版 BR-001/002）：24 小时保留。 */
@Entity(tableName = "app_log")
data class AppLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val time: Long,
    val tag: String,
    val message: String,
)

@Dao
interface AppLogDao {
    @Insert
    suspend fun insert(log: AppLogEntity)

    @Query("SELECT * FROM app_log WHERE time >= :since ORDER BY time DESC")
    fun observeSince(since: Long): Flow<List<AppLogEntity>>

    @Query("DELETE FROM app_log WHERE time < :since")
    suspend fun prune(since: Long)

    @Query("DELETE FROM app_log")
    suspend fun clearAll()
}

@Database(entities = [AppLogEntity::class], version = 1, exportSchema = false)
abstract class AppLogDatabase : RoomDatabase() {
    abstract fun appLogDao(): AppLogDao

    companion object {
        @Volatile
        private var INSTANCE: AppLogDatabase? = null

        fun getInstance(context: Context): AppLogDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppLogDatabase::class.java,
                    "calm_app_log.db"
                ).build().also { INSTANCE = it }
            }
    }
}

/**
 * 操作日志中心（复刻旧版 LogStore，去 Hilt 改 object）：
 * 异步写入、启动时清理 24h 前旧日志、崩溃前同步写入兜底。
 * 全局调用：LogStore.log(context, tag, message)
 */
object LogStore {

    private const val KEEP_MS = 24L * 60 * 60 * 1000
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var dao: AppLogDao? = null

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        if (dao != null) return
        appContext = context.applicationContext
        val d = AppLogDatabase.getInstance(context).appLogDao()
        dao = d
        scope.launch { d.prune(System.currentTimeMillis() - KEEP_MS) }
    }

    /** 无 context 便捷写入（init 后可用） */
    fun log(tag: String, message: String) {
        val ctx = appContext ?: return
        log(ctx, tag, message)
    }

    /** 普通异步写入（UI 线程安全） */
    fun log(context: Context, tag: String, message: String) {
        val d = dao ?: AppLogDatabase.getInstance(context).appLogDao().also { dao = it }
        scope.launch {
            runCatching {
                d.insert(AppLogEntity(time = System.currentTimeMillis(), tag = tag, message = message))
            }
        }
    }

    /** 崩溃兜底：同步写入（仅崩溃处理器等极端场景使用） */
    fun logBlocking(context: Context, tag: String, message: String) {
        val d = dao ?: AppLogDatabase.getInstance(context).appLogDao().also { dao = it }
        runCatching {
            kotlinx.coroutines.runBlocking {
                d.insert(AppLogEntity(time = System.currentTimeMillis(), tag = tag, message = message))
            }
        }
    }

    /** 观察最近 24 小时日志（新→旧）；未 init 时返回空流 */
    fun observeAll(): Flow<List<AppLogEntity>> =
        dao?.observeSince(System.currentTimeMillis() - KEEP_MS)
            ?: kotlinx.coroutines.flow.flowOf(emptyList())

    suspend fun clearAll() {
        dao?.clearAll()
    }
}
