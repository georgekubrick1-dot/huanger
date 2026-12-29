package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.cap.phone.a11y.GrantReturn.Arm
import ai.xianhuang.agent.cap.phone.a11y.GrantReturn.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** vivo Y37:引导页去开无障碍,授权后闲晃要自己回到前台;平时服务重连不打断用户。 */
class GrantReturnTest {
    @Test fun returnsOnlyOnceRightAfterTheUserWasSentToGrant() {
        val store = GrantReturn.MemoryStore()
        assertFalse(GrantReturn.consume(store, 1_000L, 7))
        GrantReturn.arm(store, Arm(1_000L, 7))
        assertTrue(GrantReturn.consume(store, 31_000L, 7))
        // 同一次授权只拉一次:之后的重连(系统回收重启)不再拉
        assertFalse(GrantReturn.consume(store, 32_000L, 7))
        assertNull(store.read())
    }

    @Test fun survivesProcessRecreationBecauseItLivesInTheStore() {
        // 0.6.14 RC1 vivo Y37:arm 之后进程被冻结/重建,内存里的时刻丢了。存储是持久的,新进程照样读得到
        val persisted = GrantReturn.MemoryStore()
        GrantReturn.arm(persisted, Arm(1_000L, 3))
        val reopened = object : GrantReturn.Store by persisted {}
        assertTrue(GrantReturn.consume(reopened, 101_000L, 3))
    }

    @Test fun staleOrRebootedArmDoesNotPullTheUserBack() {
        val store = GrantReturn.MemoryStore()
        GrantReturn.arm(store, Arm(1_000L, 7))
        assertFalse(GrantReturn.consume(store, 1_000L + GrantReturn.WINDOW_MS + 1, 7))
        assertFalse(GrantReturn.shouldReturn(null, 5_000L, 7))
        assertTrue(GrantReturn.shouldReturn(Arm(5_000L, 7), 5_000L + GrantReturn.WINDOW_MS, 7))
        // 中间重启过手机:不算这一次授权
        assertFalse(GrantReturn.shouldReturn(Arm(5_000L, 7), 6_000L, 8))
        // 墙上时间被往回调:不拉
        assertFalse(GrantReturn.shouldReturn(Arm(5_000L, 7), 4_000L, 7))
    }

    @Test fun pressesBackOnlyWhileStillInSettings() {
        val settings = setOf("com.android.settings")
        val me = "xianhuang.mobile"
        assertEquals(Step.Done, GrantReturn.next(me, me, settings, 0))
        assertEquals(Step.Back, GrantReturn.next("com.android.settings", me, settings, 0))
        assertEquals(Step.Back, GrantReturn.next("com.android.settings", me, settings, GrantReturn.MAX_BACKS - 1))
        assertEquals(Step.GiveUp, GrantReturn.next("com.android.settings", me, settings, GrantReturn.MAX_BACKS))
        // 用户已经去了别的 App,或者读不到窗口:不替用户按返回
        assertEquals(Step.GiveUp, GrantReturn.next("com.tencent.mm", me, settings, 0))
        assertEquals(Step.GiveUp, GrantReturn.next(null, me, settings, 0))
    }
}
