package com.example.calm.plugins.ai

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * AI 服务配置面板：OpenAI 兼容 API 地址 / 密钥 / 模型 / 系统提示词 + 连接测试
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AiSettingsSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(AiConfig()) }
    var testing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { config = AiAssistantManager.loadConfig(context) }

    fun update(next: AiConfig) { config = next }
    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text("AI 服务配置", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                text = "填入任意 OpenAI 兼容接口（含本地 Ollama/LM Studio：http://127.0.0.1:11434/v1）",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(vertical = 4.dp)
            )
            OutlinedTextField(
                value = config.baseUrl,
                onValueChange = { update(config.copy(baseUrl = it)) },
                label = { Text("API 地址（不含 /chat/completions）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = config.apiKey,
                onValueChange = { update(config.copy(apiKey = it)) },
                label = { Text("API Key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = config.model,
                onValueChange = { update(config.copy(model = it)) },
                label = { Text("模型名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = config.systemPrompt,
                onValueChange = { update(config.copy(systemPrompt = it)) },
                label = { Text("系统提示词（可选）") },
                modifier = Modifier.fillMaxWidth().heightIn(max = 90.dp)
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TextButton(
                    enabled = !testing,
                    onClick = {
                        testing = true
                        scope.launch {
                            val ok = runCatching {
                                AiAssistantManager.chatStream(config, listOf("user" to "回复：ok")) {}
                            }.isSuccess
                            testing = false
                            toast(if (ok) "连接成功" else "连接失败，请检查配置")
                        }
                    }
                ) { Text(if (testing) "测试中…" else "测试连接") }
                Spacer(Modifier.weight(1f))
                Button(onClick = {
                    scope.launch {
                        AiAssistantManager.saveConfig(context, config)
                        toast("已保存")
                        onDismiss()
                    }
                }) { Text("保存") }
            }
        }
    }
}
