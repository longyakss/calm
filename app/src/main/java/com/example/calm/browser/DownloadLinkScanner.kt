package com.example.calm.browser

import com.example.calm.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * 下载/媒体链接扫描器（aria2 式自动嗅探增强）：
 * - 自动扫描：页面加载完成后扫描 DOM 中「下载/download」文本链接 → HEAD 探测分类（零副作用）
 * - 深度探测：手动触发模拟点击——对无 href 的 JS 下载按钮派发 click；
 *   对 <video>/<audio> 派发合成 play 事件（只触发强制小窗钩子回传直链，不真播放、不真下载）
 */

data class DownloadCandidate(
    val url: String,
    val name: String,       // 探测到的文件名（Content-Disposition / URL 推导）
    val typeLabel: String,  // 分类角标：安装包/压缩包/视频/音频/图片/文档/链接
    val sizeText: String,   // 探测到的文件大小（未知为空）
    val source: String,     // "scan"=自动扫描 / "click"=深度探测捕获
)

object DownloadLinkScanner {

    /** 深度探测会话状态：活跃期间捕获的直链静默归入下载候选，不弹下载确认框/小窗 */
    object DeepProbeState {
        private const val TIMEOUT_MS = 20_000L

        @Volatile
        var activeTabId: Long? = null
        @Volatile
        var captured: Int = 0

        @Volatile
        private var startedAt: Long = 0

        fun start(tabId: Long) {
            activeTabId = tabId
            captured = 0
            startedAt = System.currentTimeMillis()
        }

        /** 会话是否仍有效（20 秒超时自动失效，兜底面板关闭导致的清理协程取消） */
        fun isActive(tabId: Long): Boolean {
            val id = activeTabId ?: return false
            if (id != tabId) return false
            if (System.currentTimeMillis() - startedAt > TIMEOUT_MS) {
                activeTabId = null
                return false
            }
            return true
        }

        /** 结束并返回本次捕获数；非本次会话返回 null */
        fun finish(tabId: Long): Int? =
            if (activeTabId == tabId) {
                activeTabId = null
                captured
            } else {
                null
            }
    }

    // ================= 自动扫描 JS：返回 {links:[{u,t}], buttons:[t]} =================
    // eachDoc：主文档 + 同源 iframe 一并扫描（npmmirror 等列表页用 iframe 渲染）
    val SCAN_JS: String =
        "javascript:(function(){" +
            "var seen={};var links=[];var buttons=[];" +
            "function pushLink(u,t){if(u&&u.indexOf('http')===0&&!seen[u]){seen[u]=1;links.push({u:u,t:(t||'').trim().substring(0,60)});}}" +
            "function eachDoc(f){try{f(document);}catch(e){}var fs=document.querySelectorAll('iframe');for(var q=0;q<fs.length;q++){try{var d=fs[q].contentDocument||fs[q].contentWindow.document;if(d){try{f(d);}catch(e2){}}}catch(e3){}}}" +
            "function scanDoc(doc){" +
            "var els=doc.querySelectorAll('a[href],button');" +
            "for(var i=0;i<els.length;i++){" +
            "var el=els[i];var text=((el.textContent||'')+' '+(el.getAttribute('aria-label')||'')).trim();" +
            "var isDlText=/下载|download|Download|DOWNLOAD/.test(text);" +
            "if(el.tagName==='A'){" +
            "var href=el.href||'';" +
            "if(href.indexOf('http')!==0)continue;" +
            "var hasDl=el.hasAttribute('download');" +
            "var extDl=/\\.(apk|exe|dmg|ipa|zip|rar|7z|msi|gz|tar|torrent)(\\?|#|$)/i.test(href);" +
            "if(hasDl||extDl||isDlText){pushLink(href,text);}" +
            "}else{" +
            "if(isDlText&&!buttons.some(function(b){return b===text;})){" +
            "if(buttons.length<12&&text.length<40)buttons.push(text);" +
            "}" +
            "}" +
            "}" +
            "}" +
            "eachDoc(scanDoc);" +
            // 无 href 的视频/音频元素也报给深度探测（含 iframe）
            "var mSrcs=[];" +
            "eachDoc(function(doc){" +
            "var media=doc.querySelectorAll('video[src],audio[src],video source[src],audio source[src]');" +
            "for(var j=0;j<media.length;j++){" +
            "var s=media[j].src||media[j].getAttribute('src')||'';" +
            "if(s.indexOf('http')===0&&mSrcs.indexOf(s)<0&&mSrcs.length<10)mSrcs.push(s);" +
            "}" +
            "});" +
            "return JSON.stringify({links:links.slice(0,40),buttons:buttons,media:mSrcs});" +
            "})();"

