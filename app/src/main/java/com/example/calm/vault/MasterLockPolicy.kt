package com.example.calm.vault

/**
 * 主密码尝试限制阈值策略（纯 JVM，无 Android 依赖，可直接单测）。
 *
 * 定版清单 #10 · L1：连续失败计数 + 递增冻结，封顶 30s，
 * 冻结期内拒绝比对哈希（防在线暴力破解）。成功即清零。
 */
object MasterLockPolicy {

    /**
     * 由「本次失败后的连续失败计数」计算冻结毫秒数。
     * 第 5 次失败 → 1s；第 10 次 → 5s；第 20 次及以后 → 30s；其余不冻结。
     *
     * 语义说明：参数是**失败后的计数**（即第 N 次连续失败传入 N），
     * 与此前 `PasswordVaultRepository` 内 `count = 旧值 + 1` 后取阈值一致。
     */
    fun failLockMillis(failCount: Int): Long = when {
        failCount <= 0 -> 0L
        failCount == 5 -> 1_000L
        failCount == 10 -> 5_000L
        failCount >= 20 -> 30_000L
        else -> 0L
    }

    /**
     * 将冻结剩余毫秒向上取整为「秒」，用于 UI 提示「请在 N 秒后重试」。
     * remain <= 0 返回 0（未冻结）。
     */
    fun remainingSeconds(remainMs: Long): Long =
        if (remainMs > 0) (remainMs + 999) / 1000 else 0L
}
