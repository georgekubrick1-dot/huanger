package ai.xianhuang.agent.account

import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import ai.xianhuang.agent.ui.SignupWelcomeCopy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/** 注册送会员「已到账」提醒(0.6.16):只弹一次、到期日、数据源对新旧后端的适配。 */
class SignupWelcomeGateTest {
    @get:Rule val texts = ChineseTexts()

    /** 北京 2026-11-13 20:00。 */
    private val now = 1794571200000L
    private val day = SignupWelcomeGate.DAY_MS

    private fun offer(claimed: Boolean, canClaim: Boolean = false, mode: String? = "auto", claimedAt: Long? = now, days: Int = 30) =
        SignupOffer(canClaim, claimed, 1, days, 9.9, "t", "b", mode = mode, claimedAt = if (claimed) claimedAt else null, endDay = "2026-11-30")

    /** 内存版的本机记录 + 一个照 SignupWelcomePrompt 流程走的小模拟:问到了就记,记过不再问。 */
    private class MemoryStore : SignupWelcomeStore {
        val keys = mutableSetOf<String>()
        override fun shown(accountId: String) = accountId in keys
        override fun markShown(accountId: String) { keys += accountId }
    }

    /** 只给到账、不碰服务端记录的数据源。 */
    private fun src(block: suspend () -> Result<SignupGrant?>) = object : SignupGrantSource {
        override suspend fun current(legacyShownHere: Boolean) = block().map { SignupCheck(it, false) }
    }

    /** 照 SignupWelcomePrompt 走:同一次启动用同一个 flow;「重启」= 新建 flow、同一个本机记录。 */
    private suspend fun enterChat(account: String, store: SignupWelcomeStore, source: SignupGrantSource, at: Long,
        flow: SignupWelcomeFlow = SignupWelcomeFlow(store)): Boolean = flow.enter(account, source, at) != null

    @Test fun `老后端没有字段：同一账号只弹一次，换账号各弹各的，取失败不记下次再问`() = runTest {
        val store = MemoryStore()
        val ok = src { Result.success(SignupWelcomeGate.grant(offer(true), now, null)) }
        assertTrue(enterChat("a", store, ok, now))
        assertFalse(enterChat("a", store, ok, now + 60_000))
        assertFalse(enterChat("a", store, ok, now + day))
        assertTrue(enterChat("b", store, ok, now))
        // 断网:不弹也不记,下一次能弹
        val down = src { Result.failure(RuntimeException("offline")) }
        assertFalse(enterChat("c", store, down, now))
        assertFalse(store.shown("c"))
        assertTrue(enterChat("c", store, ok, now))
        // 没送过的账号:问一次,记下,下次启动(新 flow)数据源只拿到「本机问过」
        var asked = 0
        val none = object : SignupGrantSource {
            override suspend fun current(legacyShownHere: Boolean): Result<SignupCheck> { if (!legacyShownHere) asked++; return Result.success(SignupCheck(null, false)) }
        }
        assertFalse(enterChat("d", store, none, now)); assertFalse(enterChat("d", store, none, now))
        assertEquals(1, asked)
    }

    /** 新后端的 /me/signup-promo:带 showNotice;/me 的 signupNotice 由 [me] 给。记下 notice-shown 调了几次。 */
    private class Server(var show: Boolean?, var me: MeSignupNotice = MeSignupNotice.Unknown) {
        var acks = 0; var offers = 0; var claims = 0
        fun source(base: SignupOffer) = SignupPromoGrantSource(
            offer = { offers++; Result.success(base.copy(showNotice = show)) },
            claim = { claims++; Result.success(SignupClaim(false, 1, null)) },
            memberUntil = { null }, meNotice = { me },
            noticeShown = { acks++; show = if (show == null) null else false
                if (me is MeSignupNotice.Show) me = MeSignupNotice.None; Result.success(Unit) },
        )
    }

    private val newOffer = offer(true).copy(memberEndsAt = 1796354400000L, memberEndDay = "2026-12-05", tier = "lite")

