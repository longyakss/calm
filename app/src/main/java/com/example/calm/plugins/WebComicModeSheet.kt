package com.example.calm.plugins

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.calm.browser.BrowserTabManager
import org.json.JSONArray
import org.json.JSONTokener

/** 网页漫画模式扫描脚本：与批量抓图一致（去重 + 过滤小图标） */
private const val COMIC_SCAN_JS = IMAGE_SCAN_JS

/**
 * 网页漫画模式（仅网页浏览态）：提取当前网页全部图片，条漫式上下无缝连续滚动
 */
@Composable
fun WebComicModeSheet(manager: BrowserTabManager, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val tab = manager.currentTab()

    var urls by remember { mutableStateOf<List<String>>(emptyList()) }
    var scanning by remember { mutableStateOf(true) }

    fun scan() {
        val webView = tab?.webView
        if (webView == null) {
            scanning = false
            return
        }
        scanning = true
        webView.evaluateJavascript(COMIC_SCAN_JS) { json ->
            urls = runCatching {
                val raw = JSONTokener(json ?: "null").nextValue().toString()
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
            }.getOrDefault(emptyList())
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
                .background(Color.Black)
                .statusBarsPadding()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "退出", tint = Color.White)
                }
                Text(
                    text = "漫画模式（${urls.size} 张）",
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { scan() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "重新扫描", tint = Color.White)
                }
            }

            when {
                scanning -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Color.White)
                    }
                }
                urls.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("未发现网页图片", color = Color.White)
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        items(urls, key = { it }) { url ->
                            AsyncImage(
                                model = url,
                                contentDescription = null,
                                contentScale = ContentScale.FillWidth,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }
}
