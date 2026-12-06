package com.example.calm.downloader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.calm.core.FileTypes
import com.example.calm.core.LogStore
import com.example.calm.core.StorageDirs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Calm 下载调度管理器（单例）
 *
 * - enqueueDownload(url, fileName)  新建任务并入队（**立即返回，不阻塞调用线程**）
 * - pauseDownload(id)               暂停（保留进度）
 * - resumeDownload(id)              继续（断点续传/切片恢复）
 * - deleteDownload(id, deleteFile)  删除任务（可选删除本地文件）
 * - observeAll()                    Room 实时任务流（UI 直接订阅）
 *
 * **重构要点（2026-12-04 Code Review 问题 2，ANR 级）**
 * 原实现有 8 处 `runBlocking`，其中 `enqueueDownload` 内包着最长 10 秒的 metalink 网络探测，
 * 而它的调用方全部在 UI 事件里（下载确认弹窗、嗅探面板「下载」、下载中心新建、小窗下载按钮）——
 * 弱网下用户点一次「下载」，主线程就冻结到 10 秒。现在：
 * 1. 所有对外 API 只投递任务到 [ioScope]，**立即返回**；
 * 2. 「读当前列表 → 变换 → 写回」类操作全部串行化到同一线程，不会互相踩踏；
 * 3. `enqueue*` 返回值由 `Long` 改为 `Unit`（全项目调用点均未使用返回值，见 Code Review 核实）。
 */
object DownloadManager {

    private const val CHANNEL_ID = "calm_download_channel"

    @Volatile
    private var initialized = false

    private lateinit var appContext: Context