    @Test fun `新后端 showNotice=true：弹并确认一次；重装（本机记录清空）后服务端说不用弹就不弹`() = runTest {
        val server = Server(show = true)
        val store = MemoryStore()
        val flow = SignupWelcomeFlow(store)
        val g = flow.enter("a", server.source(newOffer), now)!!
        assertTrue(g.serverTracked)
        assertEquals("2026-12-05", g.untilDay)
        assertEquals("有效期至 2026 年 12 月 5 日\n会员权益和每月点数已经可以用了", SignupWelcomeCopy.description(g))
        assertEquals(1, server.acks)
        // 同一次启动再进对话页:不再问
        assertNull(flow.enter("a", server.source(newOffer), now + 1))
        assertEquals(1, server.offers)
        // 新后端不写本机老记录
        assertFalse(store.shown("a"))
        // 重装 / 换手机:本机记录是空的,服务端已记弹过 → 不弹
        assertNull(SignupWelcomeFlow(MemoryStore()).enter("a", server.source(newOffer), now + day))
        assertEquals(1, server.acks)
        // 本机老记录说弹过(老版本弹过),但服务端说该弹(例如后台补发的):照服务端弹
        val backfilled = Server(show = true)
        val oldStore = MemoryStore().apply { markShown("b") }
        assertTrue(enterChat("b", oldStore, backfilled.source(newOffer), now))
        assertEquals(1, backfilled.acks)
        // 新后端从不替用户领取
        assertEquals(0, server.claims + backfilled.claims)
    }

    @Test fun `新后端 showNotice=false：不弹、不确认、不领取、不写本机记录`() = runTest {
        val server = Server(show = false)
        val store = MemoryStore()
        assertFalse(enterChat("a", store, server.source(newOffer.copy(canClaim = true, mode = "claim")), now))
        assertEquals(0, server.acks); assertEquals(0, server.claims)
        assertFalse(store.shown("a"))
        // 下次启动服务端改口(补发了):能弹
        server.show = true
        assertTrue(enterChat("a", store, server.source(newOffer), now + day))
        assertEquals(1, server.acks)
    }

