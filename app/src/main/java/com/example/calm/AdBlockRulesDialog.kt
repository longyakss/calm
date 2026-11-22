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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义屏蔽规则") },
        text = {
            Column(modifier = Modifier.heightIn(max = 380.dp)) {
                Text(
                    text = "规则为 URL 关键字（域名或路径片段），页面请求的地址包含该关键字即被拦截。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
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
