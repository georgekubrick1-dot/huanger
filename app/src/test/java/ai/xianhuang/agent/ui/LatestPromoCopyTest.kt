package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.account.PointsPromos
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/**
 * 账号与会员页「最新活动」(0.6.16):注册送会员「至 11 月 30 日」、每周 500 点「至 12 月 31 日」,
 * 各自到北京截止日 23:59:59.999 为止,各自隐藏;两条都过了整块隐藏。
 */
class LatestPromoCopyTest {
    @get:Rule val texts = ChineseTexts()

    /** 北京 2026-11-13 20:00。 */
    private val now = 1794571200000L
    /** 北京 2026-11-30 23:59:59.999,注册送会员最后一刻还显示。 */
    private val signupLastMs = 1796054399999L
    /** 北京 2026-12-31 23:59:59.999,每周点数最后一刻还显示。 */
    private val weeklyLastMs = 1798732799999L

    private val online = HuangerPoints(0.0, 0.0, 500.0, weekly = 500.0, enforced = true, promos = PointsPromos(true, 0.0, 500.0))

    @Test fun `线上口径：注册送会员至 11 月 30 日在前，每周 500 至 12 月 31 日在后`() {
        val l = LatestPromoCopy.lines(online, now)
        assertEquals(listOf("signup-member", "weekly"), l.map { it.key })
        assertEquals("首次注册即送一个月轻享会员", l[0].title)
        assertEquals("至 11 月 30 日", l[0].until)
        assertEquals("每周首次赠送 500 点", l[1].title)
        assertEquals("至 12 月 31 日", l[1].until)
    }

    @Test fun `各自到期各自隐藏：12 月 1 日起只剩每周点数，1 月 1 日起整块隐藏`() {
        assertEquals(1796054400000L, LatestPromoCopy.SIGNUP_END_EXCLUSIVE_MS)
        assertEquals(1798732800000L, LatestPromoCopy.WEEKLY_END_EXCLUSIVE_MS)
        assertEquals(2, LatestPromoCopy.lines(online, signupLastMs - 999).size) // 11-30 23:59:59.000
        assertEquals(2, LatestPromoCopy.lines(online, signupLastMs).size)
        assertEquals(listOf("weekly"), LatestPromoCopy.lines(online, signupLastMs + 1).map { it.key })
        assertEquals("至 12 月 31 日", LatestPromoCopy.lines(online, signupLastMs + 1)[0].until)
        assertEquals(listOf("weekly"), LatestPromoCopy.lines(null, signupLastMs + 1).map { it.key })
        assertEquals(listOf("weekly"), LatestPromoCopy.lines(online, weeklyLastMs).map { it.key })
        assertTrue(LatestPromoCopy.lines(online, weeklyLastMs + 1).isEmpty())
        assertTrue(LatestPromoCopy.lines(null, weeklyLastMs + 1).isEmpty())
        assertTrue(LatestPromoCopy.lines(online, weeklyLastMs + 86_400_000L * 30).isEmpty())
        // 12 月里后端关了每周点数:注册送会员也已过期,整块隐藏
        assertTrue(LatestPromoCopy.lines(online.copy(promos = PointsPromos(true, 0.0, 0.0)), signupLastMs + 1).isEmpty())
    }

    @Test fun `每周点数按后端：数额跟后端走；后端关了不写这条；后端没给用 App 内的 500`() {
        val p800 = online.copy(promos = PointsPromos(true, 0.0, 800.0))
        assertEquals("每周首次赠送 800 点", LatestPromoCopy.lines(p800, now)[1].title)
        assertEquals(listOf("signup-member"), LatestPromoCopy.lines(online.copy(promos = PointsPromos(true, 500.0, 0.0)), now).map { it.key })
        assertEquals(listOf("signup-member"), LatestPromoCopy.lines(online.copy(promos = PointsPromos(false, 0.0, 500.0)), now).map { it.key })
        assertEquals("每周首次赠送 500 点", LatestPromoCopy.lines(online.copy(promos = null), now)[1].title)
        assertEquals("每周首次赠送 500 点", LatestPromoCopy.lines(null, now)[1].title)
    }

    @Test fun `十种语言都有，数额和日期照填`() {
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt",
            "values-ru", "values-in")
        val previous = UiText.source
        try {
            val titles = folders.map { f ->
                UiText.source = ResFileTexts(f, Locale.ROOT)
                val l = LatestPromoCopy.lines(online, now)
                assertEquals(f, 2, l.size)
                assertTrue(f, l[1].title.contains("500"))
                assertTrue(f, l[0].until.contains("30"))
                assertTrue(f, l[1].until.contains("31"))
                l[0].title
            }
            assertEquals(folders.size, titles.toSet().size)
        } finally {
            UiText.source = previous
        }
    }
}