    @Test fun `GET me 的 signupNotice：有值就弹不再读 signup-promo，为 null 不弹，没有这个键再看 signup-promo`() = runTest {
        val me = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"signupNotice":{"tier":"lite","tierName":"轻享会员","days":30,"memberEndsAt":1796354400000,"memberEndDay":"2026-12-05","title":"t","body":"b"}}""",
        ) as kotlinx.serialization.json.JsonObject
        val parsed = parseMeSignupNotice(me) as MeSignupNotice.Show
        assertEquals(SignupGrant(30, "lite", null, 1796354400000L, "2026-12-05", serverTracked = true), parsed.grant)
        assertEquals(MeSignupNotice.None, parseMeSignupNotice(kotlinx.serialization.json.Json.parseToJsonElement("""{"signupNotice":null}""") as kotlinx.serialization.json.JsonObject))
        assertEquals(MeSignupNotice.Unknown, parseMeSignupNotice(kotlinx.serialization.json.JsonObject(emptyMap())))

        val server = Server(show = null, me = parsed)
        assertTrue(enterChat("a", MemoryStore(), server.source(newOffer), now))
        assertEquals(0, server.offers); assertEquals(1, server.acks)
        // 确认后 /me 的缓存清成 None:同一次启动换个 flow 也不会再弹
        assertFalse(enterChat("a", MemoryStore(), server.source(newOffer), now))
        assertEquals(0, server.offers)
        // 已到期的不弹也不确认
        val expired = Server(show = null, me = MeSignupNotice.Show(parsed.grant.copy(until = now - 1)))
        assertFalse(enterChat("x", MemoryStore(), expired.source(newOffer), now))
        assertEquals(0, expired.acks)
    }

    @Test fun `接口字段解析：新字段与老后端缺字段`() {
        val j = { t: String -> kotlinx.serialization.json.Json.parseToJsonElement(t) as kotlinx.serialization.json.JsonObject }
        val n = parseSignupOffer(j("""{"canClaim":false,"claimed":true,"granted":true,"days":30,"mode":"auto","tier":"lite","memberEndsAt":1796354400000,"memberEndDay":"2026-12-05","noticeShown":false,"showNotice":true}"""))
        assertEquals(true, n.showNotice); assertEquals(1796354400000L, n.memberEndsAt); assertEquals("2026-12-05", n.memberEndDay)
        val o = parseSignupOffer(j("""{"canClaim":true,"claimed":false,"days":30}"""))
        assertNull(o.showNotice); assertNull(o.memberEndsAt); assertNull(o.memberEndDay)
    }

    @Test fun `过期、太久之前发的、本机弹过都不弹`() {
        val g = SignupWelcomeGate.grant(offer(true), now, null)
        assertTrue(SignupWelcomeGate.shouldShow(g, false, now))
        assertFalse(SignupWelcomeGate.shouldShow(g, true, now))
        assertFalse(SignupWelcomeGate.shouldShow(null, false, now))
        assertTrue(SignupWelcomeGate.shouldShow(g, false, now + SignupWelcomeGate.FRESH_MS))
        assertFalse(SignupWelcomeGate.shouldShow(g, false, now + SignupWelcomeGate.FRESH_MS + 1))
        assertFalse(SignupWelcomeGate.shouldShow(g, false, now + 30 * day))
        // 不知道发放时刻:只看没过期
        assertTrue(SignupWelcomeGate.shouldShow(g.copy(grantedAt = null), false, now + 20 * day))
    }

    @Test fun `到期日：优先会员 endsAt，没有时按发放时刻加天数，按北京日期写`() {
        val endsAt = 1797177600000L // 北京 2026-12-14 00:00
        assertEquals(endsAt, SignupWelcomeGate.grant(offer(true), now, endsAt).until)
        val computed = SignupWelcomeGate.grant(offer(true), now, null)
        assertEquals(now + 30 * day, computed.until)
        assertEquals("2026 年 12 月 13 日", SignupWelcomeCopy.untilDate(computed))
        assertEquals("有效期至 2026 年 12 月 13 日\n会员权益和每月点数已经可以用了", SignupWelcomeCopy.description(computed))
        assertEquals("已送你 30 天轻享会员", SignupWelcomeCopy.name(computed))
        assertEquals("已送你 30 天会员", SignupWelcomeCopy.name(computed.copy(tier = "plus")))
        // 北京 12-13 23:30 到期(UTC 15:30)仍写 13 日
        assertEquals("2026 年 12 月 13 日", SignupWelcomeCopy.untilDate(computed.copy(until = 1797175800000L)))
        val unknown = SignupWelcomeGate.grant(offer(true), null, null)
        assertNull(unknown.until); assertNull(SignupWelcomeCopy.untilDate(unknown))
        assertEquals("会员权益和每月点数已经可以用了", SignupWelcomeCopy.description(unknown))
        // 后端天数为 0 / 没给:按 30
        assertEquals(30, SignupWelcomeGate.grant(offer(true, days = 0), now, null).days)
    }

    @Test fun `数据源：自动发放直接用；老后端领取制替用户领一次；没资格为空`() = runTest {
        var claims = 0
        fun src(o: SignupOffer, already: Boolean = false, endsAt: Long? = null) = SignupPromoGrantSource(
            offer = { Result.success(o) },
            claim = { claims++; Result.success(SignupClaim(already, 1, endsAt)) },
            memberUntil = { null }, now = { now + 5 },
        )
        val auto = src(offer(true)).current().getOrThrow().grant!!
        assertEquals(now, auto.grantedAt); assertEquals(0, claims)
        // 领取制、能领:调一次领取,发放时刻取本机此刻,到期取领取接口回的 endsAt
        val claimed = src(offer(false, canClaim = true, mode = "claim"), endsAt = 1797177600000L).current().getOrThrow().grant!!
        assertEquals(1, claims); assertEquals(now + 5, claimed.grantedAt); assertEquals(1797177600000L, claimed.until)
        // 老后端没给 mode 也按领取制
        assertTrue(src(offer(false, canClaim = true, mode = null)).current().getOrThrow().grant != null)
        assertEquals(2, claims)
        // 没资格 / 活动过了
        assertNull(src(offer(false, canClaim = false)).current().getOrThrow().grant)
        // 自动发放模式却还没到账(异常数据):不替用户领
        assertNull(src(offer(false, canClaim = true, mode = "auto")).current().getOrThrow().grant)
        assertEquals(2, claims)
        // 接口失败:原样失败
        val failing = SignupPromoGrantSource({ Result.failure(HuangerError(404, "no")) }, { error("x") }, { null })
        assertTrue(failing.current().isFailure)
    }

    @Test fun `十种语言都有，天数和日期照填`() {
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt",
            "values-ru", "values-in")
        val g = SignupWelcomeGate.grant(offer(true), now, null)
        val previous = UiText.source
        try {
            val names = folders.map { f ->
                UiText.source = ResFileTexts(f, Locale.ROOT)
                val n = SignupWelcomeCopy.name(g)
                assertTrue(f, n.contains("30"))
                assertTrue(f, SignupWelcomeCopy.description(g).contains("13"))
                n
            }
            assertEquals(folders.size, names.toSet().size)
        } finally {
            UiText.source = previous
        }
    }
}