    // ================= 深度探测 JS：模拟点击（回调经既有钩子捕获，多数被 preventDefault 拦下） =================
    // 注意：只模拟「下载」按钮 click + 派发合成 play 事件（不真播放）；不点播放按钮，避免弄响视频
    val DEEP_CLICK_JS: String =
        "javascript:(function(){" +
            "window.__calmDeepUntil=Date.now()+20000;" +
            "var clicked=0;" +
            "function dlText(el){return /下载|download|Download|DOWNLOAD/.test((el.textContent||'')+(el.getAttribute('aria-label')||''));}" +
            "function eachDoc(f){try{f(document);}catch(e){}var fs=document.querySelectorAll('iframe');for(var q=0;q<fs.length;q++){try{var d=fs[q].contentDocument||fs[q].contentWindow.document;if(d){try{f(d);}catch(e2){}}}catch(e3){}}}" +
            // 1) 无 href 的「下载」按钮：模拟 click（URL 由 JS 生成，window.open / capture 钩子回传）
            "eachDoc(function(doc){" +
            "var els=doc.querySelectorAll('a:not([href]),button,[role=button]');" +
            "for(var i=0;i<els.length&&clicked<3;i++){" +
            "if(dlText(els[i])){els[i].click();clicked++;}" +
            "}" +
            // 2) <video>/<audio>：派发合成 play 事件——只触发 Calm 小窗钩子读直链，不真播放
            "var media=doc.querySelectorAll('video');" +
            "for(var j=0;j<media.length;j++){" +
            "try{media[j].dispatchEvent(new Event('play'));}catch(e){}" +
            "}" +
            "});" +
            // 静音兜底：音频探测/误触播放时不出声
            "try{var op=HTMLMediaElement.prototype.play;HTMLMediaElement.prototype.play=function(){try{this.volume=0;this.muted=true;}catch(e){}return op.apply(this,arguments);};}catch(e){}" +
            // 3) 音频探测：bilibili wiki(bikit) 等播放器把 mp3 放在 <audio src preload=none> 或 [data-src]，
            //    只有真实网络请求才会被 shouldInterceptRequest 记录——audio.load() 触发元数据请求（不出声），
            //    无 audio 子元素时对播放器 div 派发 click。分批限速，避免弱网下挤爆连接池
            "var audioN=0;" +
            "try{" +
            "var jobs=[];" +
            "eachDoc(function(doc){" +
            "var as=doc.querySelectorAll('audio');" +
            "for(var k=0;k<as.length;k++){var s=as[k].currentSrc||as[k].getAttribute('src')||'';if(s)jobs.push({t:'A',el:as[k],s:s});}" +
            "var ds=doc.querySelectorAll('[data-src]');" +
            "for(var k2=0;k2<ds.length;k2++){" +
            "var s2=ds[k2].getAttribute('data-src')||'';" +
            "if(/\\.(mp3|wav|ogg|m4a|aac|flac)(\\?|#|$)/i.test(s2)&&!ds[k2].querySelector('audio')){jobs.push({t:'D',el:ds[k2],s:s2});}" +
            "}" +
            "});" +
            "var seen={};var uniq=[];" +
            "for(var q=0;q<jobs.length;q++){if(!seen[jobs[q].s]){seen[jobs[q].s]=1;uniq.push(jobs[q]);}}" +
            "audioN=uniq.length;" +
            "var idx=0;" +
            "var timer=setInterval(function(){" +
            "for(var m=0;m<3&&idx<uniq.length;m++,idx++){" +
            "var it=uniq[idx];" +
            "try{if(it.t==='A'){it.el.volume=0;it.el.muted=true;it.el.load();}else{it.el.click();}}catch(e){}" +
            "}" +
            "if(idx>=uniq.length){clearInterval(timer);}" +
            "},400);" +
            "}catch(e){}" +
            "return JSON.stringify({dl:clicked,audio:audioN});" +
            "})();"

    // ================= HEAD 探测 + 分类 =================

