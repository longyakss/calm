package com.example.calm

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.util.concurrent.TimeUnit

object NetworkClient {

    // 用户可自定义的 GitHub 加速镜像前缀（留空则不加速）
    var githubMirrorPrefix: String = "https://ghproxy.net"
    var enableGithubAccelerate: Boolean = true

    /**
     * 网址转换器：自动重写 GitHub 链接实现加速
     */
    fun rewriteUrl(originalUrl: String): String {
        if (!enableGithubAccelerate || githubMirrorPrefix.isBlank()) return originalUrl
        // 按 host 匹配：github.com + 全部 githubusercontent.com 子域（raw/gist/codeload 等）
        val host = runCatching { java.net.URI(originalUrl).host?.lowercase() }.getOrNull()
        val isGithub = host == "github.com" || host?.endsWith(".githubusercontent.com") == true
        return if (isGithub && !originalUrl.startsWith(githubMirrorPrefix)) {
            "$githubMirrorPrefix$originalUrl"
        } else {
            originalUrl
        }
    }

    // 全局抗弱网 OkHttpClient 实例
    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS) // 弱网超长连接超时
            .readTimeout(60, TimeUnit.SECONDS)    // 弱网超长读取超时
            .writeTimeout(60, TimeUnit.SECONDS)   // 弱网超长写入超时
            .retryOnConnectionFailure(true)       // 断流自动重连
            // GithubDns 内部最终会落到 Dns.SYSTEM.lookup（无超时），
            // 外面再包一层 TimedDns：DNS 服务异常时 5 秒放弃，交给 OkHttp 重试
            .dns(TimedDns(com.example.calm.plugins.GithubDns()))
            .addInterceptor(GithubMirrorInterceptor())
            .addInterceptor(com.example.calm.ImageRefererInterceptor) // 图床防盗链 Referer
            .build()
    }

    /**
     * 带超时的 DNS 包装：系统解析器（InetAddress.getByName）没有超时机制，
     * DNS 服务异常时会无限阻塞所有连接线程；这里 5 秒拿不到就抛 UnknownHostException，
     * 让 OkHttp 的重试/换源机制接管。
     */
    private class TimedDns(private val inner: okhttp3.Dns, private val timeoutMs: Long = 5_000) : okhttp3.Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> {
            val task = java.util.concurrent.FutureTask { inner.lookup(hostname) }
            Thread(task, "calm-dns-$hostname").apply { isDaemon = true; start() }
            return try {
                task.get(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (e: java.util.concurrent.TimeoutException) {
                task.cancel(true)
                throw java.net.UnknownHostException("DNS timeout: $hostname")
            }
        }
    }

    private class GithubMirrorInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val originalRequest = chain.request()
            val originalUrl = originalRequest.url.toString()
            val newUrl = rewriteUrl(originalUrl)

            return if (newUrl != originalUrl) {
                val newRequest = originalRequest.newBuilder().url(newUrl).build()
                chain.proceed(newRequest)
            } else {
                chain.proceed(originalRequest)
            }
        }
    }
}