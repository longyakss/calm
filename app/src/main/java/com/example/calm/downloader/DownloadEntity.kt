package com.example.calm.downloader

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 下载任务实体：同时兼容普通直链、多连接分段、多镜像与 .m3u8 视频流
 * m3u8 任务进行中时 downloadedBytes/totalSize 存「已完成切片数/总切片数」，完成后存实际文件字节数
 */
@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,                       // 主下载链接（直链或 .m3u8）
    val fileName: String,                  // 文件名
    val localPath: String,                 // 本地保存绝对路径（默认 Download/Calm/）
    val isM3u8: Boolean = false,           // 是否为 m3u8 视频流任务
    val downloadedBytes: Long = 0,         // 已下载字节数（m3u8 进行中为已完成切片数）
    val totalSize: Long = 0,               // 总大小（m3u8 进行中为总切片数，未知为 0）
    val status: Int = STATUS_WAITING,      // 状态
    val supportResume: Boolean = true,     // 服务器是否支持断点续传（Accept-Ranges / HTTP 206）
    val cookie: String? = null,            // 网页下载携带的 Cookie（WebView 接管下载时传入）
    val priority: Int = 0,                 // 队列优先级：1=置顶（优先获得下载闸位），0=普通
    // ===== aria2 化扩展（多连接/多镜像/Metalink）=====
    val mirrorUrls: String = "",           // 备用镜像链接（换行分隔，与主链接同文件）；空=单镜像
    val segmentState: String = "",         // 分段进度 JSON；空=未分段（单流下载或未开始）
    val isYtMerge: Boolean = false,        // YouTube 双流合并任务：video 流为主下载，音频流元数据在 segmentState
    val httpReferer: String = ""           // 下载请求 Referer（B 站 CDN 等校验来源）
) {
    companion object {
        const val STATUS_WAITING = 0     // 等待
        const val STATUS_DOWNLOADING = 1 // 下载中
        const val STATUS_PAUSED = 2      // 暂停
        const val STATUS_FAILED = 3      // 失败
        const val STATUS_COMPLETED = 4   // 已完成
    }

    /** 镜像总数（含主链接）；Metalink 任务天然多镜像 */
    fun mirrorCount(): Int =
        1 + mirrorUrls.split('\n').map { it.trim() }.count { it.startsWith("http") }
}
