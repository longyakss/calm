package com.example.calm.plugins.ai

import com.example.calm.ui.icons.CalmIcons

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send

import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * AI 助手对话面板：多轮对话、流式输出、清空会话
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AiChatSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(AiConfig()) }
    var showSettings by remember { mutableStateOf(false) }
    var messages by remember { mutableStateOf(listOf<Pair<String, String>>()) } // ("user"|"assistant", content)
    var input by remember { mutableStateOf("") }
    var streaming by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { config = AiAssistantManager.loadConfig(context) }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || streaming) return
        if (!AiAssistantManager.isConfigured(config)) {
            showSettings = true
            return
        }
        input = ""
        val history = messages + ("user" to text)
        messages = history + ("assistant" to "…")
        streaming = true
        scope.launch {
            runCatching {
                val apiMessages = buildList {
                    if (config.systemPrompt.isNotBlank()) add("system" to config.systemPrompt)
                    history.forEach { (role, content) -> add(role to content) }
                }
                AiAssistantManager.chatStream(config, apiMessages) { delta ->
                    val last = messages.lastOrNull() ?: return@chatStream
                    messages = messages.dropLast(1) + ("assistant" to (last.second + delta))
                }
            }.onSuccess { full ->
                messages = messages.dropLast(1) + ("assistant" to full)
            }.onFailure { e ->
                streaming = false
                messages = messages.dropLast(1) + ("assistant" to "⚠ 出错：${e.message}")
                return@launch
            }
            streaming = false
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Icon(CalmIcons.AutoAwesome, contentDescription = null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text("AI 助手", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(enabled = !streaming, onClick = { showClearConfirm = true }) { Text("清空", fontSize = 12.sp) }
                TextButton(onClick = { showSettings = true }) {
                    Icon(Icons.Default.Settings, contentDescription = "AI 配置", Modifier.size(16.dp))
                    Text("配置", fontSize = 12.sp)
                }
            }

            if (!AiAssistantManager.isConfigured(config)) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text("尚未配置 AI 服务", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "点击右上角 ⚙ 填入 OpenAI 兼容 API（支持本地 Ollama）后即可对话",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            } else {
                // 常驻显示当前服务商/模型：配好后不再有可见的身份信息，换过配置也看不出在用哪个
                Text(
                    text = "当前：" + AiProvider.fromId(config.provider).label +
                        " / " + config.model.ifBlank { "默认模型" },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 6.dp)
            ) {
                items(messages) { (role, content) ->
                    val isUser = role == "user"
                    Row(
                        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Surface(
                            color = if (isUser) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            shape = RoundedCornerShape(
                                topStart = 12.dp, topEnd = 12.dp,
                                bottomEnd = if (isUser) 2.dp else 12.dp,
                                bottomStart = if (isUser) 12.dp else 2.dp
                            ),
                            modifier = Modifier.widthIn(max = 300.dp)
                        ) {
                            Text(
                                text = content.ifBlank { "…" },
                                fontSize = 14.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text(if (streaming) "AI 回复中…" else "输入问题…", fontSize = 13.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                IconButton(
                    onClick = { send() },
                    enabled = input.isNotBlank() && !streaming,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(20.dp))
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = "发送",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        if (showSettings) {
            AiSettingsSheet(onDismiss = {
                showSettings = false
                // 设置页保存后重新拉取配置，否则父面板仍持有首次加载的空 config，
                // 会出现「首次配置完仍提示未配置、必须重开面板」的问题。
                scope.launch { config = AiAssistantManager.loadConfig(context) }
            })
        }

        if (showClearConfirm) {
            AlertDialog(
                onDismissRequest = { showClearConfirm = false },
                title = { Text("清空对话") },
                text = { Text("确定清空当前对话记录？此操作不可恢复。", fontSize = 13.sp) },
                confirmButton = {
                    TextButton(onClick = {
                        messages = emptyList()
                        showClearConfirm = false
                    }) { Text("清空", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = { showClearConfirm = false }) { Text("取消") }
                }
            )
        }
    }
}
