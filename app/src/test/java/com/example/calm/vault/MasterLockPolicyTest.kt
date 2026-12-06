package com.example.calm.vault

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 主密码尝试限制阈值策略单测（纯函数，无 Android 依赖）。
 *
 * 定版清单 #10 · L1 的阈值口径：第 5/10/20 次失败分别冻结 1s/5s/30s，其余不冻结。
 */
class MasterLockPolicyTest {

    // ================= failLockMillis =================

    @Test
    fun failCount_belowThreshold_noLock() {
        for (n in 1..4) {
            assertEquals("第 $n 次不应冻结", 0L, MasterLockPolicy.failLockMillis(n))
        }
    }

    @Test
    fun failCount_5_locksOneSecond() {
        assertEquals(1_000L, MasterLockPolicy.failLockMillis(5))
    }

    @Test
    fun failCount_10_locksFiveSeconds() {
        assertEquals(5_000L, MasterLockPolicy.failLockMillis(10))
    }

    @Test
    fun failCount_20AndAbove_locksThirtySeconds() {
        assertEquals(30_000L, MasterLockPolicy.failLockMillis(20))
        assertEquals(30_000L, MasterLockPolicy.failLockMillis(21))
        assertEquals(30_000L, MasterLockPolicy.failLockMillis(1000))
    }

    @Test
    fun failCount_betweenThresholds_noLock() {
        // 6~9、11~19 之间不新增冻结（只有精确命中 5/10/20 才冻）
        for (n in listOf(6, 7, 8, 9, 11, 12, 15, 19)) {
            assertEquals("第 $n 次不应冻结", 0L, MasterLockPolicy.failLockMillis(n))
        }
    }

    @Test
    fun failCount_zeroOrNegative_noLock() {
        assertEquals(0L, MasterLockPolicy.failLockMillis(0))
        assertEquals(0L, MasterLockPolicy.failLockMillis(-1))
    }

    // ================= remainingSeconds =================

    @Test
    fun remainingSeconds_roundsUp() {
        assertEquals(1L, MasterLockPolicy.remainingSeconds(1))
        assertEquals(1L, MasterLockPolicy.remainingSeconds(999))
        assertEquals(1L, MasterLockPolicy.remainingSeconds(1_000))
        assertEquals(2L, MasterLockPolicy.remainingSeconds(1_001))
        assertEquals(30L, MasterLockPolicy.remainingSeconds(30_000))
    }

    @Test
    fun remainingSeconds_zeroOrNegative_isZero() {
        assertEquals(0L, MasterLockPolicy.remainingSeconds(0))
        assertEquals(0L, MasterLockPolicy.remainingSeconds(-5_000))
    }
}