    /**
     * 内部协程域：所有写库 + 入队都投递到这里。
     *
     * 用**单线程** IO 调度器（而不是 Dispatchers.IO 的多线程池）：保证「查库 → 改状态 → 写回」这类
     * 读改写序列串行执行，不会出现暂停与续传同时写同一条记录、后写覆盖先写的竞态。
     * 真正耗时的下载本体在 CalmDownloadWorker 里，不在这个域内。
     */
    private val ioScope = CoroutineScope(
        SupervisorJob() + Executors.newSingleThreadExecutor { r ->
            Thread(r, "calm-download-dispatch").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    )

    private val dao: DownloadDao by lazy {
        DownloadDatabase.getInstance(appContext).downloadDao()
    }

    private val workManager: WorkManager by lazy { WorkManager.getInstance(appContext) }

    /**
     * 首次使用时初始化（轻量、幂等、可在主线程安全调用）：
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

    // ================= 对外 API（全部非阻塞） =================

    /**
     * 新建下载任务（直链 / .m3u8 / .metalink 自动识别，支持多镜像）。
     *
     * **立即返回。** 落库与入队在 [ioScope] 里完成；metalink 探测仍保留 10 秒上限，
     * 但超时只影响这个后台任务，界面不再冻结。
     *
     * @param mirrors 备用镜像链接（同文件）
     * @param cookie  需要登录态的网页下载使用
     */
    fun enqueueDownload(
        url: String,
        fileName: String?,
        cookie: String? = null,
        mirrors: List<String> = emptyList()
    ) {
        enqueueWithMeta(url, fileName, cookie = cookie, mirrors = mirrors)
    }

    /**
     * 带完整元数据的入队（定版 #15 · 脚本解析热更新用）。
     *
     * 脚本拿到的直链常需要 Referer（B 站等）才能下，`enqueueDownload` 不暴露 referer；
     * 这里统一收口，脚本桥 `CalmBridge.enqueueDownloadAsync` 直接调本方法，**不经 JS 内存**。
     *
     * @param referer  下载时携带的 HTTP Referer（可空）
     * @param headers  额外请求头（key=value 对，可空；已含 referer/cookie 时二者合一）
     */
    fun enqueueWithMeta(
        url: String,
        fileName: String?,
        cookie: String? = null,
        mirrors: List<String> = emptyList(),
        referer: String? = null
    ) {
        ioScope.launch {
            runCatching { createTask(url, fileName, cookie, mirrors, referer) }
                .onFailure { LogStore.log("下载", "建任务失败：${it.message}") }
        }
    }

    /** YouTube 双流合并下载：解析结果 + 所选画质 → 视频主任务（音频元数据在 segmentState）。**非阻塞** */
    fun enqueueYouTubeDownload(resolved: YouTubeResolver.Resolved, option: YouTubeResolver.Option? = null) {
        ioScope.launch {
            val opt = option ?: resolved.options.firstOrNull()
                ?: return@launch
            runCatching {
                val safeBase = "${FileTypes.sanitizeName(resolved.title, fallback = "youtube")}_${opt.height}p"
                persist(
                    url = opt.url,
                    displayName = "$safeBase.mp4",
                    totalSize = opt.size + resolved.audioSizeBest,
                    isYtMerge = true,
                    segmentState = org.json.JSONObject()
                        .put("aUrl", resolved.audioUrl)
                        .put("aSize", resolved.audioSizeBest)
                        .toString()
                )
            }.onFailure { LogStore.log("下载", "YouTube 任务创建失败：${it.message}") }
        }
    }

    /** B 站单文件直链下载（HTML5 平台直链，Referer 必须）。**非阻塞** */
    fun enqueueBilibiliDownload(resolved: BilibiliResolver.Resolved) {
        ioScope.launch {
            runCatching {
                persist(
                    url = resolved.url,
                    displayName = "${FileTypes.sanitizeName(resolved.title, fallback = "bilibili")}.mp4",
                    totalSize = resolved.size,
                    referer = resolved.referer,
                    supportResume = true
                )
            }.onFailure { LogStore.log("下载", "B 站任务创建失败：${it.message}") }
        }
    }

    /**
     * 暂停：只发「暂停意图」信号，**不 cancel Worker**（2026-12-05 MuMu 回归发现）。
     *
     * 原实现调 cancelUniqueWork：WorksManager 取消后协程在挂起点直接抛 CancellationException，
     * CalmDownloadWorker.doWork 里只 catch Exception，状态回落那段永远不执行 → UI 卡在「下载中」；
     * 且被取消的 Worker 用 KEEP 重新入队会被忽略，点「继续」没反应。
     * 现在改为：置暂停信号 → 下载循环在下一个检查点抛 PAUSE_REQUESTED → Worker 以 success 正常收尾并落 PAUSED。
     */
    fun pauseDownload(id: Long) {
        // 只发信号 + 同步 UI 实时状态，**不直接写 DB**（2026-12-05 MuMu 实测后修正）：
        // Worker 收到信号 → 抛 PAUSE_REQUESTED → doWork 的 catch 里用 NonCancellable 把「最新进度 + PAUSED」
        // 一次性落库。如果这里也写 DB，会和 Worker 的心跳/收尾写库竞态，把状态互相覆盖回 DOWNLOADING，
        // 结果就是「UI 显示已暂停、DB 还是下载中」，杀进程重开又变回下载中。
        CalmDownloadWorker.requestPause(id)
        CalmDownloadWorker.liveStatusPut(id, DownloadEntity.STATUS_PAUSED)
        // 兜底：Worker 已不在跑（例如刚被系统杀）时不会有回调，延迟确认一次状态是否落库
        ioScope.launch {
            runCatching {
                kotlinx.coroutines.delay(1500)
                val st = dao.getById(id)?.status
                if (st == DownloadEntity.STATUS_DOWNLOADING) {
                    // 确实没人收尾（Worker 已死）：补写 PAUSED，保留磁盘进度
                    dao.getById(id)?.let { dao.update(it.copy(status = DownloadEntity.STATUS_PAUSED)) }
                }
            }.onFailure { LogStore.log("下载", "暂停失败：${it.message}") }
        }
    }

    /**
     * 继续：清掉暂停意图 → 状态复位为等待 → 取消可能残留的旧 Worker 后重新入队。
     *
     * 「先 cancel 再 enqueue」是顺序敏感的：paused 的 Worker 用的是 KEEP 策略，同名工作还活着时新请求会被丢掉。
     * **非阻塞**，状态落库与入队都在 ioScope 串行完成。
     */
    fun resumeDownload(id: Long) {
        CalmDownloadWorker.clearPause(id)
        ioScope.launch {
            runCatching {
                dao.getById(id)?.let {
                    if (it.status == DownloadEntity.STATUS_PAUSED || it.status == DownloadEntity.STATUS_FAILED) {
                        dao.update(it.copy(status = DownloadEntity.STATUS_WAITING))
                    }
                }
                // 旧 Worker 可能仍在收尾（KEEP 策略下同名工作不结束就不会重新排），先取消
                workManager.cancelUniqueWork(uniqueWorkName(id))
                enqueueWork(id)
            }.onFailure { LogStore.log("下载", "继续下载失败：${it.message}") }
        }
    }

    /**
     * 删除任务；deleteFile 为 true 时同时删除本地文件与 m3u8 临时切片目录。
     *
     * 原实现用 `runBlocking` 同步等 Room 删除以「保证 UI 立即刷新」——实际上 UI 订阅的是 Room Flow，
     * 删完自然会刷新，主线程没必要等。现在整段都在 IO 域；文件删除失败会写操作日志（失败可见）。
     */
    fun deleteDownload(id: Long, deleteFile: Boolean) {
        workManager.cancelUniqueWork(uniqueWorkName(id))
        ioScope.launch {
            runCatching {
                val task = dao.getById(id)?.also { dao.deleteById(id) } ?: return@launch
                if (!deleteFile) return@launch
                val okFile = runCatching { File(task.localPath).delete() }.getOrDefault(false)
                val okTmp = runCatching { File(task.localPath + "_tmp").deleteRecursively() }.getOrDefault(false)
                if (!okFile || !okTmp) {
                    LogStore.log("Download", "删除文件未完全成功: ${task.fileName} (file=$okFile, tmp=$okTmp)")
                }
            }.onFailure { LogStore.log("下载", "删除任务失败：${it.message}") }
        }
    }

    /** 批量置顶：任务标记为高优先级，排队时优先获得下载闸位。**非阻塞** */
    fun prioritize(ids: List<Long>) {
        ioScope.launch {
            runCatching {
                ids.forEach { id ->
                    dao.getById(id)?.let {
                        if (it.priority < 1) dao.update(it.copy(priority = 1))
                    }
                }
            }.onFailure { LogStore.log("下载", "置顶失败：${it.message}") }
        }
    }

    /** 任务实时流，UI 订阅（缓存同一 Flow 实例，避免重组期反复取消/重订阅 Room 流） */
    private val allFlow by lazy { dao.observeAll() }

    fun observeAll(): Flow<List<DownloadEntity>> = allFlow

    // ================= 内部实现 =================

    /** metalink 展开 + 落库（运行在 [ioScope]，绝不阻塞调用线程） */
    private suspend fun createTask(
        url: String,
        fileName: String?,
        cookie: String?,
        mirrors: List<String>,
        referer: String? = null
    ) {
        var primary = url.trim()
        var mirrorList = mirrors.map { it.trim() }.filter { it.startsWith("http") }
        var name = fileName?.trim().takeUnless { it.isNullOrBlank() }
        var knownSize = 0L

        // Metalink：仅 .metalink/.meta4 才发网络请求，普通直链首行即返回 null。
        // 超时降级为「按普通直链处理」，不影响用户拿到下载任务。
        val expanded = withTimeoutOrNull(10_000L) {
            runCatching { MetalinkParser.expandIfMetalink(primary, cookie) }.getOrNull()
        }
        if (expanded != null) {
            val mf = expanded.second.first()
            primary = mf.urls.first()
            mirrorList = mf.urls.drop(1)
            knownSize = mf.size
            if (name == null) name = mf.fileName
        }

        persist(
            url = primary,
            displayName = name ?: deriveFileNameFromUrl(primary),
            totalSize = knownSize,
            cookie = cookie,
            mirrors = mirrorList,
            referer = referer
        )
        // m3u8 改名成 .mp4 的动作已收进 persist（原 deriveFileNameFromUrl 里那份重复逻辑删掉）
    }

    /**
     * 唯一落库入口。
     *
     * 原实现三个 `enqueue*` 各写一遍「取目录 → uniqueName → File → insert → enqueueWork」，
     * 且目录与分类逻辑各自复制了一份（见 Code Review 问题 3a/3b）。
     */
    private suspend fun persist(
        url: String,
        displayName: String,
        totalSize: Long = 0L,
        cookie: String? = null,
        mirrors: List<String> = emptyList(),
        referer: String? = null,
        isM3u8: Boolean = false,
        isYtMerge: Boolean = false,
        supportResume: Boolean = false,
        segmentState: String? = null
    ): Long {
        val trimmed = url.trim()
        // m3u8 清单在下载完成后会被合并成 mp4，命名与分类都按 mp4 处理
        val m3u8 = isM3u8 || trimmed.substringBefore('?').endsWith(".m3u8")
        val finalName = if (m3u8 && !displayName.endsWith(".mp4", ignoreCase = true)) {
            "$displayName.mp4"
        } else {
            displayName
        }

        val dir = StorageDirs.downloadsSubDir(appContext, FileTypes.downloadFolderFor(finalName))
        // 目录只解析一次；uniqueName 只做 File.exists() 探测（原实现每次重名检查都 mkdirs 一次）
        val localFile = File(dir, uniqueName(dir, finalName))

        val id = withContext(Dispatchers.IO) {
            dao.insert(
                DownloadEntity(
                    url = trimmed,
                    // 与磁盘文件名保持一致（重名时带 (1) 后缀），下载中心显示名不会和实际文件对不上
                    fileName = localFile.name,
                    localPath = localFile.absolutePath,
                    isM3u8 = m3u8,
                    isYtMerge = isYtMerge,
                    cookie = cookie?.takeIf { it.isNotBlank() },
                    mirrorUrls = mirrors.joinToString("\n"),
                    httpReferer = referer?.takeIf { it.isNotBlank() } ?: "",
                    totalSize = totalSize,
                    supportResume = supportResume,
                    segmentState = segmentState ?: ""
                )
            )
        }
        enqueueWork(id)
        return id
    }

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
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "下载进度", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }

    /** URL → 文件名（m3u8 统一改名为 .mp4；中文/空格文件名在部分站点未编码，保留 URLDecoder 容错） */
    private fun deriveFileNameFromUrl(url: String): String {
        val m3u8 = url.substringBefore('?').endsWith(".m3u8")
        val raw = url.substringBefore('?').substringAfterLast('/').takeIf { it.isNotBlank() }
        val decoded = raw?.let {
            try {
                URLDecoder.decode(it, "UTF-8")
            } catch (_: Exception) {
                it
            }
        }
        val name = decoded ?: "download_${System.currentTimeMillis()}"
        return if (m3u8 && !name.endsWith(".mp4")) "$name.mp4" else name
    }

    /** 同目录下生成不重名文件名（追加 (1)(2)…）；目录由调用方传入，不重复 mkdirs */
    private fun uniqueName(dir: File, fileName: String): String {
        if (!File(dir, fileName).exists()) return fileName
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var i = 1
        while (true) {
            val candidate = "$base($i)$ext"
            if (!File(dir, candidate).exists()) return candidate
            i++
        }
    }
}
