package com.example.calm.downloader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Environment
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/**
 * Calm 下载调度管理器（单例）
 * - enqueueDownload(url, fileName)  新建任务并入队
 * - pauseDownload(id)               暂停（保留进度）
 * - resumeDownload(id)              继续（断点续传/切片恢复）
 * - deleteDownload(id, deleteFile)  删除任务（可选删除本地文件）
 * - observeAll()                    Room 实时任务流（UI 直接订阅）
 */
object DownloadManager {

    private const val CHANNEL_ID = "calm_download_channel"

    @Volatile
    private var initialized = false

    private lateinit var appContext: Context

    private val dao: DownloadDao by lazy {
        DownloadDatabase.getInstance(appContext).downloadDao()
    }

    private val workManager: WorkManager by lazy { WorkManager.getInstance(appContext) }

    /**
     * 首次使用时初始化（轻量、可在主线程组合期安全调用）：
     * 只记录 appContext 与创建通知渠道。
     * 注：应用被杀后 WorkManager 会自动恢复未完成任务，无需手动复位「下载中」状态。
     */
    fun init(context: Context) {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    appContext = context.applicationContext
                    YouTubeResolver.init(context.applicationContext)
                    initialized = true
                }
            }
        }
        ensureNotificationChannel(appContext)
    }

    /**
     * 新建下载任务（直链 / .m3u8 / .metalink 自动识别，支持多镜像），返回任务 id。
     * mirrors 为备用镜像链接（同文件）；cookie 供需要登录态的网页下载使用。
     */
    fun enqueueDownload(url: String, fileName: String?, cookie: String? = null, mirrors: List<String> = emptyList()): Long {
        var primary = url.trim()
        var mirrorList = mirrors.map { it.trim() }.filter { it.startsWith("http") }

        // Metalink：展开为 主链接 + 镜像列表
        // 超时保护：该函数对普通直链会立即返回 null（见 MetalinkParser 的首行判断），
        // 仅 .metalink/.meta4 才发网络请求。弱网下可能长时间阻塞主线程，故加 10s 上限；
        // 超时则降级为「按普通直链处理」，不影响用户拿到下载任务。
        val expanded = runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(10_000L) { MetalinkParser.expandIfMetalink(primary, cookie) }
        }
        if (expanded != null) {
            val files = expanded.second
            val mf = files.first()
            primary = mf.urls.first()
            mirrorList = mf.urls.drop(1)
            if (fileName.isNullOrBlank()) {
                return createTask(primary, mf.fileName, cookie, mirrorList, mf.size)
            }
        }
        return createTask(primary, fileName, cookie, mirrorList, 0)
    }

    private fun createTask(
        url: String,
        fileName: String?,
        cookie: String?,
        mirrors: List<String>,
        knownSize: Long
    ): Long {
        val trimmedUrl = url.trim()
        val isM3u8 = trimmedUrl.substringBefore('?').endsWith(".m3u8")

        // 文件名：优先用户输入，否则从 URL 推导
        val derivedName = fileName?.trim().takeUnless { it.isNullOrEmpty() }
            ?: deriveFileNameFromUrl(trimmedUrl, isM3u8)

        val folder = typeFolder(derivedName)
        val localFile = File(downloadDir(folder), uniqueName(derivedName, folder))
        val id = runBlocking(Dispatchers.IO) {
            dao.insert(
                DownloadEntity(
                    url = trimmedUrl,
                    fileName = derivedName,
                    localPath = localFile.absolutePath,
                    isM3u8 = isM3u8,
                    cookie = cookie?.takeIf { it.isNotBlank() },
                    mirrorUrls = mirrors.joinToString("\n"),
                    totalSize = knownSize
                )
            )
        }
        enqueueWork(id)
        return id
    }

    /** YouTube 双流合并下载：VISIONOS 解析结果 + 所选画质 → 视频主任务（音频元数据在 segmentState） */
    fun enqueueYouTubeDownload(resolved: YouTubeResolver.Resolved, option: YouTubeResolver.Option? = null): Long {
        val opt = option ?: resolved.options.firstOrNull() ?: return -1L
        val audioUrl = resolved.audioUrl
        val audioSize = resolved.audioSizeBest
        val safeName = resolved.title.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").take(40).ifBlank { "youtube" }
        val folder = typeFolder(safeName + ".mp4")
        val localFile = File(downloadDir(folder), uniqueName("${safeName}_${opt.height}p.mp4", folder))
        val id = runBlocking(Dispatchers.IO) {
            dao.insert(
                DownloadEntity(
                    url = opt.url,
                    fileName = localFile.name,
                    localPath = localFile.absolutePath,
                    totalSize = opt.size + audioSize,
                    isYtMerge = true,
                    segmentState = org.json.JSONObject()
                        .put("aUrl", audioUrl)
                        .put("aSize", audioSize)
                        .toString()
                )
            )
        }
        enqueueWork(id)
        return id
    }

    /** B 站单文件直链下载（HTML5 平台直链，Referer 必须） */
    fun enqueueBilibiliDownload(resolved: BilibiliResolver.Resolved): Long {
        val safeName = resolved.title.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").take(40).ifBlank { "bilibili" }
        val folder = typeFolder(safeName + ".mp4")
        val localFile = File(downloadDir(folder), uniqueName("$safeName.mp4", folder))
        val id = runBlocking(Dispatchers.IO) {
            dao.insert(
                DownloadEntity(
                    url = resolved.url,
                    fileName = localFile.name,
                    localPath = localFile.absolutePath,
                    totalSize = resolved.size,
                    supportResume = true,
                    httpReferer = resolved.referer
                )
            )
        }
        enqueueWork(id)
        return id
    }

    /** 暂停：取消 Worker（内部保留磁盘进度）并落库状态 */
    fun pauseDownload(id: Long) {
        workManager.cancelUniqueWork(uniqueWorkName(id))
        runBlocking(Dispatchers.IO) {
            dao.getById(id)?.let {
                if (it.status != DownloadEntity.STATUS_COMPLETED) {
                    dao.update(it.copy(status = DownloadEntity.STATUS_PAUSED))
                }
            }
        }
    }

    /** 继续：状态复位为等待并重新入队（断网时 WorkManager 自动等待网络） */
    fun resumeDownload(id: Long) {
        runBlocking(Dispatchers.IO) {
            dao.getById(id)?.let {
                if (it.status == DownloadEntity.STATUS_PAUSED || it.status == DownloadEntity.STATUS_FAILED) {
                    dao.update(it.copy(status = DownloadEntity.STATUS_WAITING))
                }
            }
        }
        enqueueWork(id)
    }

    /** 删除任务；deleteFile 为 true 时同时删除本地文件与 m3u8 临时切片目录 */
    fun deleteDownload(id: Long, deleteFile: Boolean) {
        workManager.cancelUniqueWork(uniqueWorkName(id))
        // 数据库删除很快（毫秒级），同步完成以保证 UI 立即刷新。
        val task = runBlocking(Dispatchers.IO) {
            dao.getById(id)?.also { dao.deleteById(id) }
        }
        if (task == null || !deleteFile) return
        // 文件删除可能耗时（大文件 / m3u8 切片目录），放后台协程，不阻塞主线程；
        // 失败不再静默吞掉，写操作日志便于排查（防御性设计：失败可见）。
        CoroutineScope(Dispatchers.IO).launch {
            val okFile = runCatching { File(task.localPath).delete() }.getOrDefault(false)
            val okTmp = runCatching { File(task.localPath + "_tmp").deleteRecursively() }.getOrDefault(false)
            if (!okFile || !okTmp) {
                com.example.calm.core.LogStore.log(
                    "Download", "删除文件未完全成功: ${task.fileName} (file=$okFile, tmp=$okTmp)"
                )
            }
        }
    }

    /** 批量置顶：将任务标记为高优先级，排队时优先获得下载闸位 */
    fun prioritize(ids: List<Long>) {
        runBlocking(Dispatchers.IO) {
            ids.forEach { id ->
                dao.getById(id)?.let {
                    if (it.priority < 1) dao.update(it.copy(priority = 1))
                }
            }
        }
    }

    /** 任务实时流，UI 订阅（缓存同一 Flow 实例，避免重组期反复取消/重订阅 Room 流） */
    private val allFlow by lazy { dao.observeAll() }
    fun observeAll(): Flow<List<DownloadEntity>> = allFlow

    // ================= 内部实现 =================

    private fun enqueueWork(id: Long) {
        val request = OneTimeWorkRequestBuilder<CalmDownloadWorker>()
            .setInputData(workDataOf(CalmDownloadWorker.KEY_ID to id))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .addTag("calm_download")
            .build()
        workManager.enqueueUniqueWork(uniqueWorkName(id), ExistingWorkPolicy.KEEP, request)
    }

    private fun uniqueWorkName(id: Long) = "calm_download_$id"

    private fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "下载进度", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }

    /**
     * 保存目录：已授予全盘存储权限 → 系统 Download/<分类>/（按类型分文件夹）
     * 未授权 → 应用专属下载目录（无需权限，保证可用）
     */
    private fun downloadDir(typeFolder: String): File {
        val hasFullAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                Environment.isExternalStorageManager()
        return if (hasFullAccess) {
            @Suppress("DEPRECATION")
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), typeFolder)
        } else {
            File(
                appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir,
                typeFolder
            )
        }.also { it.mkdirs() }
    }

    /** 按文件扩展名归类下载子文件夹（英文目录名，便于跨设备/跨平台访问；显示标签在下载中心另有一套中文分组） */
    private fun typeFolder(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "mkv", "webm", "avi", "mov", "flv", "ts", "m4v" -> "Videos"
            "mp3", "m4a", "aac", "wav", "ogg", "flac" -> "Music"
            "png", "jpg", "jpeg", "webp", "gif", "bmp" -> "Pictures"
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "epub" -> "Documents"
            "zip", "rar", "7z", "gz", "tar", "cbz" -> "Archives"
            "apk" -> "Apps"
            else -> "Others"
        }
    }

    private fun deriveFileNameFromUrl(url: String, isM3u8: Boolean): String {
        val raw = url.substringBefore('?').substringAfterLast('/').takeIf { it.isNotBlank() }
        val decoded = raw?.let {
            try {
                URLDecoder.decode(it, "UTF-8")
            } catch (_: Exception) {
                it
            }
        }
        val name = decoded ?: "download_${System.currentTimeMillis()}"
        return if (isM3u8 && !name.endsWith(".mp4")) "$name.mp4" else name
    }

    /** 同名文件追加序号，避免覆盖 */
    private fun uniqueName(fileName: String, folder: String): String {
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var candidate = fileName
        var i = 1
        while (File(downloadDir(folder), candidate).exists()) {
            candidate = "$base($i)$ext"
            i++
        }
        return candidate
    }
}