    /** 批量探测（并发 4）：url → DownloadCandidate（失败降级为「链接」分类） */
    suspend fun probe(
        tabUrl: String,
        entries: List<Pair<String, String>> // url to text
    ): List<DownloadCandidate> = withContext(Dispatchers.IO) {
        supervisorScope {
            entries.distinctBy { it.first }.take(20).map { (url, text) ->
                async {
                    probeOne(tabUrl, url, text)
                }
            }.awaitAll().filterNotNull()
        }
    }

    private suspend fun probeOne(tabUrl: String, url: String, text: String): DownloadCandidate? {
        val cookie = runCatching {
            android.webkit.CookieManager.getInstance().getCookie(tabUrl)
        }.getOrNull()

        // HEAD → 405 等不支持时降级 Range bytes=0-0
        var contentLength = -1L
        var contentType = ""
        var disposition = ""

        fun parse(resp: okhttp3.Response) {
            contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
            if (contentLength <= 0) {
                val range = resp.header("Content-Range") ?: ""
                contentLength = range.substringAfter('/').toLongOrNull() ?: -1L
            }
            contentType = (resp.header("Content-Type") ?: "").substringBefore(';').trim().lowercase()
            disposition = resp.header("Content-Disposition") ?: ""
        }

        val ok = runCatching {
            val client = NetworkClient.okHttpClient
            val req = Request.Builder().url(url).head()
                .apply { cookie?.let { header("Cookie", it) } }
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) { parse(resp); true } else false
            }
        }.getOrDefault(false)

        if (!ok) {
            runCatching {
                val client = NetworkClient.okHttpClient
                val req = Request.Builder().url(url).header("Range", "bytes=0-0")
                    .apply { cookie?.let { header("Cookie", it) } }
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful || resp.code == 206) parse(resp)
                }
            }
        }

        val name = fileNameFrom(disposition, url, text)
        return DownloadCandidate(
            url = url,
            name = name,
            typeLabel = classify(contentType, disposition, url),
            sizeText = if (contentLength > 0) formatSize(contentLength) else "",
            source = "scan"
        )
    }

    /** Content-Disposition 文件名 → URL 文件名 → 按钮文本 → "未命名" */
    private fun fileNameFrom(disposition: String, url: String, text: String): String {
        disposition.split(';').forEach { part ->
            val p = part.trim()
            if (p.startsWith("filename*=")) {
                val v = p.substringAfter('=').removePrefix("utf-8''").removePrefix("UTF-8''")
                val decoded = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrNull()
                if (!decoded.isNullOrBlank()) return decoded
            }
            if (p.startsWith("filename=")) {
                val v = p.substringAfter('=').trim('"')
                if (v.isNotBlank()) return v
            }
        }
        val fromUrl = url.substringBefore('?').substringAfterLast('/').takeIf { it.contains('.') }
        if (!fromUrl.isNullOrBlank()) {
            val decoded = runCatching { java.net.URLDecoder.decode(fromUrl, "UTF-8") }.getOrNull() ?: fromUrl
            return decoded
        }
        return text.take(20).ifBlank { "未命名下载" }
    }

    /** Content-Type + 扩展名 + Disposition → 嗅探面板分类角标 */
    private fun classify(contentType: String, disposition: String, url: String): String {
        val ext = url.substringBefore('?').substringAfterLast('.').lowercase()
        return when {
            ext in setOf("apk", "exe", "msi", "dmg", "ipa") ||
                contentType in setOf("application/vnd.android.package-archive", "application/x-msdownload") ||
                "attachment" in disposition && ext == "apk" -> "安装包"
            ext in setOf("zip", "rar", "7z", "gz", "tar") ||
                contentType in setOf("application/zip", "application/x-rar-compressed", "application/x-7z-compressed") -> "压缩包"
            ext in setOf("mp4", "mkv", "webm", "avi", "mov", "flv", "ts", "m4v", "mpd") ||
                contentType.startsWith("video/") -> "视频"
            ext in setOf("mp3", "m4a", "aac", "wav", "ogg", "flac") ||
                contentType.startsWith("audio/") -> "音频"
            ext in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp") ||
                contentType.startsWith("image/") -> "图片"
            ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub") ||
                contentType.startsWith("text/") || contentType.contains("pdf") -> "文档"
            contentType == "application/octet-stream" && disposition.contains("attachment") -> "下载"
            else -> "链接"
        }
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return ""
        val units = arrayOf("B", "KB", "MB", "GB")
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return if (i == 0) "$bytes B" else String.format("%.1f %s", v, units[i])
    }
}
