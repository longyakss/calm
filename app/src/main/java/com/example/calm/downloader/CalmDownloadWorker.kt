package com.example.calm.downloader

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.example.calm.MainActivity
import com.example.calm.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Calm 弱网抗断流下载 Worker
 * - 普通文件：Range 断点续传（HTTP 206），指数退避自动重连（1s→16s，最多 10 次）
 * - m3u8：交给 [M3u8Downloader] 并发切片下载与合并
 * - 前台通知实时进度；断网自动挂起、网络恢复由 WorkManager 自动唤醒续传
 */
class CalmDownloadWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {

        /**
         * 用户暂停信号的进程内通道（DownloadManager.pauseDownload → 本 Worker）。
         *
         * 为什么不从数据库读：WorkManager 的 cancel 是异步的，Worker 往往在收到取消前就已经在跑；
         * 而用户在暂停后立刻点「继续」时，DB 里存的已经是 PAUSED（不只是自己的 ID），读 DB 会误判。
         * 所以只认「这个任务 ID 有没有被主动暂停过」。
         */
        private val pauseSignals = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

        /** 记录用户暂停意图；Worker 在下一个检查点抛出 PAUSE_REQUESTED */
        fun requestPause(id: Long) {
            pauseSignals.add(id)
        }

        /** 供 DownloadManager 同步 UI 实时状态（暂停/继续等管理器侧动作） */
        fun liveStatusPut(id: Long, status: Int) {
            liveStatus[id] = status
        }

        /** 新一次开始/继续时清除暂停意图 */
        fun clearPause(id: Long) {
            pauseSignals.remove(id)
        }
        const val KEY_ID = "download_id"
        private const val CHANNEL_ID = "calm_download_channel"
        private const val NOTIF_ID = 1001

        /** 下载请求 UA（浏览器标准 UA；YouTube/CDN 拒绝 okhttp 默认 UA） */
        private const val DOWNLOAD_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

        /** UI 读取的实时网速表（bytes/sec），任务结束自动移除 */
        val speedMap = java.util.concurrent.ConcurrentHashMap<Long, Long>()

        /** UI 读取的实时进度（downloadedBytes to totalSize）：worker 内存直供，绕过 Room 流延迟 */
        val liveProgress = java.util.concurrent.ConcurrentHashMap<Long, Pair<Long, Long>>()

        /** UI 读取的实时状态覆盖（worker 侧最新状态，完成/暂停/失败即刻反映） */
        val liveStatus = java.util.concurrent.ConcurrentHashMap<Long, Int>()

        /** 全局并发闸：同时最多 3 个任务活跃下载，其余排队（避免带宽摊薄） */
        val downloadSlots = java.util.concurrent.Semaphore(3)

