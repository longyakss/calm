package com.example.calm.plugins

import com.example.calm.ui.icons.CalmIcons

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack

import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.calm.browser.BrowserTabManager
import com.example.calm.core.Assets
import com.example.calm.reader.ReaderScene
import com.example.calm.reader.ReaderSettings
import com.example.calm.reader.ReaderStyle
import com.example.calm.reader.ReaderStyleSheet
import com.example.calm.reader.UnifiedTextReaderView
import kotlinx.coroutines.launch
import org.json.JSONTokener

/**
 * 网页阅读模式：智能提取当前网页正文，复用 UnifiedTextReaderView（ReaderScene.WEB_READER）
 * 享受独立排版配置（字体/行距/全角缩进/皮肤）
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun WebReaderModeSheet(manager: BrowserTabManager, onDismiss: () -> Unit) {
    // 返回键：退出阅读模式回到当前网页（不拦截到浏览器主页）
    androidx.activity.compose.BackHandler { onDismiss() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tab = manager.currentTab()

    var paragraphs by remember { mutableStateOf<List<String>>(emptyList()) }
    var articleTitle by remember { mutableStateOf("") }
    var extracting by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var style by remember { mutableStateOf(ReaderStyle()) }
    var showSettings by remember { mutableStateOf(false) }
    var showAiSummary by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { style = ReaderSettings.load(context, ReaderScene.WEB) }

    LaunchedEffect(tab?.id) {
        val webView = tab?.webView
        if (webView == null) {
            failed = true
            extracting = false
            return@LaunchedEffect
        }
        webView.evaluateJavascript(Assets.loadJsCached(context, "reader_extract.js")) { json ->
            val parsed = runCatching {
                val raw = JSONTokener(json ?: "null").nextValue().toString()
                val obj = org.json.JSONObject(raw)
                articleTitle = obj.optString("title")
                val arr = obj.optJSONArray("paras")
                (0 until (arr?.length() ?: 0)).mapNotNull { i ->
                    arr?.optString(i)?.takeIf { it.isNotBlank() }
                }
            }.getOrDefault(emptyList())
            paragraphs = parsed
            extracting = false
            failed = paragraphs.isEmpty()
        }
    }

    if (extracting) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(8.dp))
                Text("正在提取正文…", color = MaterialTheme.colorScheme.outline, fontSize = 13.sp)
            }
        }
        return
    }

    if (failed) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("正文提取失败，该页面可能不适合阅读模式", color = MaterialTheme.colorScheme.outline, fontSize = 13.sp)
        }
        return
    }

    // 全屏沉浸阅读
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 4.dp)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "退出阅读模式")
                }
                Text(
                    text = articleTitle.ifBlank { "阅读模式" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { showAiSummary = true }) {
                    Icon(
                        CalmIcons.AutoAwesome,
                        contentDescription = null,
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text("AI 总结", fontSize = 12.sp)
                }
                TextButton(onClick = { showSettings = !showSettings }) {
                    Icon(Icons.Default.Settings, contentDescription = null, Modifier.size(16.dp))
                    Text("排版", fontSize = 12.sp)
                }
            }
            UnifiedTextReaderView(
                paragraphs = paragraphs,
                style = style,
                modifier = Modifier.weight(1f),
                resetScrollKey = articleTitle
            )
        }

        // AI 摘要（可朗读摘要）
        if (showAiSummary) {
            com.example.calm.plugins.ai.AiSummaryDialog(
                title = articleTitle.ifBlank { "当前网页" },
                paragraphs = paragraphs.filter { !it.startsWith("{{img:") },
                onDismiss = { showAiSummary = false }
            )
        }

        // 排版设置浮层（WEB_READER 场景独立配置）
        if (showSettings) {
            ReaderStyleSheet(
                context = context,
                scene = ReaderScene.WEB,
                style = style,
                onStyleChange = { next ->
                    style = next
                    scope.launch { ReaderSettings.save(context, ReaderScene.WEB, next) }
                },
                onDismiss = { showSettings = false }
            )
        }
    }
}
