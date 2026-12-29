package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.account.PointsPromos
import ai.xianhuang.agent.account.SignupCreditsPromo
import ai.xianhuang.agent.account.parsePoints
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/** 账号与会员页「送点活动」(0.6.15):文案按后端 pointsPromos 动态生成,不写死数额;什么都没开就不显示。 */
class PointsPromoCopyTest {
    @get:Rule val texts = ChineseTexts()

    /** 北京 2026-11-13 20:00;本周日 24 点 = 2026-11-16 00:00 北京。 */
    private val now = 1794571200000L
    private val sundayEnd = 1794758400000L

    private fun me(promos: String?, extra: String = "") = parsePoints(Json.parseToJsonElement(
        """{"points":{"daily":1000,"usedToday":30,"remaining":470,"enforced":true,"weekly":500,"weeklyRemaining":470,
            "weeklyExpiresAt":$sundayEnd,"buckets":{"daily":0,"weekly":470,"member":0,"signup":0}$extra},
            "membership":null${promos?.let { ""","pointsPromos":$it""" } ?: ""}}""",
    ) as JsonObject)!!

    @Test fun `解析 pointsPromos：线上口径每周 500、每日 0、注册活动关`() {
        val p = me("""{"enforced":true,"daily":0,"weekly":500,"signupCredits":null}""")
        assertEquals(PointsPromos(true, 0.0, 500.0, null), p.promos)
        assertEquals(true, p.enforced)
        val lines = PointsPromoCopy.lines(p, now)
        assertEquals(listOf("weekly"), lines.map { it.key })
        assertEquals("每周首次使用送 500 点", lines[0].title)
        assertEquals("每周第一次使用时到账，周日 24 点作废，不结转到下周", lines[0].subtitle)
        assertEquals("本周还剩 470 点 · 11 月 15 日 24:00 作废", lines[0].detail)
        assertEquals("每周送 500 点，周日 24 点清零", MemberCopy.freeGift(p))
    }

    @Test fun `数额跟后端走，不写死 500；本周还没到账时提示首次使用到账`() {
        val p = me("""{"enforced":true,"daily":0,"weekly":800}""").copy(weeklyExpiresAt = null)
        val l = PointsPromoCopy.lines(p, now).single()
        assertEquals("每周首次使用送 800 点", l.title)
        assertEquals("本周第一次使用时到账", l.detail)
        assertEquals("每周送 800 点，周日 24 点清零", MemberCopy.freeGift(p))
        // 作废时刻已过也按还没到账
        assertEquals("本周第一次使用时到账", PointsPromoCopy.lines(me("""{"enforced":true,"daily":0,"weekly":800}"""), sundayEnd + 1).single().detail)
    }

    @Test fun `后端开的是每日点数：写每日版`() {
        val p = me("""{"enforced":true,"daily":300,"weekly":0}""").copy(today = 120.0)
        val l = PointsPromoCopy.lines(p, now).single()
        assertEquals("daily", l.key)
        assertEquals("每天首次使用送 300 点", l.title)
        assertEquals("每天第一次使用时到账，当天 24 点作废", l.subtitle)
        assertEquals("今天还剩 120 点", l.detail)
        assertEquals("每天送 300 点，当天有效", MemberCopy.freeGift(p))
    }

    @Test fun `注册送点数活动在有效期内一并告知；本人的注册点数还剩多少、哪天到期`() {
        val p = me("""{"enforced":true,"daily":0,"weekly":500,
            "signupCredits":{"amount":20000,"validDays":30,"startDay":"2026-11-08","endDay":"2026-11-30"}}""")
            .copy(signup = 19500.0, signupExpiresAt = 1796572800000L) // 北京 2026-12-07 00:00
        val lines = PointsPromoCopy.lines(p, now)
        assertEquals(listOf("weekly", "signup"), lines.map { it.key })
        assertEquals(SignupCreditsPromo(20000.0, 30, "2026-11-08", "2026-11-30"), p.promos!!.signup)
        assertEquals("新用户注册送 20,000 点", lines[1].title)
        assertEquals("活动期间注册的新账号首次登录时到账，30 天内有效", lines[1].subtitle)
        assertEquals("活动截至 11 月 30 日 · 你的注册点数还剩 19,500 点，12 月 6 日到期", lines[1].detail)
        // 结束日不限、本人没有注册点数:不写状态
        val open = me("""{"enforced":true,"daily":0,"weekly":0,"signupCredits":{"amount":500,"validDays":7,"startDay":"","endDay":""}}""")
        val only = PointsPromoCopy.lines(open, now).single()
        assertEquals("新用户注册送 500 点", only.title)
        assertNull(only.detail)
    }

    @Test fun `什么都没开、没开扣点、老后端不知道开没开：不显示`() {
        assertTrue(PointsPromoCopy.lines(me("""{"enforced":true,"daily":0,"weekly":0,"signupCredits":null}"""), now).isEmpty())
        assertEquals("", MemberCopy.freeGift(me("""{"enforced":true,"daily":0,"weekly":0}""")))
        assertTrue(PointsPromoCopy.lines(me("""{"enforced":false,"daily":500,"weekly":500}"""), now).isEmpty())
        assertEquals("", MemberCopy.freeGift(me("""{"enforced":false,"daily":500,"weekly":500}""")))
        assertTrue(PointsPromoCopy.lines(null, now).isEmpty())
        // 老后端:没有 pointsPromos、也没有 enforced → 不显示活动组,会员行照旧
        val old = HuangerPoints(500.0, 0.0, 500.0)
        assertTrue(PointsPromoCopy.lines(old, now).isEmpty())
        assertEquals("每天送 500 点，当天有效", MemberCopy.freeGift(old))
        // 后端有 enforced、没有 pointsPromos:按 points.weekly 推断每周版
        val mid = me(null)
        assertNull(mid.promos)
        assertEquals(listOf("weekly"), PointsPromoCopy.lines(mid, now).map { it.key })
    }

    @Test fun `坏数据不崩：pointsPromos 缺 enforced 当老后端，注册活动缺数额或为 0 不显示`() {
        assertNull(me("""{"daily":0,"weekly":500}""").promos)
        assertNull(me("""{"enforced":true,"daily":0,"weekly":0,"signupCredits":{"validDays":30}}""").promos!!.signup)
        assertNull(me("""{"enforced":true,"daily":0,"weekly":0,"signupCredits":{"amount":0,"validDays":30}}""").promos!!.signup)
    }

    /** 十种界面语言都写了,占位符按英文;复数按各语言的数量词(StringResourcesTest 也会查)。 */
    @Test fun `十种语言都有，数额照填`() {
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt",
            "values-ru", "values-in")
        val previous = UiText.source
        try {
            val titles = folders.map { f ->
                UiText.source = ResFileTexts(f, Locale.ROOT)
                val l = PointsPromoCopy.lines(me("""{"enforced":true,"daily":0,"weekly":500,
                    "signupCredits":{"amount":2000,"validDays":30,"startDay":"","endDay":"2026-11-30"}}"""), now)
                assertEquals(f, 2, l.size)
                assertTrue(f, l[0].title.contains("500"))
                assertTrue(f, l[0].detail!!.contains("470"))
                assertTrue(f, l[1].title.contains("2,000"))
                assertTrue(f, l[1].subtitle.contains("30"))
                l[0].title
            }
            assertEquals(folders.size, titles.toSet().size)
        } finally {
            UiText.source = previous
        }
    }
}