        /** 通知派发线程（fire-and-forget）：系统通知服务挂起时不拖累下载引擎 */
        private val notifyExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "calm-dl-notify").apply { isDaemon = true }
        }

        /** 统一构造下载请求：UA + Cookie + Referer（YouTube/CDN/B 站 CDN 校验） */
        private fun buildRequest(url: String, cookie: String?, referer: String? = null, vararg headers: Pair<String, String>): Request =
            Request.Builder().url(url)
                .header("User-Agent", DOWNLOAD_UA)
                .apply { cookie?.takeIf { it.isNotBlank() }?.let { header("Cookie", it) } }
                .apply { referer?.takeIf { it.isNotBlank() }?.let { header("Referer", it) } }
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()

        fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(NotificationManager::class.java)
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL_ID, "下载进度", NotificationManager.IMPORTANCE_LOW)
                    )
                }
            }
        }
    }

    /** 本次执行的任务 ID（成员化：暂停判定在多个私有函数里都要读） */
    private val id: Long get() = inputData.getLong(KEY_ID, -1L)

    private val dao by lazy { DownloadDatabase.getInstance(applicationContext).downloadDao() }

    /**
     * 「用户暂停」标志（2026-12-05 MuMu 回归发现）。
     *
     * 不能只用基类 ListenableWorker 的 isStopped 判断：
     * 1) 取消后协程在任意挂起点直接抛出 CancellationException，而 doWork 里的 catch 只捕 Exception，
     *    状态回落（PAUSED/FAILED）那段根本不会执行，UI 上会永远停在「下载中」；
     * 2) 仅靠协程取消，Worker 是「失败」语义，用 KEEP 策略重新入队会被忽略，用户点「继续」无反应；
     * 3) 下载读循环里大量 isStopped 判断在真实暂停时也查不到「是谁停的」。
     *
     * 因此：主动暂停时先置 PAUSE_REQUESTED_ID，下载循环抛 IOException("PAUSE_REQUESTED")，
     * Worker 以 Result.success() 正常收尾（进度保留在磁盘 + segmentState），UI 看到 PAUSED 即可继续。
     */
    @Volatile
    private var pauseRequested = false

    /** 用户暂停判定：本实例已收到暂停请求，或该任务被标记暂停，或基类已被取消 */
    private val isPauseRequested: Boolean
        get() = pauseRequested || pauseSignals.contains(id) || isStopped

    private val client by lazy { NetworkClient.okHttpClient }

    override suspend fun doWork(): Result {
        // 恢复全局限速设置（功能清单 #16；0 = 不限速）
        runCatching { DownloadSettings.loadBlocking(applicationContext) }
        if (id <= 0) return Result.failure()
        // 2026-12-05 修复（A3 回归）：原实现无条件 `clearPause(id)`。
        // 用户点暂停后 Worker 可能因重试/重新入队再次启动，一旦清掉信号就会继续下完并 SUCCESS，
        // 暂停完全失效（实测：点暂停后 Worker SUCCESS，状态卡在 DOWNLOADING）。
        // 现在 pauseSignals 只在两处清除：新建任务（persist）与用户点"继续"（resumeDownload 会先把状态置 WAITING）。
        // 这里不再自行清除暂停意图；若任务已明确为 PAUSED，直接结束，不碰文件。
        if (pauseSignals.contains(id)) {
            val st = dao.getById(id)?.status
            if (st == DownloadEntity.STATUS_PAUSED) return Result.success()
            // 为用户「继续」而重启的情况：resumeDownload 已把状态改为 WAITING 并清信号，走到这里说明信号已清
        }
        val task = dao.getById(id) ?: return Result.failure()
        if (task.status == DownloadEntity.STATUS_COMPLETED) return Result.success()

        ensureNotificationChannel(applicationContext)
        File(task.localPath).parentFile?.mkdirs()

        // 并发闸：最多 3 个任务同时活跃下载；排队时优先级高的任务优先获得闸位
        while (true) {
            if (isPauseRequested) {
                // 排队中被暂停：必须落 PAUSED，否则 UI 停在「等待中」且无法继续
                withContext(kotlinx.coroutines.NonCancellable) {
                    dao.getById(id)?.let { latest ->
                        if (latest.status != DownloadEntity.STATUS_COMPLETED) {
                            dao.update(latest.copy(status = DownloadEntity.STATUS_PAUSED))
                        }
                    }
                }
                liveStatus[id] = DownloadEntity.STATUS_PAUSED
                return Result.success()
            }
            // 每轮刷新自身优先级（支持排队中置顶即时生效）
            val myPriority = dao.getById(id)?.priority ?: task.priority
            val higherWaiting = runCatching {
                dao.countHigherWaiting(DownloadEntity.STATUS_WAITING, myPriority)
            }.getOrDefault(0)
            // 没有更高优先级任务排队时才抢闸，避免普通任务插队
            if (higherWaiting == 0 && downloadSlots.tryAcquire()) break
            kotlinx.coroutines.delay(600)
        }

        dao.update(task.copy(status = DownloadEntity.STATUS_DOWNLOADING))
        liveStatus[id] = DownloadEntity.STATUS_DOWNLOADING
        liveProgress[id] = task.downloadedBytes to task.totalSize
        try {
            setForeground(createForegroundInfo(task.fileName, 0))
        } catch (_: Exception) {
            // 前台服务启动失败（如后台限制）不阻断下载，仅无通知
        }

        try {
            if (task.isYtMerge) {
                downloadYtMerge(task)
            } else if (task.isM3u8) {
                downloadM3u8(task)
            } else {
                downloadNormal(task)
            }
            speedMap.remove(id)
            notifyExecutor.execute { notifyDone(task) }
            return Result.success()
        } catch (e: Exception) {
            speedMap.remove(id)
            val paused = isPauseRequested || (e is IOException && e.message == "PAUSE_REQUESTED")
            // 保留最新进度落库；用户暂停→PAUSED，真实失败→FAILED
            withContext(NonCancellable) {
                dao.getById(id)?.let { latest ->
                    if (latest.status == DownloadEntity.STATUS_DOWNLOADING) {
                        dao.update(
                            latest.copy(
                                status = if (paused) DownloadEntity.STATUS_PAUSED else DownloadEntity.STATUS_FAILED
                            )
                        )
                    }
                }
                // 再用定向 SQL 保底一次：@Update 是全字段覆盖，若与心跳的读-改-写交错，
                // 上面那次写入可能被覆盖回 DOWNLOADING（MuMu 实测：UI 已暂停、DB 仍是 2）。
                dao.updateStatus(
                    id,
                    if (paused) DownloadEntity.STATUS_PAUSED else DownloadEntity.STATUS_FAILED
                )
            }
            liveStatus[id] = if (paused) DownloadEntity.STATUS_PAUSED else DownloadEntity.STATUS_FAILED
            if (!paused) {
                com.example.calm.core.LogStore.log(
                    applicationContext, "下载",
                    "失败：${task.fileName} — ${e.message ?: e.javaClass.simpleName}"
                )
            }
            // 暂停也是「正常收尾」：FAILURE 会让任务在下载中心显示「失败」，
            // 而用户只是点了暂停。取消/暂时性失败另由 WorkManager 后台重试兜住。
            return if (paused) Result.success() else Result.failure()
        } finally {
            liveProgress.remove(id) // 状态覆盖保留（与已落库状态一致），进度回退到 Room 值
            downloadSlots.release() // 归还并发闸位（含取消/失败路径）
        }
    }

    // ================= 普通直链下载（aria2 化：探测 → 分段多连接/多镜像 → 单流回退） =================

    /** 镜像探测结果 */
    private class ProbeResult(val url: String, val total: Long, val rangeOk: Boolean)

    private suspend fun downloadNormal(task: DownloadEntity) {
        val urls = buildMirrorList(task)
        val cookieHeader = task.cookie?.takeIf { it.isNotBlank() }

        // 依次探测镜像，取第一个可用的（Range 支持 + 总大小）
        val refHeader = task.httpReferer.takeIf { it.isNotBlank() }
        var probe: ProbeResult? = null
        for (u in urls) {
            probe = probeUrl(u, cookieHeader, refHeader)
            if (probe != null) break
        }
        val p = probe ?: throw IOException("无法连接下载源")

        // 2026-12-05 修复（A3 回归）：探测阶段（Range: bytes=0-0）可能耗时数秒，
        // 期间用户点暂停只会置暂停信号；这里必须再检查一次，否则会带着暂停信号继续下载，
        // 各分段在 withRetry 入口抛 PAUSE_REQUESTED → 被 join() 吞掉 → 任务被误标 COMPLETED。
        if (isPauseRequested) throw IOException("PAUSE_REQUESTED")

        val segCount = if (p.rangeOk && p.total > 0) SegmentCodec.segmentCountFor(p.total) else 1
        if (p.rangeOk && p.total >= 8L * 1024 * 1024 && segCount > 1) {
            downloadSegmented(task, urls, p.total, cookieHeader, refHeader) // ≥8MB 且支持 Range：多连接分段
        } else {
            downloadSingleStream(task, p.url, cookieHeader, refHeader)      // 小文件/未知大小/不支持 Range：单流续传
        }
    }

    /** 主链接 + 备用镜像去重（保持顺序） */
    private fun buildMirrorList(task: DownloadEntity): List<String> =
        (listOf(task.url) + task.mirrorUrls.split('\n').map { it.trim() })
            .filter { it.startsWith("http") }
            .distinct()

    /** 探测单个镜像：Range: bytes=0-0 拿 Content-Range 总大小与 206 支持性；网页响应视为失效链接 */
    private suspend fun probeUrl(url: String, cookieHeader: String?, refererHeader: String? = null): ProbeResult? =
        withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(buildRequest(url, cookieHeader, refererHeader, "Range" to "bytes=0-0")).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    if (isHtmlResponse(resp)) return@runCatching null // 返回网页=链接过期或需登录
                    if (resp.code == 206) {
                        val total = (resp.header("Content-Range") ?: "").substringAfter('/').toLongOrNull() ?: -1L
                        if (total > 0) ProbeResult(url, total, true) else null
                    } else {
                        val len = resp.body?.contentLength() ?: -1L
                        if (len > 0) ProbeResult(url, len, false) else ProbeResult(url, -1L, false)
                    }
                }
            }.getOrNull()
        }

    /** 多连接分段下载：段内 Range 续传、镜像轮换、分段进度 JSON 落库（暂停/断网字节级恢复） */
    private suspend fun downloadSegmented(
        task: DownloadEntity,
        urls: List<String>,
        total: Long,
        cookieHeader: String?,
        refererHeader: String? = null
    ) {
        val outFile = File(task.localPath)
        val segCount = SegmentCodec.segmentCountFor(total)

        // 恢复旧分段（布局一致时）或重新规划
        val saved = SegmentCodec.decode(task.segmentState)
        val segments = if (saved != null && saved.size == segCount && saved.lastOrNull()?.end == total - 1) {
            saved.toMutableList()
        } else {
            SegmentCodec.planLayout(total, segCount).toMutableList()
        }

        // 预分配整文件空间（分段各写各的区间，互不干扰）
        withContext(Dispatchers.IO) {
            java.io.RandomAccessFile(outFile, "rw").use { it.setLength(total) }
        }

        val downloadedSum = java.util.concurrent.atomic.AtomicLong(segments.sumOf { it.done })
        val allDone = java.util.concurrent.atomic.AtomicBoolean(false)
        val nextSeg = java.util.concurrent.atomic.AtomicInteger(0)
        var speedBaseTime = System.currentTimeMillis()
        var speedBaseBytes = downloadedSum.get()

        try {
            coroutineScope {
                // 进度落库 / 网速 / 通知 flusher
                launch {
                    var lastDb = 0L
                    var tick = 0
                    while (!allDone.get()) {
                        delay(600)
                        // 暂停信号一到就停手：否则本协程会拿着「读出来的旧实体」继续写，
                        // 把 DownloadManager.pauseDownload 刚写进去的 PAUSED 覆盖回 DOWNLOADING
                        // （2026-12-05 MuMu 实测的竞态：UI 已显示已暂停，DB 仍是 DOWNLOADING）。
                        if (isPauseRequested) break
                        if (++tick % 5 == 0) android.util.Log.i("CalmDL", "flusher tick ${task.id} dl=${downloadedSum.get()}")
                        val now = System.currentTimeMillis()
                        val dl = downloadedSum.get()
                        if (now - lastDb >= 550 && dl > 0) {
                            val speed = ((dl - speedBaseBytes) * 1000 / (now - speedBaseTime + 1)).coerceAtLeast(0)
                            speedBaseBytes = dl
                            speedBaseTime = now
                            speedMap[task.id] = speed
                            liveProgress[task.id] = dl to total
                            val json = synchronized(segments) { SegmentCodec.encode(segments) }
                            // 通知调用可能因系统服务挂起而阻塞——移到独立线程，flusher 永不阻塞
                            dao.getById(task.id)?.let { latest ->
                                if (latest.status == DownloadEntity.STATUS_DOWNLOADING) {
                                    dao.update(
                                        latest.copy(
                                            downloadedBytes = dl,
                                            totalSize = total,
                                            segmentState = json,
                                            supportResume = true
                                        )
                                    )
                                }
                            }
                            notifyExecutor.execute { notifyProgress(task, dl, total) }
                        }
                    }
                }
                // 分段工作池：每协程一个连接，AtomicInteger 认领下一段（段数=连接数，上限 8）
                val segJobs = List(segCount) {
                    launch(Dispatchers.IO) {
                        while (true) {
                            if (isPauseRequested) throw IOException("PAUSE_REQUESTED")
                            val i = nextSeg.getAndIncrement()
                            if (i >= segments.size) return@launch
                            downloadSegmentToFile(task, segments[i], urls, cookieHeader, refererHeader) { n ->
                                downloadedSum.addAndGet(n.toLong())
                            }
                        }
                    }
                }
                // 关键：等全部分段协程结束后再终止 flusher（此前 launch 立即返回导致 flusher 只跑一轮即退出）
                segJobs.forEach { it.join() }
                // 2026-12-05 修复（A3 回归）：join() 只等待、不重抛子协程异常。
                // 分段协程可能因「暂停」或「段内重试耗尽」提前退出，此时不能当成「全部分段完成」。
                // 用**实际进度**判断，而不是依赖异常能否穿过 join()：
                //   - 有暂停信号 → PAUSE_REQUESTED（交给 doWork 落 PAUSED）
                //   - 没暂停但没下满 → 抛 IOException 走失败重试（不再把残文件标成 COMPLETED）
                if (isPauseRequested) throw IOException("PAUSE_REQUESTED")
                val downloadedSoFar = downloadedSum.get()
                if (downloadedSoFar < total) {
                    throw IOException("分段未完成（$downloadedSoFar/$total），放弃本轮")
                }
                allDone.set(true)
            }

            // 全部分段完成
            dao.getById(task.id)?.let { latest ->
                dao.update(
                    latest.copy(
                        status = DownloadEntity.STATUS_COMPLETED,
                        downloadedBytes = total,
                        totalSize = total,
                        segmentState = "",
                        supportResume = true
                    )
                )
            }
            liveStatus[task.id] = DownloadEntity.STATUS_COMPLETED
            liveProgress[task.id] = total to total
            com.example.calm.core.LogStore.log(
                applicationContext, "下载",
                "完成：${task.fileName}（${segCount} 连接${if (urls.size > 1) " · ${urls.size} 镜像" else ""}）"
            )
            notifyExecutor.execute { notifyProgress(task, total, total) }
        } catch (e: Exception) {
            // 暂停/失败：把最新分段进度补写进库（flusher 最多 600ms 延迟）
            withContext(kotlinx.coroutines.NonCancellable) {
                val json = synchronized(segments) { SegmentCodec.encode(segments) }
                dao.getById(task.id)?.let { latest ->
                    if (latest.status == DownloadEntity.STATUS_DOWNLOADING) {
                        dao.update(latest.copy(downloadedBytes = downloadedSum.get(), segmentState = json))
                    }
                }
            }
            throw e
        }
    }

    /** 单个分段下载：Range 精确到段尾，失败按尝试次数轮换镜像 + 指数退避 */
    private suspend fun downloadSegmentToFile(
        task: DownloadEntity,
        seg: Segment,
        urls: List<String>,
        cookieHeader: String?,
        refererHeader: String?,
        onChunk: (Int) -> Unit
    ) = withRetry(maxAttempts = 20, label = "分段重试") { attempt ->
        // 镜像轮换：段号 + 尝试次数 → 负载均摊到各镜像，坏镜像自动跳过
        val url = urls[((seg.index + attempt - 1).mod(urls.size))]
        val rangeStart = seg.start + seg.done
        if (rangeStart > seg.end) return@withRetry // 本段已完成
        client.newCall(
            buildRequest(url, cookieHeader, refererHeader, "Range" to "bytes=$rangeStart-${seg.end}")
        ).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            if (isHtmlResponse(resp)) throw IOException("链接返回网页（已过期或需登录）")
            val body = resp.body ?: throw IOException("空响应体")
            java.io.RandomAccessFile(File(task.localPath), "rw").use { raf ->
                raf.seek(rangeStart)
                body.byteStream().use { ins ->
                    readInto(raf, ins) { n ->
                        seg.done += n
                        onChunk(n)
                    }
                }
            }
        }
        if (seg.done >= seg.end - seg.start + 1) return@withRetry
        throw IOException("连接提前中断") // 服务器断流：走重试续传
    }

    // ================= 单流直链下载（小文件 / 不支持 Range 的回退路径） =================

    /**
     * 统一重试骨架：指数退避 1s→16s，超过 [maxAttempts] 抛出带上下文的异常。
     *
     * 原先三处（分段 20 次 / 单流 10 次 / 子流 10 次）各自实现同一段 while+catch+delay，
     * 除上限数字与标签外逐字相同（2026-12-04 Code Review 方案 G）。
     * [block] 收到「第几次尝试」（从 1 开始），分段下载用它做镜像轮换。
     */
    private suspend fun withRetry(
        maxAttempts: Int,
        label: String,
        block: suspend (attempt: Int) -> Unit
    ) {
        var attempt = 0
        while (true) {
            attempt++
            if (isPauseRequested) throw IOException("PAUSE_REQUESTED")
            try {
                block(attempt)
                return
            } catch (e: IOException) {
                if (isPauseRequested || e.message == "PAUSE_REQUESTED") throw e
                if (attempt >= maxAttempts) throw IOException("$label $maxAttempts 次后仍失败", e)
                delay(((1L shl (attempt - 1)) * 1000L).coerceAtMost(16_000L))
            }
        }
    }

    private suspend fun downloadSingleStream(task: DownloadEntity, url: String, cookieHeader: String?, refererHeader: String? = null) {
        val outFile = File(task.localPath)
        var downloaded = 0L
        if (outFile.exists() && outFile.length() > 0L) {
            downloaded = outFile.length() // 以磁盘为准续传
        } else {
            outFile.delete()
            outFile.createNewFile()
        }

        withRetry(maxAttempts = 10, label = "网络重试") {
            val request = buildRequest(url, cookieHeader, refererHeader, "Range" to "bytes=$downloaded-")
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                if (isHtmlResponse(resp)) throw IOException("链接返回网页（已过期或需登录）")
                val resumeAccepted = resp.code == 206 && downloaded > 0
                if (!resumeAccepted) {
                    downloaded = 0 // 服务器不支持续传，从头下载
                }
                val body = resp.body ?: throw IOException("空响应体")
                val contentLength = body.contentLength()
                val total = if (contentLength > 0) contentLength + downloaded else -1L
                val supports = resumeAccepted || resp.header("Accept-Ranges")?.contains("bytes") == true

                var lastDbTime = System.currentTimeMillis()
                var lastBytes = downloaded
                withContext(Dispatchers.IO) {
                    FileOutputStream(outFile, resumeAccepted).use { out ->
                        body.byteStream().use { ins ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                // 读循环内的暂停判断：数据块按 64KB 粒度检查，暂停能在一秒内生效
                                if (isPauseRequested) throw IOException("PAUSE_REQUESTED")
                                val n = ins.read(buf)
                                if (n == -1) break
                                out.write(buf, 0, n)
                                downloaded += n
                                DownloadSpeedLimit.onBytes(n)

                                val now = System.currentTimeMillis()
                                if (now - lastDbTime >= 600) {
                                    val speed = ((downloaded - lastBytes) * 1000 / (now - lastDbTime + 1)).coerceAtLeast(0)
                                    speedMap[task.id] = speed
                                    lastDbTime = now
                                    lastBytes = downloaded
                                    liveProgress[task.id] = downloaded to total
                                    // 用最新实体写入，避免覆盖并发状态变更（如暂停）
                                    dao.getById(task.id)?.let { latest ->
                                        if (latest.status == DownloadEntity.STATUS_DOWNLOADING) {
                                            dao.update(
                                                latest.copy(
                                                    downloadedBytes = downloaded,
                                                    totalSize = total,
                                                    supportResume = supports
                                                )
                                            )
                                        }
                                    }
                                    notifyProgress(task, downloaded, total)
                                }
                            }
                        }
                    }
                }
                // 下载完成
                dao.getById(task.id)?.let { latest ->
                    dao.update(
                        latest.copy(
                            status = DownloadEntity.STATUS_COMPLETED,
                            downloadedBytes = downloaded,
                            totalSize = if (total > 0) total else outFile.length(),
                            supportResume = supports
                        )
                    )
                }
                liveStatus[task.id] = DownloadEntity.STATUS_COMPLETED
                liveProgress[task.id] = downloaded to (if (total > 0) total else outFile.length())
                com.example.calm.core.LogStore.log(
                    applicationContext, "下载",
                    "完成：${task.fileName.ifBlank { task.url }}"
                )
                notifyExecutor.execute { notifyProgress(task, downloaded, downloaded) }
                return@withRetry
            }
        }
    }

    // ================= YouTube 双流下载合并（视频+音频 → mp4parser 合成） =================
    private suspend fun downloadYtMerge(task: DownloadEntity) {
        val outFile = File(task.localPath)
        // 子流放应用 cache 目录：合并完成后即使句柄未释放也能删除
        val videoFile = java.io.File(applicationContext.cacheDir, "ytmerge_${task.id}.v.tmp")
        val audioFile = java.io.File(applicationContext.cacheDir, "ytmerge_${task.id}.a.tmp")

        // 音频元数据（segmentState 复用：{"aUrl":"...","aSize":123}）
        var audioUrl = ""
        var audioSize = 0L
        runCatching {
            val meta = org.json.JSONObject(
                if (task.segmentState.isBlank()) "{}" else task.segmentState
            )
            audioUrl = meta.optString("aUrl")
            audioSize = meta.optLong("aSize", 0L)
        }
        if (audioUrl.isBlank()) throw IOException("音频流地址缺失")

        val videoSize = if (task.totalSize > audioSize) task.totalSize - audioSize else 0L
        val vWeight = if (audioSize > 0) 0.9 else 1.0

        fun reportProgress(vDone: Long, aDone: Long) {
            // 只刷内存实时进度（UI 每秒重组读取）；Room 落库在阶段边界做
            val dl = vDone + aDone
            liveProgress[task.id] = dl to task.totalSize
            notifyProgress(task, dl, task.totalSize)
        }
        suspend fun persistPhase(dl: Long) {
            dao.getById(task.id)?.let { latest ->
                if (latest.status == DownloadEntity.STATUS_DOWNLOADING) {
                    dao.update(latest.copy(downloadedBytes = dl, totalSize = task.totalSize))
                }
            }
        }

        // 1) 视频流（占 90% 权重）
        downloadSingleFileTo(videoFile, task.url, task.cookie) { done ->
            if (videoSize > 0) reportProgress((done / vWeight).toLong(), 0L)
        }
        persistPhase(videoSize)
        // 2) 音频流
        downloadSingleFileTo(audioFile, audioUrl, task.cookie) { done ->
            if (videoSize > 0) reportProgress(videoSize, done)
        }
        persistPhase(videoSize + audioSize)

        // 3) mp4parser 合并（视频轨 + 音频轨 → 完整 mp4）
        withContext(Dispatchers.IO) {
            val videoMovie: com.googlecode.mp4parser.authoring.Movie =
                com.googlecode.mp4parser.authoring.container.mp4.MovieCreator.build(videoFile.absolutePath)
            val audioMovie: com.googlecode.mp4parser.authoring.Movie =
                com.googlecode.mp4parser.authoring.container.mp4.MovieCreator.build(audioFile.absolutePath)
            val merged = com.googlecode.mp4parser.authoring.Movie()
            val vTrack = videoMovie.tracks.firstOrNull { it.handler == "vide" }
                ?: throw IOException("视频流缺少视频轨")
            val aTrack = audioMovie.tracks.firstOrNull { it.handler == "soun" }
                ?: throw IOException("音频流缺少音频轨")
            merged.addTrack(vTrack)
            merged.addTrack(aTrack)
            val container: com.coremedia.iso.boxes.Container =
                com.googlecode.mp4parser.authoring.builder.DefaultMp4Builder().build(merged)
            java.io.FileOutputStream(outFile).use { fos ->
                container.writeContainer(fos.channel)
            }
            // 关闭轨道持有的文件句柄，否则 tmp 文件删除失败
            runCatching { merged.tracks.forEach { it.close() } }
        }
        runCatching { videoFile.delete(); audioFile.delete() }

        dao.getById(task.id)?.let { latest ->
            dao.update(
                latest.copy(
                    status = DownloadEntity.STATUS_COMPLETED,
                    downloadedBytes = outFile.length(),
                    totalSize = outFile.length(),
                    segmentState = "",
                    supportResume = false
                )
            )
        }
        liveStatus[task.id] = DownloadEntity.STATUS_COMPLETED
        com.example.calm.core.LogStore.log(
            applicationContext, "下载",
            "完成：${task.fileName}（YouTube 双流合并）"
        )
        notifyExecutor.execute { notifyDone(task) }
    }

    /** 单文件直下（YouTube 合并子流用；无断点续传，重下即可） */
    private suspend fun downloadSingleFileTo(
        outFile: File,
        url: String,
        cookie: String?,
        onProgress: (Long) -> Unit
    ) {
        var done = 0L
        outFile.parentFile?.mkdirs()
        withRetry(maxAttempts = 10, label = "子流重试") {
            client.newCall(
                buildRequest(url, cookie, null, "Range" to "bytes=$done-")
            ).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("空响应体")
                java.io.RandomAccessFile(outFile, "rw").use { raf ->
                    raf.seek(done)
                    body.byteStream().use { ins ->
                        readInto(raf, ins) { n ->
                            done += n
                            onProgress(done)
                        }
                    }
                }
            }
        }
    }

    // ================= m3u8 视频流下载 =================
    private suspend fun downloadM3u8(task: DownloadEntity) {
        val outFile = File(task.localPath)
        var lastDbTime = 0L
        M3u8Downloader(client, task.cookie).downloadTo(
            playlistUrl = task.url,
            outFile = outFile,
            onProgress = { doneSegs, totalSegs, _ ->
                val now = System.currentTimeMillis()
                if (now - lastDbTime >= 600) {
                    lastDbTime = now
                    dao.getById(task.id)?.let { latest ->
                        if (latest.status == DownloadEntity.STATUS_DOWNLOADING) {
                            dao.update(
                                latest.copy(downloadedBytes = doneSegs.toLong(), totalSize = totalSegs.toLong())
                            )
                        }
                    }
                    liveProgress[task.id] = doneSegs.toLong() to totalSegs.toLong()
                    notifyProgress(task, doneSegs.toLong(), totalSegs.toLong())
                }
            },
            isStopped = { isPauseRequested }
        )
        // 完成后统一写入实际文件大小。
        // 2026-12-05 MuMu 回归修正：原来只写 DB、不更新 liveProgress/liveStatus，
        // 下载中心用 worker 内存表覆盖 Room 值，于是合并完成后仍显示「0B/0B · 下载中」。
        val finalSize = outFile.length()
        dao.getById(task.id)?.let { latest ->
            dao.update(
                latest.copy(
                    status = DownloadEntity.STATUS_COMPLETED,
                    downloadedBytes = finalSize,
                    totalSize = finalSize
                )
            )
        }
        liveStatus[task.id] = DownloadEntity.STATUS_COMPLETED
        liveProgress[task.id] = finalSize to finalSize
    }

    // ================= 前台通知 =================
    private fun createForegroundInfo(fileName: String, progressPercent: Int): ForegroundInfo {
        val notification = buildNotification(fileName, progressPercent, null)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIF_ID, notification)
        }
    }

    /**
     * 通知闸门：系统层面关闭了通知，或 Android 13+ 未授予 POST_NOTIFICATIONS 时不发通知。
     *
     * 合并前 notifyProgress 与 notifyDone 各自逐字写了这 5 行（2026-12-04 Code Review 问题 6）。
     */
    private fun canNotify(): Boolean {
        if (!NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return false
        return true
    }

    /**
     * 通知点击 → 回到应用。原先 notifyDone 与 buildNotification 各构造一次完全相同的
     * Intent + PendingIntent（同一 requestCode 0、同一 flags），这里复用同一个实例。
     */
    private val contentIntent: PendingIntent by lazy {
        val launchIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        PendingIntent.getActivity(
            applicationContext, 0, launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    // Lint 无法识别 canNotify() 里的间接权限检查（它已检查 POST_NOTIFICATIONS 和 areNotificationsEnabled），
    // 且整个 notify 调用包在 try/catch 内，不会因权限问题崩溃。故显式抑制。
    @SuppressLint("MissingPermission")
    private fun notifyProgress(task: DownloadEntity, current: Long, total: Long) {
        if (!canNotify()) return
        val percent = if (total > 0) (current * 100 / total).toInt().coerceIn(0, 100) else 0
        val text = if (task.isM3u8 && total > 1) "切片 $current/$total" else task.fileName
        try {
            // 每任务独立通知 id：多任务并发下载时进度互不覆盖
            NotificationManagerCompat.from(applicationContext)
                .notify((task.id % 100000 + 1000).toInt(), buildNotification(text, percent, current))
        } catch (_: Throwable) {
        }
    }

    /** 下载完成通知（独立 id，点击跳转应用） */
    @SuppressLint("MissingPermission")  // 同上：canNotify() 已检查权限，外层有 try/catch
    private fun notifyDone(task: DownloadEntity) {
        if (!canNotify()) return
        try {
            val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("下载完成")
                .setContentText(task.fileName)
                .setAutoCancel(true)
                .setContentIntent(contentIntent)
                .build()
            NotificationManagerCompat.from(applicationContext)
                .notify((task.id % 100000 + 3000).toInt(), notification)
        } catch (_: Throwable) {
        }
    }

    private fun buildNotification(title: String, percent: Int, current: Long?): android.app.Notification =
        NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Calm 下载")
            .setContentText(title)
            .setProgress(100, percent, percent == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .build()

    /**
     * 返回网页 = 链接过期/需登录（CDN 直链失效时常见：状态码正常但响应体是 HTML 登录页）。
     * 原先 3 处各自写一遍「取 Content-Type → substringBefore(';') → trim → lowercase → startsWith(text/html)」。
     */
    private fun isHtmlResponse(resp: okhttp3.Response): Boolean =
        (resp.header("Content-Type") ?: "").substringBefore(';').trim().lowercase()
            .startsWith("text/html")

    override suspend fun getForegroundInfo(): ForegroundInfo =
        createForegroundInfo("下载任务进行中", 0)

    /**
     * 从 [ins] 读数据写入 [raf]（调用方已 seek 到起点）。
     *
     * 合并自 `downloadSegmentToFile` 与 `downloadSingleFileTo` 里两段几乎相同的 256KB 读循环
     * （原实现的停滞检测写法不同但语义等价）。
     *
     * 顺序契约（**不可调整**）：先写文件，再交给 [onBytes] 累加"已完成字节数"。
     * 重试续传依赖这个计数器，如果回调放到写之前，续传会重复写入导致文件损坏。
     *
     * @param onBytes 每块写入后的回调，参数为本块字节数；限速也在这里统一处理
     */
    private fun readInto(
        raf: java.io.RandomAccessFile,
        ins: java.io.InputStream,
        bufferSize: Int = 256 * 1024,
        onBytes: (Int) -> Unit
    ) {
        val buf = ByteArray(bufferSize)
        var windowStart = System.currentTimeMillis()
        var windowBytes = 0L
        while (true) {
            if (isPauseRequested) throw IOException("PAUSE_REQUESTED")
            val n = ins.read(buf)
            if (n == -1) break
            raf.write(buf, 0, n)
            onBytes(n)
            DownloadSpeedLimit.onBytes(n)
            // lowest-speed-limit 等价：15 秒窗口增量 <10KB 判定连接停滞，
            // 掐断后走重试 + 镜像轮换，不让慢连接拖住整个任务
            windowBytes += n
            val now = System.currentTimeMillis()
            if (now - windowStart >= 15_000) {
                if (windowBytes < 10 * 1024) {
                    throw IOException("连接停滞（${windowBytes}B/15s），换源重试")
                }
                windowStart = now
                windowBytes = 0
            }
        }
    }
}
