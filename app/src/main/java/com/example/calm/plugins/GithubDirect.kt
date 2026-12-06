package com.example.calm.plugins

import android.content.Context
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import okhttp3.Dns
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * GitHub 免镜像直连加速（复刻旧版 BR-028 增强版）：
 * 本地回环 HTTP 代理（CONNECT 透明隧道）+ DNS 纠偏（优选 IP）+ WebView ProxyController 接管。
 *
 * 安全取舍与旧版一致：不做 MITM 证书解密——透明隧道下 TLS 端到端保留，
 * 登录 / Cookie / 2FA / OAuth 天然可用；非 GitHub 域名同样走隧道直连，零改写。
 */

/** GitHub 优选 IP 池（公开维护值）。 */
object GithubIpPool {
    val map: Map<String, List<String>> = mapOf(
        "github.com" to listOf("140.82.112.3", "140.82.113.4", "140.82.114.3", "20.205.243.166"),
        "api.github.com" to listOf("140.82.112.5", "140.82.113.6", "20.205.243.168"),
        "codeload.github.com" to listOf("140.82.112.9", "140.82.113.10", "20.205.243.164"),
        "raw.githubusercontent.com" to listOf("185.199.108.133", "185.199.109.133", "185.199.110.133", "185.199.111.133"),
        "objects.githubusercontent.com" to listOf("185.199.108.133", "185.199.109.133", "185.199.110.133", "185.199.111.133"),
        "release-assets.githubusercontent.com" to listOf("185.199.108.133", "185.199.109.133", "185.199.110.133"),
        "avatars.githubusercontent.com" to listOf("185.199.108.133", "185.199.109.133"),
        "assets-cdn.github.com" to listOf("185.199.108.153", "185.199.109.153", "185.199.110.153", "185.199.111.153"),
        "github.githubassets.com" to listOf("185.199.108.153", "185.199.109.154", "185.199.110.153"),
        "gist.githubusercontent.com" to listOf("185.199.108.133", "185.199.109.133"),
    )

    private const val USERCONTENT_IP = "185.199.108.133"

    fun ipsFor(host: String): List<String>? {
        map[host]?.let { return it }
        if (host.endsWith(".githubusercontent.com") || host.endsWith(".githubassets.com")) {
            return listOf(USERCONTENT_IP)
        }
        return null
    }
}

/**
 * GitHub DNS 纠偏：GitHub 域名用优选 IP（InetAddress 携带原 hostname，TLS SNI/证书校验不受影响），
 * 其余域名走系统 DNS。挂载到 NetworkClient.okHttpClient 全局生效。
 */
class GithubDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val ips = GithubIpPool.ipsFor(hostname)
        if (!ips.isNullOrEmpty()) {
            val resolved = ips.mapNotNull { ip ->
                runCatching {
                    InetAddress.getByAddress(hostname, InetAddress.getByName(ip).address)
                }.getOrNull()
            }
            if (resolved.isNotEmpty()) return resolved
        }
        return try {
            Dns.SYSTEM.lookup(hostname)
        } catch (_: Exception) {
            listOf(InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0)))
        }
    }
}

/**
 * 本地回环代理：仅监听 127.0.0.1。
 * CONNECT → DNS 纠偏后与远端建连，字节透传（TLS 不解密）；
 * absolute-form HTTP → 转为 origin-form 转发（WebView 基本只用 CONNECT/HTTPS，此路径兜底）。
 */
class GithubProxyServer(private val dns: Dns) {

    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    val port: Int get() = serverSocket?.localPort ?: -1
    val isRunning: Boolean get() = running

