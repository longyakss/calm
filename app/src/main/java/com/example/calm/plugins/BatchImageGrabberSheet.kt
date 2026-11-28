package com.example.calm.plugins

import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.calm.NetworkClient
import com.example.calm.browser.BrowserTabManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONTokener
import java.io.File
import java.util.Locale
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger

/**
 * 批量抓图脚本：<img> 图片地址去重，过滤宽度 <100px 的小图标与懒加载占位图。
 * 懒加载关键：src 是占位符（sloading/blank 等）时必须改用 data-original/data-src，
 * 否则整页扫出来全是占位 svg（bilinovel 实测 34 图里 33 张占位）。
 */
internal const val IMAGE_SCAN_JS =
    "javascript:(function(){" +
        "var out=[];" +
        "var LAZY=/loading|blank|placeholder|default\\.svg|1x1\\.|pixel/i;" +
        "document.querySelectorAll('img').forEach(function(img){" +
        "var cur=img.currentSrc||img.src||'';" +
        "var lazy=img.getAttribute('data-original')||img.getAttribute('data-src')||'';" +
        "var s=cur;" +
        "if(lazy&&lazy.indexOf('http')===0&&(cur.indexOf('http')!==0||LAZY.test(cur))){s=lazy;}" +
        "if(s&&s.indexOf('http')===0&&!LAZY.test(s)){var w=img.naturalWidth||0;" +
        "if(w===0||w>=100){out.push(s);}}});" +
        "return JSON.stringify(Array.from(new Set(out)).slice(0,300));" +
        "})();"

/**
 * 批量抓图与打包：扫描当前网页全部图片 → 网格预览勾选 → 并发下载 → Zip4j 打包
 * 保存到 Download/Calm/Images_时间戳.zip（无全盘权限时保存到应用专属目录）
 */
@Composable
fun BatchImageGrabberSheet(manager: BrowserTabManager, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tab = manager.currentTab()

    var urls by remember { mutableStateOf<List<String>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var scanning by remember { mutableStateOf(true) }
    var grabbing by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    fun scan() {
        val webView = tab?.webView
        if (webView == null) {
            toast("请先打开网页")
            scanning = false
            return
        }
        scanning = true
        webView.evaluateJavascript(IMAGE_SCAN_JS) { json ->
            urls = runCatching {
                val raw = JSONTokener(json ?: "null").nextValue().toString()
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
            }.getOrDefault(emptyList())
            selected = urls.toSet() // 默认全选
            scanning = false
        }
    }

    LaunchedEffect(tab?.id) { scan() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .statusBarsPadding()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "关闭")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("批量抓图", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (urls.isEmpty()) "扫描中…" else "已发现 ${urls.size} 张图片，已选 ${selected.size} 张",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                IconButton(onClick = { scan() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "重新扫描")
                }
                TextButton(onClick = { selected = if (selected.size == urls.size) emptySet() else urls.toSet() }) {
                    Text(if (selected.size == urls.size && urls.isNotEmpty()) "全不选" else "全选", fontSize = 12.sp)
                }
            }

            when {
                scanning -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                urls.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("未发现网页图片", color = MaterialTheme.colorScheme.outline)
                    }
                }
                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(urls, key = { it }) { url ->
                            val isSelected = url in selected
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable {
                                        selected = if (isSelected) selected - url else selected + url
                                    }
                                    .border(
                                        width = if (isSelected) 2.dp else 0.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                            ) {
                                AsyncImage(
                                    model = url,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (isSelected) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = "已选中",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(4.dp)
                                            .size(20.dp)
                                            .background(Color.White, RoundedCornerShape(10.dp))
                                    )
                                }
                            }
                        }
                    }

                    // 底部打包按钮
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp)
                    ) {
                        if (grabbing) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(progressText, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        } else {
                            Text(
                                text = "打包后保存至 Download/Calm/",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Button(
                            enabled = selected.isNotEmpty() && !grabbing,
                            onClick = {
                                grabbing = true
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        downloadAndPack(context, selected.toList()) { done, total ->
                                            progressText = "下载中 $done/$total"
                                        }
                                    }
                                    grabbing = false
                                    toast(result ?: "打包完成")
                                    if (result != null) onDismiss()
                                }
                            }
                        ) { Text("打包下载 (${selected.size})") }
                    }
                }
            }
        }
    }
}

/** 并发下载选中图片并 Zip4j 打包，返回保存路径描述（失败返回 null） */
private fun downloadAndPack(context: android.content.Context, urls: List<String>, onProgress: (Int, Int) -> Unit): String? = runCatching {
    val tmpDir = File(context.cacheDir, "grab_${System.currentTimeMillis()}").apply { mkdirs() }
    val semaphore = Semaphore(4)
    val done = AtomicInteger(0)
    val total = urls.size
    val client = NetworkClient.okHttpClient

    // 无全盘权限时回退应用专属目录
    val hasFullAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()
    val baseDir = if (hasFullAccess) {
        @Suppress("DEPRECATION")
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Calm")
    } else {
        File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "Calm")
    }
    val dest = File(baseDir, "Images_${System.currentTimeMillis()}.zip")
    dest.parentFile?.mkdirs()

    val jobs = urls.mapIndexed { index, url ->
        Thread {
            semaphore.acquire()
            try {
                val request = Request.Builder().url(url).build()
                client.newCall(request).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val ext = url.substringBefore('?').substringAfterLast('.').take(4)
                            .filter { it.isLetterOrDigit() }.ifBlank { "jpg" }
                        val destFile = File(tmpDir, String.format(Locale.US, "img_%04d.%s", index, ext.lowercase()))
                        resp.body?.byteStream()?.use { input ->
                            destFile.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                semaphore.release()
                val d = done.incrementAndGet()
                onProgress(d, total)
            }
        }.apply { start() }
    }
    jobs.forEach { it.join() }

    val zip = ZipFile(dest)
    tmpDir.listFiles()?.forEach { zip.addFile(it) }
    if (zip.fileHeaders.isEmpty()) {
        tmpDir.deleteRecursively()
        return null
    }
    tmpDir.deleteRecursively()
    dest.absolutePath
}.getOrNull()
