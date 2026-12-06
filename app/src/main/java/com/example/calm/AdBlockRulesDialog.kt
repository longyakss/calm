package com.example.calm

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.calm.plugins.AdBlockManager
import kotlinx.coroutines.launch

/**
 * 广告屏蔽自定义规则管理弹窗
 * 规则为 URL 关键字（域名或路径片段），包含即拦截
 */
@Composable
fun AdBlockRulesDialog(
    rules: List<String>,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var newRule by remember { mutableStateOf("") }
    var subs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var subCount by remember { mutableStateOf(0) }
    var subscribing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        AdBlockManager.subscribedDomainsFlow(context).collect { subCount = it.size }
    }
    LaunchedEffect(Unit) {
        AdBlockManager.subscribedSourcesFlow(context).collect { subs = it }
    }

    // 预置订阅源（国内可达；anti-AD 为中文区主流广告域名库）
    // 远程配置可追加候选源；远程在前、内置兜底，URL 去重、无 label 的远程源用 URL 自述。
    val presetSources: List<Pair<String, String>> = remember {
        val builtin = listOf(
            "https://anti-ad.net/domains.txt" to "anti-AD 域名列表（推荐，国内可达）",
            "https://cdn.jsdelivr.net/gh/privacy-protection-tools/anti-AD@master/anti-ad-domains.txt" to "anti-AD jsDelivr 镜像"
        )
        val remote = com.example.calm.core.RemoteConfig.current(context).adblockSources
        val seen = builtin.map { it.first }.toMutableSet()
        val extra = remote.mapNotNull { url ->
            val u = url.trim()
            if (u.isBlank() || !seen.add(u)) null
            else u to "远程订阅源"
        }
        builtin + extra
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义屏蔽规则") },
        text = {
            Column(modifier = Modifier.heightIn(max = 460.dp)) {
                Text(
                    text = "规则为 URL 关键字（域名或路径片段），页面请求的地址包含该关键字即被拦截。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.height(8.dp))
                // ===== 订阅拦截规则 =====
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                        Text("订阅拦截规则", fontSize = 12.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "已订阅 ${subs.size} 个源，共 $subCount 个域名",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                        Spacer(Modifier.height(6.dp))
                        presetSources.forEach { (url, label) ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    label,
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                                TextButton(
                                    enabled = !subscribing && url !in subs,
                                    onClick = {
                                        subscribing = true
                                        scope.launch {
                                            val (_, err) = AdBlockManager.subscribeRules(context, url)
                                            subscribing = false
                                            android.widget.Toast.makeText(
                                                context,
                                                err ?: "订阅成功",
                                                android.widget.Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                ) {
                                    Text(
                                        when {
                                            subscribing -> "订阅中…"
                                            url in subs -> "已订阅"
                                            else -> "订阅"
                                        },
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                        if (subs.isNotEmpty()) {
                            TextButton(onClick = {
                                scope.launch { AdBlockManager.clearSubscriptions(context) }
                            }) { Text("清除全部订阅", fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newRule,
                        onValueChange = { newRule = it },
                        placeholder = { Text("输入关键字，如 ad.example.com", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        enabled = newRule.isNotBlank(),
                        onClick = {
                            scope.launch { AdBlockManager.addCustomRule(context, newRule) }
                            newRule = ""
                        }
                    ) { Icon(Icons.Default.Add, contentDescription = "添加") }
                }
                Spacer(Modifier.height(8.dp))
                if (rules.isEmpty()) {
                    Text("暂无自定义规则", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(rules, key = { it }) { rule ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    rule,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(vertical = 6.dp)
                                )
                                IconButton(onClick = {
                                    scope.launch { AdBlockManager.removeCustomRule(context, rule) }
                                }) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "删除规则",
                                        Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        }
    )
}
