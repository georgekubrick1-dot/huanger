package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPointsTest {
    @Test fun amounts() {
        assertEquals("0 点", PointsCopy.amount(0.0))
        assertEquals("0.4 点", PointsCopy.amount(0.42))
        assertEquals("3 点", PointsCopy.amount(3.0))
        assertEquals("12 点", PointsCopy.amount(12.4))
        assertEquals("1,234 点", PointsCopy.amount(1234.0))
        assertEquals("剩 856 / 1,000", PointsCopy.remaining(856.0, 1000.0))
        val z = java.time.ZoneId.of("Asia/Shanghai")
        val dec7 = java.time.ZonedDateTime.of(2026, 12, 7, 10, 0, 0, 0, z).toInstant().toEpochMilli()
        assertEquals("今天已用 12 点 · 每天 0 点恢复", PointsCopy.breakdown(ai.xianhuang.agent.account.HuangerPoints(500.0, 12.0, 488.0), z))
        assertEquals("今天送的剩 300 · 开户送的剩 4,900(12月7日到期)",
            PointsCopy.breakdown(ai.xianhuang.agent.account.HuangerPoints(500.0, 200.0, 5200.0, today = 300.0, signup = 4900.0, signupExpiresAt = dec7), z))
        val member = ai.xianhuang.agent.account.HuangerPoints(500.0, 0.0, 20500.0, today = 500.0, signup = 0.0, member = 20000.0, memberUntil = Long.MAX_VALUE / 2)
        assertTrue(PointsCopy.breakdown(member, z).startsWith("会员到 ") && "本月剩 20,000" in PointsCopy.breakdown(member, z))
    }

    @Test fun callsAreSplitByTurnStart() {
        val starts = listOf(10_000L, 50_000L, 0L, 90_000L)
        val calls = listOf(11_000L to 2.0, 30_000L to 3.0, 49_000L to 0.5, 60_000L to 4.0, 95_000L to 1.0)
        val out = PointsCopy.perTurn(starts, calls)
        assertEquals(5.0, out[0]!!, 1e-9) // 49_000 在下一轮开始前 2 秒以内,算下一轮
        assertEquals(4.5, out[1]!!, 1e-9)
        assertNull(out[2])
        assertEquals(1.0, out[3]!!, 1e-9)
    }

    /**
     * 「运行过程」页的点数和对话里每一轮那一行同一个分法:按各轮开始时刻分段。以前那一页按这次运行的起止时间取,
     * 对话里按界面跟上的时刻分,同一轮两处对不上(实例:对话里 3 点,运行过程页 64 点)。
     */
    @Test fun runPageUsesTheSameSplitAsTheTurnLine() {
        val starts = listOf(10_000L, 50_000L, 90_000L)
        val calls = listOf(11_000L to 2.0, 30_000L to 3.0, 60_000L to 4.0, 70_000L to 0.5, 95_000L to 1.0)
        val perTurn = PointsCopy.perTurn(starts, calls)
        starts.forEachIndexed { i, at -> assertEquals(perTurn[i]!!, PointsCopy.forTurn(starts, at, calls)!!, 1e-9) }
        // 各轮加起来就是「本对话共 N 点」
        assertEquals(calls.sumOf { it.second }, starts.sumOf { PointsCopy.forTurn(starts, it, calls)!! }, 1e-9)
        // 这一轮一点没花:写 0,不是不知道
        assertEquals(0.0, PointsCopy.forTurn(starts + 200_000L, 200_000L, calls)!!, 1e-9)
        // 不知道开始时刻:交给调用方按运行起止时间算
        assertNull(PointsCopy.forTurn(starts, 0L, calls))
    }
}