    fun start() {
        if (running) return
        val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        running = true
        thread(name = "calm-gh-proxy", isDaemon = true) {
            while (running) {
                try {
                    val client = ss.accept()
                    thread(isDaemon = true) { runCatching { handle(client) } }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun connectRemote(host: String, port: Int): Socket {
        val addr = try {
            dns.lookup(host).first()
        } catch (_: Exception) {
            InetAddress.getByName(host)
        }
        return Socket().apply {
            tcpNoDelay = true
            connect(InetSocketAddress(addr, port), 10_000)
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = 15_000
        val input = BufferedInputStream(client.getInputStream())
        val out = client.getOutputStream()

        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 3) return

        if (parts[0] == "CONNECT") {
            val host = parts[1].substringBefore(':')
            val port = parts[1].substringAfter(':', "443").toIntOrNull() ?: 443
            val remote = connectRemote(host, port)
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            out.flush()
            client.soTimeout = 0
            pump(client, remote)
        } else {
            // absolute-form → origin-form
            val afterScheme = parts[1].substringAfter("://", "")
            if (afterScheme.isEmpty()) return
            val authority = afterScheme.substringBefore('/')
            val pathAndQuery = afterScheme.substringAfter('/', "")
            val host = authority.substringBefore(':')
            val port = when {
                parts[1].startsWith("https") -> 443
                else -> authority.substringAfter(':', "80").toIntOrNull() ?: 80
            }
            val headers = StringBuilder()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                headers.append(line).append("\r\n")
            }
            val remote = connectRemote(host, port)
            remote.getOutputStream().apply {
                write("${parts[0]} /$pathAndQuery ${parts[2]}\r\n".toByteArray())
                write(headers.toString().toByteArray())
                write("\r\n".toByteArray())
                flush()
            }
            client.soTimeout = 0
            pump(client, remote)
        }
    }

    private fun pump(a: Socket, b: Socket) {
        val t = thread(isDaemon = true) {
            runCatching { a.getInputStream().copyTo(b.getOutputStream()) }
            runCatching { b.close() }
            runCatching { a.close() }
        }
        runCatching { b.getInputStream().copyTo(a.getOutputStream()) }
        runCatching { b.close() }
        runCatching { a.close() }
        runCatching { t.join(500) }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trim()
            if (c != '\r'.code) sb.append(c.toChar())
            if (sb.length > 16 * 1024) return null
        }
    }
}

/**
 * 直连加速总管（复刻旧版 GithubProxyManager，去 Hilt 改 object）：
 * 开关/镜像模板持久化、代理生命周期、WebView 接管/还原。
 */
object GithubProxyManager {

    private const val SP = "calm_github_prefs"
    private var sp: android.content.SharedPreferences? = null
    private var appContext: Context? = null

    private var server: GithubProxyServer? = null

    val prefEnabled: Boolean get() = sp?.getBoolean("ghDirect", false) ?: false
    val isRunning: Boolean get() = server?.isRunning == true
    val port: Int get() = server?.port ?: -1

    /** 镜像改写开关与模板（同步进 NetworkClient，旧版方式二） */
    var mirrorEnabled: Boolean
        get() = sp?.getBoolean("ghMirrorEnabled", false) ?: false
        set(v) {
            sp?.edit()?.putBoolean("ghMirrorEnabled", v)?.apply()
            appContext?.let { NetworkClientSync.push(effectiveMirrorTemplate(it)) }
        }

    /** 用户手填镜像模板（空 = 未设置，交给远程配置/内置默认）。 */
    var mirrorTemplate: String
        get() = sp?.getString("ghMirrorTemplate", "") ?: ""
        set(v) {
            sp?.edit()?.putString("ghMirrorTemplate", v.trim())?.apply()
            appContext?.let { NetworkClientSync.push(effectiveMirrorTemplate(it)) }
        }

    /**
     * 生效镜像模板：用户手填 > 远程配置首镜像 > 内置。读取时需要一个 Context 才能查到
     * 远程配置，这里由调用方显式传入（对象持 sp 不可靠地拿 Context）。
     */
    fun effectiveMirrorTemplate(context: android.content.Context): String {
        val user = mirrorTemplate.trim().trimEnd('/')
        if (user.isNotBlank()) return "$user/"
        val remote = com.example.calm.core.RemoteConfig.current(context).githubMirrors
            .firstOrNull { it.isNotBlank() }?.trim()?.trimEnd('/')
        if (!remote.isNullOrBlank()) return "$remote/"
        return "https://ghfast.top/"
    }

    /** 在 Application/Activity 创建期调用（幂等），并恢复上次开启的直连代理 */
    fun init(context: Context) {
        if (sp != null) return
        sp = context.getSharedPreferences(SP, Context.MODE_PRIVATE)
        appContext = context.applicationContext
        NetworkClientSync.push(effectiveMirrorTemplate(context))
        restoreOnStartup()
    }

    /** 开启：启动本地代理 + WebView 全局接管（非 GitHub 域名隧道透传，零改写） */
    fun enable(): Boolean {
        val prefs = sp ?: return false
        return runCatching {
            if (server?.isRunning != true) {
                server = GithubProxyServer(GithubDns()).also { it.start() }
            }
            applyWebViewProxy(port)
            prefs.edit().putBoolean("ghDirect", true).apply()
            true
        }.getOrElse {
            disable()
            false
        }
    }

    /** 关闭：还原 WebView 直连 + 停止代理 */
    fun disable() {
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                ProxyController.getInstance().clearProxyOverride(
                    Executors.newSingleThreadExecutor(), Runnable { }
                )
            }
        }
        server?.stop()
        server = null
        sp?.edit()?.putBoolean("ghDirect", false)?.apply()
    }

    private fun applyWebViewProxy(port: Int) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
        val config = ProxyConfig.Builder()
            .addProxyRule("127.0.0.1:$port")
            .addBypassRule("<-loopback>")
            .build()
        ProxyController.getInstance().setProxyOverride(
            config,
            Executors.newSingleThreadExecutor(),
            Runnable { },
        )
    }

    /** App 启动时恢复上次开启状态（setProxyOverride 不跨进程存活） */
    private fun restoreOnStartup(): Boolean {
        if (!prefEnabled) return false
        return enable()
    }
}

/** 把持久化的镜像设置同步进 NetworkClient（避免循环依赖用延迟桥接） */
private object NetworkClientSync {
    fun push(effectivePrefix: String) {
        com.example.calm.NetworkClient.enableGithubAccelerate = GithubProxyManager.mirrorEnabled
        com.example.calm.NetworkClient.githubMirrorPrefix = effectivePrefix
    }
}
