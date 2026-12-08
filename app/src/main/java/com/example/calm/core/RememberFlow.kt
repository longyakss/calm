package com.example.calm.core

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import android.content.Context
import kotlinx.coroutines.flow.Flow

/**
 * 记住「按 Context 创建的 Flow」，供 `collectAsState` / `collectAsStateWithLifecycle` 订阅。
 *
 * 各 Store 的 `xxxFlow(context)` 每次调用都返回新的 Flow 对象，而 `collectAsState` 以 Flow 实例为 key。
 * 直接写 `Store.xxxFlow(context).collectAsState()` 的后果是**每次重组都取消旧订阅、重新订阅**：
 *
 * - 白费一次 DataStore 读取（书架页实测每次重组都有一次 collect done/start）；
 * - 「旧订阅已取消、新订阅刚读完初值」的窗口里若有写入落地，通知发给谁都不是，
 *   界面就此停在旧值——书架删除条目后不消失即此因（2026-12-08 回归复现，约 1/3 概率）。
 *
 * 用法：`val books by rememberFlow(context) { BookshelfStore.booksFlow(it) }.collectAsStateWithLifecycle(emptyList())`。
 * Flow 依赖的其他入参一并作为 [keys] 传入（如 `rememberFlow(context, path) { Marks.flow(it, path) }`）。
 */
@Composable
fun <T> rememberFlow(context: Context, vararg keys: Any?, create: (Context) -> Flow<T>): Flow<T> =
    remember(context, *keys) { create(context) }
