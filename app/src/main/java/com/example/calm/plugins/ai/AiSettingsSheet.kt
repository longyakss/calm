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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
    var loadingModels by remember { mutableStateOf(false) }
    var modelOptions by remember { mutableStateOf<List<String>>(emptyList()) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { config = AiAssistantManager.loadConfig(context) }

    fun update(next: AiConfig) { config = next }
    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    val provider = AiProvider.fromId(config.provider)

    // Ollama：模型不预置，按地址自动检测（/v1/models），取第一个填入；失败可见不静默
    var detecting by remember { mutableStateOf(false) }
    var detectError by remember { mutableStateOf<String?>(null) }
    val latestConfig by rememberUpdatedState(config)
    LaunchedEffect(config.provider, config.baseUrl) {
        if (provider != AiProvider.OLLAMA || config.baseUrl.isBlank() || config.model.isNotBlank()) return@LaunchedEffect
        detecting = true
        detectError = null
        // 首选地址连不上时换备选（本机 127.0.0.1 ↔ 模拟器宿主 10.0.2.2）
        val candidates = listOf(config.baseUrl) + AiProvider.ollamaAltHosts(config.baseUrl)
        var picked: Pair<String, List<String>>? = null
        var lastError: Throwable? = null
        for (addr in candidates) {
            runCatching { AiAssistantManager.listModels(latestConfig.copy(baseUrl = addr)) }
                .onSuccess { if (it.isNotEmpty() && picked == null) picked = addr to it }
                .onFailure { lastError = it }
            if (picked != null) break
        }
        val hit = picked
        if (hit != null) {
            // 备选地址探测成功 → 连地址一起换掉，保存后直接可用
            update(latestConfig.copy(baseUrl = hit.first, model = hit.second.first()))
        } else {
            detectError = if (lastError == null) "地址可达但未返回模型，请点「加载」"
            else "模型检测失败：${lastError.message?.take(80) ?: "网络错误"}"
        }
        detecting = false
    }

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
                text = "选择服务商会自动填入接口地址与默认模型，仍可手动修改",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(vertical = 4.dp)
            )

            // 第一行：服务商选择（预设只填地址/模型，Key 与系统提示词保持不变）
            Text("服务商", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                AiProvider.entries.forEach { p ->
                    FilterChip(
                        selected = config.provider == p.id,
                        onClick = { update(p.applyTo(config)) },
                        label = { Text(p.label, fontSize = 12.sp) }
                    )
                }
            }
            Text(
                text = provider.hint,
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
                label = {
                    Text(if (provider == AiProvider.OLLAMA) "API Key（Ollama 可留空）" else "API Key")
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = config.model,
                    onValueChange = { update(config.copy(model = it)) },
                    label = { Text("模型名称") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                if (detecting) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                }
                TextButton(
                    enabled = !loadingModels && !detecting && config.baseUrl.isNotBlank(),
                    onClick = {
                        loadingModels = true
                        scope.launch {
                            val result = runCatching { AiAssistantManager.listModels(config) }
                            loadingModels = false
                            result.onSuccess { models ->
                                if (models.isEmpty()) {
                                    toast("服务未返回模型")
                                } else {
                                    modelOptions = models
                                    showModelPicker = true
                                }
                            }.onFailure { e ->
                                toast("加载失败：${e.message?.take(80) ?: "网络错误"}")
                            }
                        }
                    }
                ) {
                    if (loadingModels) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("加载")
                    }
                }
            }
            // 关闭思考：仅 Ollama 显示（本地思考模型一次要生成几百 token 推理，很慢）
            if (provider == AiProvider.OLLAMA) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("关闭思考", fontSize = 13.sp)
                        Text(
                            "不生成思考过程，响应更快；开启后回答更周全但更慢",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    Switch(
                        checked = config.disableThinking,
                        onCheckedChange = { update(config.copy(disableThinking = it)) }
                    )
                }
            }
            detectError?.let {
                Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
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
                // 清除配置：原来只有保存、没有反向操作，一旦配置过就永远回不到「未配置」状态
                if (AiAssistantManager.isConfigured(config)) {
                    TextButton(
                        enabled = !testing,
                        onClick = { showClearConfirm = true }
                    ) { Text("清除", color = MaterialTheme.colorScheme.error) }
                }
                Button(onClick = {
                    scope.launch {
                        AiAssistantManager.saveConfig(context, config)
                        // 保存后顺手测一次连通性：原来要重开面板再点「测试连接」才知道配没配对
                        if (AiAssistantManager.isConfigured(config)) {
                            val ok = runCatching {
                                AiAssistantManager.chatStream(config, listOf("user" to "回复：ok")) {}
                            }.isSuccess
                            toast(if (ok) "已保存，连接正常" else "已保存，但连接失败，请检查配置")
                        } else {
                            toast("已保存")
                        }
                        onDismiss()
                    }
                }) { Text("保存") }
            }
        }
    }

    // 模型列表选择弹窗
    if (showModelPicker) {        AlertDialog(
            onDismissRequest = { showModelPicker = false },
            title = { Text("选择模型（${modelOptions.size}）") },
            text = {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .heightIn(max = 320.dp)
                ) {
                    modelOptions.forEach { m ->
                        ListItem(
                            headlineContent = { Text(m, fontSize = 13.sp) },
                            modifier = Modifier.clickable {
                                update(config.copy(model = m))
                                showModelPicker = false
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModelPicker = false }) { Text("关闭") }
            }
        )
    }

    // 清除 AI 配置二次确认
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清除 AI 配置") },
            text = { Text("将清空 API 地址、密钥、模型与系统提示词，回到未配置状态。确定继续？", fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        AiAssistantManager.clearConfig(context)
                        config = AiConfig()
                        showClearConfirm = false
                        toast("已清除 AI 配置")
                        onDismiss()
                    }
                }) { Text("清除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("取消") }
            }
        )
    }
}
