package com.example.calm.downloader

import com.example.calm.ui.icons.CalmIcons

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 后台保活设置面板：电池优化白名单 / 无障碍保活服务 / 自启动管理
 * 红/黄/绿三态显示，按需开启——仅供后台下载与听书稳定运行，不影响其他功能。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun KeepAliveStatusSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current

    var batteryOk by remember { mutableStateOf(checkBattery(context)) }
    var accessibilityOk by remember { mutableStateOf(checkAccessibility(context)) }

    fun refresh() {
        batteryOk = checkBattery(context)
        accessibilityOk = checkAccessibility(context)
    }
    LaunchedEffect(Unit) { refresh() }

    // 从系统设置页开启无障碍/电池白名单后返回，ON_RESUME 重新检测，状态才会变绿
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text("后台保活设置", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                text = "以下权限仅供后台下载与听书稳定运行，按需开启即可；关闭不影响正常浏览。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(vertical = 4.dp)
            )

            Spacer(Modifier.height(8.dp))

            // 电池优化白名单
            StatusRow(
                label = "电池优化白名单",
                statusText = if (batteryOk) "已加入白名单" else "未加白，熄屏后下载可能中断",
                state = if (batteryOk) STATE_OK else STATE_WARN,
                onClick = { jumpBattery(context); refresh() }
            )

            // 无障碍保活服务
            StatusRow(
                label = "无障碍保活服务",
                statusText = if (accessibilityOk) "已开启（不读取屏幕内容）" else "未开启，后台易被系统终止",
                state = if (accessibilityOk) STATE_OK else STATE_ERROR,
                onClick = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            )

            // 自启动管理（各厂商路径不同，尽力跳转）
            StatusRow(
                label = "自启动管理",
                statusText = "无法自动检测，请按需手动允许",
                state = STATE_WARN,
                onClick = {
                    val jumped = jumpAutostart(context)
                    if (!jumped) {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                .setData(Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            )

            Spacer(Modifier.height(12.dp))
            Text(
                text = "说明：\n• 电池白名单：防止系统在熄屏后冻结下载与听书\n• 无障碍服务：部分厂商 ROM 的强制保活手段，空实现不采集任何数据\n• 自启动：允许 Calm 开机后恢复未完成的下载任务",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline,
                lineHeight = 16.sp
            )
        }
    }
}

// ================= 状态检测与跳转 =================

private const val STATE_OK = 0      // 绿
private const val STATE_WARN = 1    // 黄
private const val STATE_ERROR = 2   // 红

/** 电池优化白名单状态 */
private fun checkBattery(context: Context): Boolean {
    // minSdk 26 恒 >= M，原 API 23 兼容分支已删除
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

/** 无障碍保活服务是否已启用 */
private fun checkAccessibility(context: Context): Boolean = runCatching {
    val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        .any { it.resolveInfo.serviceInfo.packageName == context.packageName }
}.getOrDefault(false)

/** 跳转电池优化白名单对话框 */
private fun jumpBattery(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

/** 尝试跳转各厂商自启动管理页（MIUI/EMUI/ColorOS/vivo 等），失败返回 false */
private fun jumpAutostart(context: Context): Boolean {
    val candidates = listOf(
        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        ComponentName("com.samsung.android.lox", "com.samsung.android.lox.activity.LoxActivity")
    )
    for (component in candidates) {
        if (runCatching {
            context.startActivity(
                Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrDefault(false)) return true
    }
    return false
}

/** 单条状态行：彩点 + 名称 + 状态说明 + 箭头 */
@Composable
private fun StatusRow(label: String, statusText: String, state: Int, onClick: () -> Unit) {
    val dotColor = when (state) {
        STATE_OK -> Color(0xFF43A047)
        STATE_WARN -> Color(0xFFFB8C00)
        else -> Color(0xFFE53935)
    }
    val statusColor = when (state) {
        STATE_OK -> Color(0xFF43A047)
        STATE_WARN -> Color(0xFFFB8C00)
        else -> Color(0xFFE53935)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(dotColor, CircleShape)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(statusText, fontSize = 11.sp, color = statusColor, lineHeight = 15.sp)
        }
        Icon(
            CalmIcons.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.outline
        )
    }
}
