package com.example.calm.core


import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/**
 * 统一设置页（复刻旧版「设置中心」聚合思路）：
 * - 外观：主题色 8 预设 / 深色模式 / 防蓝光护眼遮罩
 * - 浏览：网页视频强制小窗播放（内置播放器）/ 广告屏蔽
 * - GitHub 辅助访问、操作日志入口
 * - 关于：版本与说明
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenGithub: () -> Unit,
    onOpenLogs: () -> Unit
) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var showBackup by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var showVault by remember { mutableStateOf(false) }

    // 主题状态（ThemeManager 全局可变状态）
    val themeColor = ThemeManager.themeColor
    val darkModeMode = ThemeManager.darkModeMode
    val shieldOn = ThemeManager.eyeShieldEnabled
    val shieldAlpha = ThemeManager.eyeShieldAlpha

    // 广告屏蔽开关（实时流）
    val adBlockEnabled by com.example.calm.plugins.AdBlockManager.enabledFlow(context)
        .collectAsStateWithLifecycle(initialValue = false)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        // 顶部栏
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text("设置", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }

        // ================= 外观 =================
        SectionTitle("外观")
        Text("主题色", fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            ThemeManager.AppThemeColor.entries.forEach { color ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .padding(bottom = 2.dp)
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(color.lightPrimary)
                            .border(
                                width = if (themeColor == color) 2.dp else 0.dp,
                                color = MaterialTheme.colorScheme.primary,
                                shape = CircleShape
                            )
                            .clickable { ThemeManager.applyThemeColor(color) }
                    ) {
                        if (themeColor == color) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.height(18.dp)
                            )
                        }
                    }
                    Text(color.label, fontSize = 10.sp)
                }
            }
        }

        Text("深色模式", fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            listOf(
                ThemeManager.MODE_SYSTEM to "跟随系统",
                ThemeManager.MODE_LIGHT to "亮色",
                ThemeManager.MODE_DARK to "深色"
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = darkModeMode == mode,
                    onClick = { ThemeManager.applyDarkModeMode(mode) },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
        }

        SwitchRow(
            title = "防蓝光护眼遮罩",
            checked = shieldOn,
            onCheckedChange = { ThemeManager.applyEyeShieldEnabled(it) }
        )
        if (shieldOn) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            ) {
                Text("遮罩浓度", fontSize = 12.sp, modifier = Modifier.width(72.dp))
                Slider(
                    value = shieldAlpha,
                    onValueChange = { ThemeManager.applyEyeShieldAlpha(it) },
                    valueRange = 0.05f..0.70f,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${(shieldAlpha * 100).toInt()}%",
                    fontSize = 12.sp,
                    modifier = Modifier.width(44.dp)
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        // ================= 浏览 =================
        SectionTitle("浏览")
        SwitchRow(
            title = "网页视频强制小窗播放",
            subtitle = "点击网页内视频时用 Calm 内置播放器小窗播放，可拖动/全屏",
            checked = com.example.calm.browser.VideoPlayPolicy.forceInternalPlayer,
            onCheckedChange = { com.example.calm.browser.VideoPlayPolicy.applyForceInternalPlayer(it) }
        )
        SwitchRow(
            title = "广告屏蔽",
            subtitle = "URL 包含关键字即拦截，自定义规则见浏览器工具箱",
            checked = adBlockEnabled,
            onCheckedChange = { enabled ->
                scope.launch { com.example.calm.plugins.AdBlockManager.setEnabled(context, enabled) }
            }
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        // ================= 播放 =================
        SectionTitle("播放")
        Text(
            "清晰度优先",
            fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Text(
            "默认选轨策略；播放器内仍可临时手动切换「自动/具体档位」",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            com.example.calm.media.VideoQualityPolicy.Mode.values().forEach { mode ->
                FilterChip(
                    selected = com.example.calm.media.VideoQualityPolicy.mode == mode,
                    onClick = { com.example.calm.media.VideoQualityPolicy.apply(mode) },
                    label = { Text(mode.label, fontSize = 12.sp) }
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        // ================= 网络与加速 =================
        SectionTitle("网络与加速")
        NavRow(title = "GitHub 辅助访问", subtitle = "本地代理直连 / 镜像改写，两种加速方式") { onOpenGithub() }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        // ================= 数据 =================
        SectionTitle("数据")
        NavRow(title = "操作日志", subtitle = "保留 24 小时，可复制/清空") { onOpenLogs() }
        NavRow(title = "备份与恢复", subtitle = "导出书签/历史/设置/阅读进度") { showBackup = true }
        NavRow(title = "恢复数据", subtitle = "从备份文件合并导入") { showImport = true }
        NavRow(title = "密码库导出", subtitle = "JSON / CSV / 加密 .calmbackup") { showVault = true }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        // ================= 关于 =================
        SectionTitle("关于")
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text("Calm · 极客全能浏览器", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "下载器支持多连接分段 / 多镜像 / Metalink / 断点续传；" +
                    "GitHub 直连加速；网页视频小窗；密码库；RSS；油猴脚本；AI 助手。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(12.dp))

        // 免责声明：用户脚本/阅读器会处理第三方内容，需明确责任边界
        SectionTitle("免责声明")
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(
                text = DISCLAIMER_TEXT,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(24.dp))
        if (showBackup) BackupExportDialog(onDismiss = { showBackup = false })
        if (showImport) BackupImportDialog(onDismiss = { showImport = false })
        if (showVault) VaultExportDialog(onDismiss = { showVault = false })
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
    )
}

@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp)
            subtitle?.let {
                Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun NavRow(title: String, subtitle: String? = null, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp)
            subtitle?.let {
                Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
