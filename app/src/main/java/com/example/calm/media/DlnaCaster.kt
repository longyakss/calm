package com.example.calm.media

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.Executors

/** DLNA 渲染设备（功能清单 #8） */
data class DlnaDevice(val friendlyName: String, val controlUrl: String, val avtUrl: String? = null)

/**
 * 极简 DLNA 投屏（功能清单 #8）：
 * 1. SSDP M-SEARCH 发现 MediaRenderer 设备（UDP 239.255.255.250:1900）
 * 2. 拉设备 description（LOCATION）解析控制 URL
 * 3. 对 AVTransport 发 SetAVTransportURI + Play（SOAP）
 * 防御性：发现 3s 超时，单个设备 description 拉取失败跳过；服务缺失返回可读错误。
 */
object DlnaCaster {

    private const val SSDP_ADDR = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val AVT_SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val RCS_SERVICE = "urn:schemas-upnp-org:service:RenderingControl:1"

    /**
     * SSDP 发现 MediaRenderer（阻塞,调用方置于 IO 线程）,最多 3 秒。
     * 需持 WiFi 多播锁,否则部分安卓机收不到组播响应。
     */
    suspend fun discover(context: android.content.Context, timeoutMs: Int = 3000): List<DlnaDevice> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, DlnaDevice>() // location 去重
        val locations = LinkedHashSet<String>()
        var socket: DatagramSocket? = null
        val wifi = context.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE)
                as? android.net.wifi.WifiManager
        val lock = wifi?.createMulticastLock("calm-dlna")?.apply { setReferenceCounted(false) }
        runCatching { lock?.acquire() }
        try {
            socket = DatagramSocket().apply { soTimeout = 500; broadcast = true }
            val msg = "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: $SSDP_ADDR:$SSDP_PORT\r\n" +
                "MAN: \"ssdp:discover\"\r\n" +
                "MX: 2\r\n" +
                "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n" +
                "\r\n"
            val data = msg.toByteArray()
            socket.send(DatagramPacket(data, data.size, InetAddress.getByName(SSDP_ADDR), SSDP_PORT))
            val buf = ByteArray(4096)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    socket.receive(pkt)
                    val resp = String(pkt.data, 0, pkt.length)
                    Regex("(?i)^location:\\s*(.+)$", RegexOption.MULTILINE).find(resp)
                        ?.groupValues?.get(1)?.trim()?.let { locations.add(it) }
                } catch (_: java.net.SocketTimeoutException) {
                    // 继续等到 deadline
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { socket?.close() }
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
        // 并发解析 description
        val pool = Executors.newFixedThreadPool(4)
        try {
            locations.map { it to pool.submit<DlnaDevice?> { fetchDevice(it) } }
                .forEach { (loc, future) ->
                    runCatching { future.get() }.getOrNull()?.let { found[loc] = it }
                }
        } finally {
            pool.shutdownNow()
        }
        found.values.toList()
    }

    /** 拉 description XML,找 AVTransport 服务控制 URL */
    private fun fetchDevice(location: String): DlnaDevice? = runCatching {
        val xml = httpGet(location) ?: return null
        val name = Regex("<friendlyName>([^<]*)</friendlyName>").find(xml)
            ?.groupValues?.get(1)?.trim() ?: return null
        // 找 AVTransport 服务块
        val avtBlock = Regex("<service>[\\s\\S]*?</service>").findAll(xml)
            .firstOrNull { it.value.contains("AVTransport") }?.value
            ?: return null
        fun tag(t: String, block: String) =
            Regex("<$t>([^<]*)</$t>").find(block)?.groupValues?.get(1)?.trim()
        val ctrl = tag("controlURL", avtBlock) ?: tag("controlurl", avtBlock) ?: return null
        val base = tag("URLBase", xml)
        val control = resolve(location, base, ctrl)
        DlnaDevice(name, control)
    }.getOrNull()

    private fun resolve(location: String, urlBase: String?, rel: String): String {
        if (rel.startsWith("http")) return rel
        val base = urlBase?.takeIf { it.startsWith("http") } ?: location
        return runCatching { URI(base).resolve(rel).toString() }.getOrDefault(base.trimEnd('/') + "/" + rel)
    }

    private fun httpGet(url: String): String? = runCatching {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 4000
        conn.readTimeout = 6000
        conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
    }.getOrNull()

    /** 投屏:设置媒体地址并播放。返回 null 成功,否则错误信息 */
    suspend fun cast(device: DlnaDevice, mediaUrl: String, title: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                soap(device.controlUrl, "SetAVTransportURI", AVT_SERVICE,
                    "<InstanceID>0</InstanceID>" +
                        "<CurrentURI>${escapeXml(mediaUrl)}</CurrentURI>" +
                        "<CurrentURIMetaData></CurrentURIMetaData>")
                soap(device.controlUrl, "Play", AVT_SERVICE,
                    "<InstanceID>0</InstanceID><Speed>1</Speed>")
                null
            }.getOrElse { "投屏失败:" + (it.message ?: it.javaClass.simpleName) }
        }

    /** 停止投屏 */
    suspend fun stop(device: DlnaDevice) {
        withContext(Dispatchers.IO) {
            runCatching {
                soap(device.controlUrl, "Stop", AVT_SERVICE, "<InstanceID>0</InstanceID>")
            }
        }
    }

    private fun soap(controlUrl: String, action: String, service: String, args: String): String {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:$action xmlns:u=\"$service\">$args</u:$action></s:Body></s:Envelope>"
        val conn = URI(controlUrl).toURL().openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 5000
        conn.readTimeout = 8000
        conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        conn.setRequestProperty("SOAPACTION", "\"$service#$action\"")
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
        if (code !in 200..299) throw IllegalStateException("HTTP $code ${text.take(120)}")
        return text
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;")
}
