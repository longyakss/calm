package com.example.calm.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

/**
 * 触摸隔离：给整页覆盖层（阅读器等）的根节点挂一个 pointer-input 节点。
 *
 * Compose 命中测试只认「带 pointer-input 且指针在其边界内」的节点；没有 pointer-input 的布局
 * （纯 Box / background / 进度圈）会被整个跳过，父容器接着测试更靠后的兄弟节点。阅读器是叠在
 * 浏览器内容区上面的覆盖层，加载中整块内容区只有一圈进度指示器，点击就直接落到下面的 WebView 上
 * （表现为「加载中点屏幕，浏览器打开了网页」）。
 *
 * 空的 pointerInput 就够：节点被命中后父容器不再向后测试，底下的网页收不到任何触摸；这里不消费
 * 事件，子节点自己的 clickable / 手势照常工作。要放在 padding 类修饰符之前，留白区域才盖得住。
 */
fun Modifier.blockTouchPassthrough(): Modifier = pointerInput(Unit) {}
