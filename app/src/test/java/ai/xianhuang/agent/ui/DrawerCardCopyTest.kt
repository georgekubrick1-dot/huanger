package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.ui.biz.MembershipInfo
import ai.xianhuang.agent.ui.biz.TrackInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class DrawerCardCopyTest {
    private val z = ZoneId.of("Asia/Shanghai")
    private fun at(y: Int, m: Int, d: Int) = ZonedDateTime.of(y, m, d, 10, 0, 0, 0, z).toInstant().toEpochMilli()
    private val now = at(2026, 11, 8)

    @Test fun progressAndAmounts() {
        val p = HuangerPoints(500.0, 100.0, 400.0)
        assertEquals(500.0, DrawerCardCopy.total(p), 1e-9)
        assertEquals(0.8f, DrawerCardCopy.fraction(p), 1e-6f)
        assertEquals("剩 400 点", DrawerCardCopy.remaining(p))
        assertEquals("共 500", DrawerCardCopy.totalText(p))
        assertEquals("今天已用 100 点", DrawerCardCopy.used(p))
        // 分桶时剩余可以比每日额度多(开户送的):总量取剩余加已用
        val big = HuangerPoints(500.0, 200.0, 5200.0, today = 300.0, signup = 4900.0)
        assertEquals(5400.0, DrawerCardCopy.total(big), 1e-9)
        assertEquals("共 5,400", DrawerCardCopy.totalText(big))
        assertEquals(0f, DrawerCardCopy.fraction(HuangerPoints(0.0, 0.0, 0.0)), 0f)
    }

    /** 正式服真实数据(11-11 只读核对)的几种情况:进度条 = 剩余 / 当前有效各桶共发了多少。 */
    @Test fun progressUsesGranted() {
        // 非会员、按周送 500、本周没用:后端 daily 是占位的 1000,改前进度条只有 50%
        val fresh = HuangerPoints(1000.0, 0.0, 500.0, weekly = 500.0, weeklyRemaining = 500.0, granted = 500.0)
        assertEquals(1f, DrawerCardCopy.fraction(fresh), 1e-6f)
        // 同一个人在老后端(没给 granted)也不能拿占位的 daily 当分母
        assertEquals(1f, DrawerCardCopy.fraction(fresh.copy(granted = null)), 1e-6f)
        // 会员(畅享 20000 已用 2409,本周 500 用完,另有不过期 20902),今天用了 403.9:
        // 改前分母 = 剩余 + 今天用掉 = 38896.9 → 99%;改后分母 = 500 + 20000 + 20902 = 41402 → 93%
        val member = HuangerPoints(1000.0, 403.9, 38493.0, member = 17591.0, memberUntil = Long.MAX_VALUE,
            weekly = 500.0, weeklyRemaining = 0.0, granted = 41402.0)
        assertEquals(38493f / 41402f, DrawerCardCopy.fraction(member), 1e-4f)
        assertEquals("共 41,402", DrawerCardCopy.totalText(member))
        // 会员今天没用、但这个月已用了一半:改前恒为 100%
        val half = HuangerPoints(1000.0, 0.0, 10500.0, member = 10000.0, weekly = 500.0, weeklyRemaining = 500.0, granted = 20500.0)
        assertEquals(10500f / 20500f, DrawerCardCopy.fraction(half), 1e-4f)
        // 开户赠送 5000 用掉 89 + 会员 20000 未用
        val signup = HuangerPoints(1000.0, 0.0, 24911.0, signup = 4911.0, member = 20000.0, granted = 25000.0)
        assertEquals(24911f / 25000f, DrawerCardCopy.fraction(signup), 1e-4f)
        // 防御:granted 比剩余还小时按剩余算,不超过 100%
        assertEquals(1f, DrawerCardCopy.fraction(HuangerPoints(0.0, 0.0, 600.0, granted = 500.0)), 1e-6f)
    }

    @Test fun deadline() {
        val dec7 = at(2026, 12, 7)
        assertEquals("会员 2026年12月7日 到期",
            DrawerCardCopy.deadline(HuangerPoints(500.0, 0.0, 9000.0, signup = 100.0, signupExpiresAt = at(2026, 11, 30), memberUntil = dec7), now, z))
        assertEquals("赠送点数 2026年12月7日 到期",
            DrawerCardCopy.deadline(HuangerPoints(500.0, 0.0, 5000.0, today = 100.0, signup = 4900.0, signupExpiresAt = dec7), now, z))
        // 开户送的用完了、或已过期:按天重置
        assertEquals("今天 24:00 重置", DrawerCardCopy.deadline(HuangerPoints(500.0, 0.0, 500.0, signup = 0.0, signupExpiresAt = dec7), now, z))
        assertEquals("今天 24:00 重置", DrawerCardCopy.deadline(HuangerPoints(500.0, 0.0, 500.0, signup = 10.0, signupExpiresAt = at(2026, 11, 1)), now, z))
        // 会员已过期:不当会员
        assertEquals("今天 24:00 重置", DrawerCardCopy.deadline(HuangerPoints(500.0, 0.0, 500.0, memberUntil = at(2026, 11, 1)), now, z))
    }

    /** 侧栏会员卡(定稿):右上角「12/7 到期」,大号数字只写剩余点数。 */
    @Test fun quotaCardCopy() {
        val dec7 = at(2026, 12, 7)
        assertEquals("12/7 到期", DrawerCardCopy.shortDeadline(HuangerPoints(500.0, 0.0, 9000.0, memberUntil = dec7), now, z))
        assertEquals("12/7 到期", DrawerCardCopy.shortDeadline(HuangerPoints(500.0, 0.0, 5000.0, signup = 4900.0, signupExpiresAt = dec7), now, z))
        assertEquals("今天 24:00 重置", DrawerCardCopy.shortDeadline(HuangerPoints(500.0, 0.0, 500.0), now, z))
        assertEquals("40,847", DrawerCardCopy.available(HuangerPoints(500.0, 0.0, 40847.0)))
    }

    @Test fun profileBits() {
        assertEquals("高级会员", DrawerCardCopy.membership(true))
        assertEquals("普通用户", DrawerCardCopy.membership(false))
        assertEquals("138****5678", DrawerCardCopy.placeholderName("13812345678"))
        assertEquals("闲晃用户", DrawerCardCopy.placeholderName(null))
        val t = { code: String, lv: Int -> TrackInfo(code, code, 0, lv, "LV$lv") }
        val m = MembershipInfo(t("total", 5), listOf(t("a", 2), t("b", 3)), featured = listOf("a", "cert", "b", "c"))
        assertEquals(listOf("a" to 2, "cert" to null, "b" to 3), DrawerCardCopy.medals(m))
        assertEquals(emptyList<Pair<String, Int?>>(), DrawerCardCopy.medals(null))
    }

    /** 默认头像按账号固定选,和 RN 的 defaultAvatarIndex 同一算法。 */
    @Test fun defaultAvatarStable() {
        assertEquals(defaultAvatarIndex("acct_1"), defaultAvatarIndex("acct_1"))
        assertEquals(setOf(1, 2, 3), (0 until 60).map { defaultAvatarIndex("acct_$it") }.toSet())
        assertEquals(1, defaultAvatarIndex(""))
    }
}
