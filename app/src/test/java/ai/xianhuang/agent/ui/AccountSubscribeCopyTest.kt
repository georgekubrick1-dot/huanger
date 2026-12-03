package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.HuangerInvite
import ai.xianhuang.agent.account.HuangerInvites
import ai.xianhuang.agent.account.MemberQuote
import ai.xianhuang.agent.account.parseInvites
import ai.xianhuang.agent.i18n.ChineseTexts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 0.6.17 邀请码区域(去使用文案、达人已邀/额度)与订阅模块的升级预览文案。 */
class AccountSubscribeCopyTest {
    @get:Rule val texts = ChineseTexts()

    private fun invites(json: String) = parseInvites(Json.parseToJsonElement(json).jsonObject)

    @Test fun `去使用复制邀请码加下载链接，下载地址取后端的，没给用官网下载页`() {
        val inv = invites("""{"items":[{"code":"AB12CD","used":false}],"shareText":"x","kol":false,"downloadUrl":"https://xianhuang.fun/huanger"}""")
        assertEquals("我在用闲晃，邀请码 AB12CD，下载：https://xianhuang.fun/huanger",
            InviteCopy.shareText("AB12CD", InviteCopy.downloadUrl(inv)))
        val old = invites("""{"items":[{"code":"AB12CD","used":false}],"shareText":"x"}""")
        assertEquals("https://xianhuang.fun/huanger", InviteCopy.downloadUrl(old))
        assertEquals("已复制邀请码和下载链接，可粘贴发送给朋友", ai.xianhuang.agent.i18n.tr(ai.xianhuang.agent.R.string.invite_copied))
    }

    @Test fun `达人码后面显示已邀人数和额度，普通用户不显示`() {
        val kol = invites("""{"items":[{"code":"K1","used":false,"usedCount":1,"quota":100},{"code":"K2","used":true,"usedCount":100,"quota":100}],"shareText":"","kol":true}""")
        assertTrue(kol.kol)
        assertEquals("1/100", InviteCopy.kolBadge(kol, kol.items[0]))
        assertEquals("100/100", InviteCopy.kolBadge(kol, kol.items[1]))
        assertEquals("名额已满", InviteCopy.subtitle(kol, kol.items[1]))

        val normal = invites("""{"items":[{"code":"N1","used":false},{"code":"N2","used":true}],"shareText":""}""")
        assertFalse(normal.kol)
        assertNull(InviteCopy.kolBadge(normal, normal.items[0]))
        // 后端万一给了数字但不是达人,也不显示
        assertNull(InviteCopy.kolBadge(HuangerInvites(listOf(HuangerInvite("X", false, 1, 1)), ""), HuangerInvite("X", false, 1, 1)))
        // 达人但老后端没给数字:不显示
        assertNull(InviteCopy.kolBadge(HuangerInvites(emptyList(), "", kol = true), HuangerInvite("X", false)))
    }

    @Test fun `没用掉的码不再写可以邀请一位朋友`() {
        val normal = invites("""{"items":[{"code":"N1","used":false},{"code":"N2","used":true}],"shareText":""}""")
        assertNull(InviteCopy.subtitle(normal, normal.items[0]))
        assertEquals("已使用", InviteCopy.subtitle(normal, normal.items[1]))
    }

    @Test fun `每天 10 个邀请码：底部写今日已用几个，达人和老后端不写`() {
        val inv = invites("""{"items":[{"code":"N1","used":true}],"shareText":"","daily":{"limit":10,"usedToday":3,"resetsAt":1794700800000}}""")
        assertEquals(10, inv.daily?.limit)
        assertTrue(InviteCopy.footer(inv).startsWith("今日已用 3 / 10，明天 0 点恢复\n"))
        val old = invites("""{"items":[],"shareText":""}""")
        assertNull(old.daily)
        assertFalse(InviteCopy.footer(old).contains("今日已用"))
        assertNull(invites("""{"items":[],"shareText":"","kol":true,"daily":null}""").daily)
    }

    private val upgrade = MemberQuote.parse(Json.parseToJsonElement("""
        {"tier":"premium","tierName":"畅享会员","action":"upgrade","priceYuan":90,"creditYuan":19,"payYuan":71,"creditDays":19,
         "capped":false,"lines":[{"tierName":"轻享会员","remainingDays":19,"creditYuan":19,"invoiced":false}],
         "startsAt":1794540000000,"endsAt":1797132000000,"notes":[]}""").jsonObject)

    @Test fun `升级预览明细：价格、剩余天数抵扣、应付，新套餐起止`() {
        assertEquals(listOf("套餐价格" to "90 元", "轻享会员 · 剩余 19 天" to "−19 元", "应付" to "71 元"), SubscribeCopy.quoteRows(upgrade))
        assertEquals(listOf("新套餐 2026-11-13 至 2026-12-13"), SubscribeCopy.quoteNotes(upgrade))
    }

    @Test fun `已开票的原订单：抵扣 0，说明不参与抵扣`() {
        val q = upgrade.copy(creditYuan = 0.0, payYuan = 90.0,
            lines = listOf(MemberQuote.Line("轻享会员", 19, 0.0, true)), notes = listOf("该订单已开票，剩余天数不参与抵扣"))
        assertEquals("71 元".replace("71", "90"), SubscribeCopy.quoteRows(q).last().second)
        assertEquals("轻享会员 · 剩余 19 天" to "已开票，不抵扣", SubscribeCopy.quoteRows(q)[1])
        assertEquals("该订单已开票，剩余天数不参与抵扣", SubscribeCopy.quoteNotes(q).first())
        // 后端没给 notes 也补上
        assertEquals("该订单已开票，剩余天数不参与抵扣", SubscribeCopy.quoteNotes(q.copy(notes = emptyList())).first())
    }

    @Test fun `封顶说明；非升级不出明细`() {
        val capped = upgrade.copy(capped = true, creditYuan = 89.99, payYuan = 0.01)
        assertTrue(SubscribeCopy.quoteNotes(capped).contains("抵扣已达上限，最低支付 0.01 元"))
        assertEquals("0.01 元", SubscribeCopy.quoteRows(capped).last().second)
        assertTrue(SubscribeCopy.quoteRows(upgrade.copy(action = "renew")).isEmpty())
        assertTrue(SubscribeCopy.quoteNotes(null).isEmpty())
    }
}
