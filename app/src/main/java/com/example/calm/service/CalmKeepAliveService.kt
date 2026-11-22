package com.example.calm.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * 后台保活无障碍服务（空实现，不读取任何屏幕内容）
 * 部分国产 ROM 会对未开启无障碍的应用激进杀后台；
 * 开启本服务可显著降低 Calm 后台下载与听书被系统终止的概率。
 */
class CalmKeepAliveService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
}
