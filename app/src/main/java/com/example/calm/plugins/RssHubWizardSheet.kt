package com.example.calm.plugins

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

/**
 * RSSHub 订阅向导：普通网页 URL → 候选路由推荐 → 参数配置 → 实例选择 → 确认订阅。
 * 四步状态机（每步一屏，严格顺序；已填信息在汇总页确认）。
 */
@Composable
fun RssHubWizardSheet(
    context: android.content.Context,
    currentInstance: String,
    initialUrl: String = "",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val scope = rememberCoroutineScope()

    var step by remember { mutableIntStateOf(0) }   // 0=识别路由 1=参数 2=实例 3=确认
    var urlInput by remember { mutableStateOf(initialUrl) }
    var matched by remember { mutableStateOf<List<RssHubRouteRule>>(emptyList()) }
    var extracted by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var selectedRule by remember { mutableStateOf<RssHubRouteRule?>(null) }
    var paramValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var instance by remember { mutableStateOf(currentInstance.ifBlank { RssHubConfig.DEFAULT_INSTANCE }) }
    var error by remember { mutableStateOf<String?>(null) }

    fun builtPath(): String = selectedRule?.let { runCatching { RssHubRoutes.buildPath(it, paramValues) }.getOrDefault("") } ?: ""
    fun finalUrl(): String = RssHubConfig.buildUrl(instance.trimEnd('/'), builtPath())

    fun doMatch() {
        val u = urlInput.trim()
        if (!u.startsWith("http")) {
            error = "请输入 http(s) 开头的网页地址"
            return
        }
        val (rules, ex) = RssHubRoutes.match(u)
        matched = rules
        extracted = ex
        error = if (rules.isEmpty()) "未匹配到预设路由：可返回手动填写 RSSHub 路径或标准 RSS 链接" else null
        if (rules.isNotEmpty()) step = 0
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
            // 顶栏：返回（步骤回退）/ 标题 / 步骤指示
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
            ) {
                IconButton(onClick = {
                    if (step > 0) step-- else onDismiss()
                }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                Text(
                    text = "RSSHub 智能订阅 · ${step + 1}/4",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
            }
            HorizontalDivider()

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
            ) {
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                }

                when (step) {
                    // ---------- Step 1: 识别 + 候选路由 ----------
                    0 -> {
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            label = { Text("网页地址（如 B 站空间 / GitHub 主页）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { doMatch() }, modifier = Modifier.fillMaxWidth()) {
                            Text("识别候选路由")
                        }
                        if (matched.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            Text("选择订阅类型（${matched.size}）", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            matched.forEach { rule ->
                                ListItem(
                                    headlineContent = { Text(rule.title, fontWeight = FontWeight.SemiBold) },
                                    supportingContent = {
                                        Column {
                                            Text(rule.description, fontSize = 12.sp)
                                            Text(
                                                rule.pathTemplate,
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    },
                                    modifier = Modifier.clickable {
                                        selectedRule = rule
                                        // 自动填充已提取的参数
                                        paramValues = rule.paramNames.associateWith { name -> extracted[name].orEmpty() }
                                        error = null
                                        step = 1
                                    }
                                )
                                HorizontalDivider()
                            }
                        }
                    }

                    // ---------- Step 2: 参数配置 ----------
                    1 -> {
                        val rule = selectedRule ?: return@Column
                        Text(rule.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        Text("来源：${urlInput.trim()}", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(12.dp))
                        rule.params.forEach { p ->
                            val isOptional = !p.required
                            OutlinedTextField(
                                value = paramValues[p.name].orEmpty(),
                                onValueChange = { v -> paramValues = paramValues + (p.name to v) },
                                label = {
                                    Text(
                                        (if (isOptional) p.label + "（可选）" else p.label + "（必填）") +
                                            if (paramValues[p.name]?.isNotEmpty() == true) " · 已从 URL 提取" else ""
                                    )
                                },
                                supportingText = { Text(p.description, fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (p.optionalValues.isNotEmpty()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    p.optionalValues.forEach { v ->
                                        FilterChip(
                                            selected = paramValues[p.name] == v,
                                            onClick = { paramValues = paramValues + (p.name to v) },
                                            label = { Text(v, fontSize = 12.sp) },
                                            modifier = Modifier.padding(end = 8.dp)
                                        )
                                    }
                                    TextButton(onClick = { paramValues = paramValues + (p.name to "") }) {
                                        Text("恢复默认", fontSize = 12.sp)
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                val missing = rule.params.filter { it.required && paramValues[it.name].isNullOrBlank() }
                                if (missing.isNotEmpty()) {
                                    error = "缺少必填参数：${missing.joinToString("、") { it.label }}"
                                } else {
                                    error = null
                                    step = 2
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("下一步：选择实例") }
                    }

                    // ---------- Step 3: 实例选择 ----------
                    2 -> {
                        Text("RSSHub 实例", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = instance,
                            onValueChange = { instance = it.trimEnd('/') },
                            label = { Text("实例地址（留空使用默认公共实例）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("公共实例（点选填入）", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                        RssHubConfig.effectiveInstances(context).forEach { inst ->
                            ListItem(
                                headlineContent = { Text(inst, fontSize = 13.sp) },
                                modifier = Modifier.clickable { instance = inst }
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            if (instance.isBlank()) instance = RssHubConfig.DEFAULT_INSTANCE
                            step = 3
                        }, modifier = Modifier.fillMaxWidth()) { Text("下一步：确认订阅") }
                    }

                    // ---------- Step 4: 确认 ----------
                    else -> {
                        val rule = selectedRule ?: return@Column
                        val final = finalUrl()
                        Text("确认订阅信息", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(10.dp))
                        listOf(
                            "来源网页" to urlInput.trim(),
                            "订阅类型" to rule.title,
                            "生效参数" to rule.params.joinToString("；") { p ->
                                "${p.label} = ${paramValues[p.name]?.ifBlank { "（默认）" } ?: "（默认）"}"
                            },
                            "实例地址" to instance.trimEnd('/'),
                            "订阅链接" to final
                        ).forEach { (k, v) ->
                            Text(k, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                            Text(
                                v,
                                fontSize = 13.sp,
                                fontWeight = if (k == "订阅链接") FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                onConfirm(final)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("确认添加订阅") }
                    }
                }
            }
        }
    }
}
