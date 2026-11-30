package com.example.calm.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import android.webkit.WebView
import com.example.calm.browser.BrowserTabManager

/**
 * Debug 期 WebView 可观测性桥（功能痛点 P5：WebView 内 DOM 对 uiautomator 不可见）。
 *
 * 原理：把 BrowserTabManager 通过一个进程级静态持有器暴露给 BroadcastReceiver，
 * 测试脚本用 `adb shell am broadcast -a com.example.calm.DEBUG_JS --es js "..."` 触发，
 * 对当前标签页 WebView 执行任意 JS，结果写入 logcat 的 `CalmDebug` tag，脚本 grep 即可断言。
 *
 * 用法（Git Bash / cmd）：
 *   adb shell am broadcast -a com.example.calm.DEBUG_JS --es js "document.body.innerText.length"
 *   adb logcat -d -s CalmDebug
 *
 * 门控：整个 Receiver 仅在 BuildConfig.DEBUG 生效，release 包完全不注册、不持有引用。
 * 安全性：只接受显式包名广播；结果长度截断 4KB；JS 由测试者本人发起（本地调试用途）。
 */
object WebDebugBridge {

    private const val TAG = "CalmDebug"
    private const val ACTION = "com.example.calm.DEBUG_JS"

    @Volatile
    private var manager: BrowserTabManager? = null

    /** 由 CalmBrowserShell 每次重组登记当前 manager（进程内单 Activity，无泄漏风险） */
    fun register(m: BrowserTabManager) {
        manager = m
    }

    /** onCreate 调用一次，注册 Receiver（仅 debug） */
    fun install(context: Context) {
        if (!com.example.calm.BuildConfig.DEBUG) return
        runCatching {
            // RECEIVER_EXPORTED 是 API 33 常量，minSdk 26 不能直接引用；按 SDK 分支注册
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, IntentFilter(ACTION), Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, IntentFilter(ACTION))
            }
            Log.i(TAG, "WebDebugBridge 已启用（debug 构建）")
        }.onFailure { Log.w(TAG, "WebDebugBridge 注册失败：${it.message}") }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION) return
            val js = intent.getStringExtra("js")?.take(4000) ?: return
            val wv = manager?.currentTab()?.webView
            if (wv == null) {
                Log.w(TAG, "NoWebView js=$js")
                return
            }
            executeJsOnMainThread(wv, js)
        }
    }

    /** evaluateJavascript 必须主线程，Receiver 回调在任意线程，post 到主线程再执行 */
    private fun executeJsOnMainThread(wv: WebView, js: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching {
                wv.evaluateJavascript(js) { result ->
                    val r = result?.trim()?.trim('"') ?: "null"
                    Log.i(TAG, "result=$r")
                }
            }.onFailure { Log.e(TAG, "JSException=${it.message}") }
        }
    }
}
