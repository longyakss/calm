package com.example.calm.downloader

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [DownloadEntity::class], version = 6, exportSchema = false)
abstract class DownloadDatabase : RoomDatabase() {

    abstract fun downloadDao(): DownloadDao

    companion object {
        @Volatile
        private var INSTANCE: DownloadDatabase? = null

        /** v3→v4：新增多镜像/分段进度列（aria2 化扩展，保留旧任务数据） */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN mirrorUrls TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE downloads ADD COLUMN segmentState TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v4→v5：YouTube 双流合并任务列 */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN isYtMerge INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v5→v6：下载 Referer 列 */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN httpReferer TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getInstance(context: Context): DownloadDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    DownloadDatabase::class.java,
                    "calm_downloads.db"
                )
                    .addMigrations(MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                    // 不再用 fallbackToDestructiveMigration：缺迁移时宁可崩溃暴露问题，
                    // 也不能静默清掉用户全部下载任务（后续加列必须配 Migration）
                    .build().also { INSTANCE = it }
            }
    }
}
