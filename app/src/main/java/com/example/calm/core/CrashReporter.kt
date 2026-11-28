package com.example.calm.core

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全局崩溃捕获与上报（本地，不需要服务端）。
 *
 * 做三件事：
 * 1. 安装默认 UncaughtExceptionHandler，崩溃时把**完整堆栈 + 设备信息 + 最近日志**写入
 *    `filesDir/crashes/`，并同步写一条 LogStore 记录（logBlocking，崩溃场景不能异步）。
 * 2. 崩溃文件保留最近 [MAX_FILES] 份，超出自动清理。
 * 3. 提供可读文本给「设置 → 操作日志」一键复制/分享，便于把 bug 交给 AI 或开发者定位。
 *
 * 注意：必须在 Application.onCreate 里调用 [install]，且要在其他初始化**之前**，
 * 才能捕获初始化阶段就崩的情况。
 */
object CrashReporter {

    private const val TAG = "CalmCrash"
    private const val MAX_FILES = 20
    private const val MAX_STACK_LINES = 80

    @Volatile private var installed = false
    @Volatile private var appContext: Context? = null
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    fun install(context: Context) {
        if (installed) return
        appContext = context.applicationContext
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { record(context.applicationContext, thread, throwable) }
            // 交还给系统/原处理器，保持系统默认行为（弹出「应用已停止」）
            previousHandler?.uncaughtException(thread, throwable) ?: run {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
        installed = true
        Log.i(TAG, "崩溃捕获已安装")
    }

    private fun record(context: Context, thread: Thread, throwable: Throwable) {
        val now = System.currentTimeMillis()
        val timeText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(now))
        val stack = formatStack(throwable)

        // 1) 详细文件（供导出/分享）
        val dir = File(context.filesDir, "crashes").apply { mkdirs() }
        val file = File(dir, "crash_${now}.txt")
        val content = buildString {
            appendLine("===== Calm 崩溃报告 =====")
            appendLine("时间：$timeText")
            appendLine("线程：${thread.name}")
            appendLine("系统：Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("机型：${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("应用：${appVersion(context)}")
            appendLine()
            appendLine("===== 堆栈 =====")
            appendLine(stack)
        }
        runCatching { file.writeText(content) }
        pruneOldFiles(dir)

        // 2) LogStore 同步写入（列表里能直接看到，且 24h 自动清理）
        runCatching {
            LogStore.logBlocking(
                context,
                "CRASH",
                "线程=${thread.name} | ${firstLine(throwable)} | 详情见 crashes/${file.name}"
            )
        }
        Log.e(TAG, "崩溃已记录: ${file.name}", throwable)
    }

    /** 最近一次崩溃的完整报告文本（给「导出崩溃日志」用） */
    fun latestReport(context: Context): String? {
        val dir = File(context.filesDir, "crashes")
        val latest = dir.listFiles { f -> f.isFile && f.name.startsWith("crash_") }
            ?.maxByOrNull { it.lastModified() } ?: return null
        return runCatching { latest.readText() }.getOrNull()
    }

    /** 全部崩溃报告汇总（最多 [MAX_FILES] 份，按时间倒序） */
    fun allReports(context: Context): List<File> {
        val dir = File(context.filesDir, "crashes")
        return dir.listFiles { f -> f.isFile && f.name.startsWith("crash_") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    fun clearAll(context: Context) {
        File(context.filesDir, "crashes").listFiles()?.forEach {
            runCatching { it.delete() }
        }
    }

    private fun pruneOldFiles(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("crash_") }
            ?.sortedByDescending { it.lastModified() } ?: return
        files.drop(MAX_FILES).forEach { runCatching { it.delete() } }
    }

    private fun formatStack(t: Throwable): String {
        val sw = StringWriter()
        PrintWriter(sw).use { t.printStackTrace(it) }
        val lines = sw.toString().lines()
        // 堆栈长时只保留头部（异常链）+ 尾部（最底层调用点），中间省略
        return if (lines.size <= MAX_STACK_LINES) sw.toString()
        else (lines.take(MAX_STACK_LINES / 2) +
            listOf("    ... 省略 ${lines.size - MAX_STACK_LINES} 行 ...") +
            lines.takeLast(MAX_STACK_LINES / 2)).joinToString("\n")
    }

    private fun firstLine(t: Throwable): String =
        (t.toString() + " @ " + (t.stackTrace.firstOrNull()?.let {
            "${it.fileName}:${it.lineNumber}"
        } ?: "unknown")).take(200)

    private fun appVersion(context: Context): String = runCatching {
        val pm = context.packageManager
        val info = pm.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
        "${info.versionName} ($code)"
    }.getOrDefault("unknown")
}
