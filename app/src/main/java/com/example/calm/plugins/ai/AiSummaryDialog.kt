package com.example.calm.plugins.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.calm.reader.tts.CalmTtsManager

/**
 * AI 网页摘要：流式生成要点式总结，可一键用三源 TTS 朗读摘要
 */
@Composable
fun AiSummaryDialog(
    title: String,
    paragraphs: List<String>,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val tts = remember { CalmTtsManager.getInstance(context) }
    var summary by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }

    val config = remember { AiConfig() }

    LaunchedEffect(Unit) {
        val cfg = AiAssistantManager.loadConfig(context)
        val text = paragraphs.joinToString("\n").take(8000)
        runCatching {
            AiAssistantManager.chatStream(
                cfg,
                listOf(
                    "system" to "你是阅读助手。用中文以要点式总结给定内容：每条一行、以 - 开头、不超过 5 条。",
                    "user" to "请总结以下内容（标题：$title）：\n$text"
                )
            ) { delta -> summary += delta }
        }.onFailure { e ->
            if (summary.isBlank()) error = e.message ?: "请求失败"
        }
    }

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
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                Text(
                    text = "AI 摘要 · $title",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            ) {
                when {
                    error != null -> {
                        Text(
                            text = "生成失败：$error\n\n请检查 AI 配置（API 地址/密钥/网络）。",
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 13.sp,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                    summary.isBlank() -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.align(Alignment.Center)
                        ) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(8.dp))
                            Text("AI 正在总结…", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                    else -> {
                        SelectionContainer {
                            Text(
                                text = summary,
                                fontSize = 14.sp,
                                lineHeight = 22.sp,
                                modifier = Modifier.verticalScroll(rememberScrollState())
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Button(
                    enabled = summary.isNotBlank(),
                    onClick = {
                        reading = true
                        tts.speak(
                            summary.lines().filter { it.isNotBlank() },
                            0
                        )
                    }
                ) {
                    Icon(Icons.Default.Headphones, contentDescription = null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (reading) "朗读中（返回即停）" else "朗读摘要", fontSize = 12.sp)
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = onDismiss) { Text("关闭") }
            }
        }
    }
}
