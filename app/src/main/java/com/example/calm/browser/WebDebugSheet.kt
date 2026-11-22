package com.example.calm.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONTokener

/** 源码抓取上限（字符），避免超大 DOM 撑爆内存 */
private const val MAX_SOURCE_CHARS = 400_000

/**
 * 网页调试面板：网页源码 + Console 控制台 双标签页
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun WebDebugSheet(manager: BrowserTabManager, onDismiss: () -> Unit) {
    val tab = manager.currentTab()
    var tabIndex by remember { mutableStateOf(0) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .padding(horizontal = 16.dp)
        ) {
            TabRow(selectedTabIndex = tabIndex) {
                Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, text = { Text("网页源码") })
                Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, text = { Text("Console") })
            }

            if (tab?.webView == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "请先打开一个网页",
                        color = MaterialTheme.colorScheme.outline,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                when (tabIndex) {
                    0 -> SourceCodePanel(tab)
                    else -> ConsolePanel(manager, tab)
                }
            }
        }
    }
}

// ================= 网页源码面板 =================
@Composable
private fun SourceCodePanel(tab: BrowserTab) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var source by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
        ) {
            Button(
                enabled = !loading,
                onClick = {
                    loading = true
                    val webView = tab.webView
                    if (webView == null) {
                        loading = false
                    } else {
                        webView.evaluateJavascript("document.documentElement.outerHTML") { json ->
                            val html = unescapeJsResult(json)
                            source = if (html.length > MAX_SOURCE_CHARS) {
                                html.take(MAX_SOURCE_CHARS) + "\n\n…(源码过长已截断)"
                            } else {
                                html
                            }
                            loading = false
                        }
                    }
                }
            ) {
                Text(if (loading) "抓取中…" else "抓取当前源码")
            }
            Spacer(Modifier.width(8.dp))
            TextButton(
                enabled = source != null,
                onClick = { clipboard.setText(AnnotatedString(source ?: "")) }
            ) {
                Text("一键复制")
            }
            // 复制当前网页 Cookie
            TextButton(onClick = {
                val cookie = android.webkit.CookieManager.getInstance().getCookie(tab.url)
                if (cookie.isNullOrBlank()) {
                    Toast.makeText(context, "当前网页无 Cookie", Toast.LENGTH_SHORT).show()
                } else {
                    clipboard.setText(AnnotatedString(cookie))
                    Toast.makeText(context, "Cookie 已复制", Toast.LENGTH_SHORT).show()
                }
            }) {
                Text("复制 Cookie")
            }
        }

        val text = source
        if (text == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "点击「抓取当前源码」实时获取 DOM",
                    color = MaterialTheme.colorScheme.outline,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        } else {
            SelectionContainer {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(380.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    item {
                        Text(
                            text = text,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }
            }
        }
    }
}

// ================= Console 控制台面板 =================
@Composable
private fun ConsolePanel(manager: BrowserTabManager, tab: BrowserTab) {
    var jsInput by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentPadding = PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(tab.consoleLogs.toList()) { log ->
                Column {
                    Text(
                        text = "${log.time} [${log.level}]",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = consoleLevelColor(log.level)
                    )
                    Text(
                        text = log.message,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            if (tab.consoleLogs.isEmpty()) {
                item {
                    Text(
                        text = "暂无控制台输出\n网页打印的 console.log/warn/error 会实时显示在这里",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
        ) {
            OutlinedTextField(
                value = jsInput,
                onValueChange = { jsInput = it },
                placeholder = { Text("输入 JS 表达式…", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Button(
                enabled = jsInput.isNotBlank(),
                onClick = {
                    val expr = jsInput.trim()
                    val webView = tab.webView ?: return@Button
                    webView.evaluateJavascript(expr) { result ->
                        manager.addConsole(
                            tab,
                            ConsoleLogEntry(
                                BrowserTabManager.now(),
                                "JS",
                                "> $expr\n← ${unescapeJsResult(result)}"
                            )
                        )
                    }
                    jsInput = ""
                }
            ) {
                Text("执行", fontSize = 12.sp)
            }
        }
    }
}

/** 控制台等级配色 */
@Composable
private fun consoleLevelColor(level: String): Color = when (level) {
    "ERROR" -> Color(0xFFE53935)
    "WARN" -> Color(0xFFFB8C00)
    "JS" -> Color(0xFF1E88E5)
    "HOOK" -> Color(0xFF8E24AA)
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** evaluateJavascript 回调结果是 JSON 编码的字符串，反转义为原文 */
private fun unescapeJsResult(json: String?): String {
    if (json == null || json == "null") return "null"
    return try {
        JSONTokener(json).nextValue().toString()
    } catch (_: Exception) {
        json.trim('"')
    }
}
