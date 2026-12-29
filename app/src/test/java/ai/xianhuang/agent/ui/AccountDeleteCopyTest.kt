package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.DeletionPreview
import ai.xianhuang.agent.account.parseDeletionPreview
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/** 注销最终确认的权益作废提醒(0.6.17,后端 ADR 0054):文案按注销预览的真实数字与状态变化。 */
class AccountDeleteCopyTest {
    @get:Rule val texts = ChineseTexts()

    private val full = DeletionPreview(
        membership = DeletionPreview.Member("premium", "畅享会员", "2027-01-04", 60),
        pointsTotal = 45500.0, pointsPurchased = 5000.0, signupGift = "granted", paidOrders = 2,
    )
    private val nothing = DeletionPreview(null, 0.0, 0.0, "none", 0)
    private fun loaded(p: DeletionPreview) = DeletePreviewState.Loaded(p)

    @Test fun `有会员、点数、新人礼：逐项写明数字，提醒不退款，按钮写放弃权益`() {
        val w = AccountDeleteCopy.warning(loaded(full))
        assertTrue(w, w.startsWith("注销后，你的畅享会员（剩余 60 天）、全部 45,500 点数、新人礼都将作废且不可恢复。"))
        assertTrue(w, w.contains("其中包括购买的 5,000 点。"))
        assertTrue(w, w.contains("已支付的订单不予退款。"))
        assertTrue(w, w.contains("同一手机号注销后重新注册，不会再送新人礼。"))
        assertEquals("放弃权益，确定注销", AccountDeleteCopy.confirmLabel(loaded(full)))
        assertTrue(AccountDeleteCopy.canConfirm(loaded(full)))
    }

    @Test fun `什么都没有：说明不会作废任何权益，不提退款，按钮就是确定注销`() {
        val w = AccountDeleteCopy.warning(loaded(nothing))
        assertTrue(w, w.startsWith("你目前没有会员和点数，注销不会作废任何权益。"))
        assertFalse(w, w.contains("退款"))
        assertFalse(w, w.contains("作废且不可恢复"))
        assertEquals("确定注销", AccountDeleteCopy.confirmLabel(loaded(nothing)))
        assertTrue(AccountDeleteCopy.items(nothing).isEmpty())
    }

    @Test fun `只有一项时单独写；没会员只有点数；会员只剩不到一天按 1 天`() {
        val onlyPoints = nothing.copy(pointsTotal = 320.0)
        assertTrue(AccountDeleteCopy.warning(loaded(onlyPoints)).startsWith("注销后，全部 320 点数将作废且不可恢复。"))
        val onlyMember = nothing.copy(membership = DeletionPreview.Member("lite", "轻享会员", "2026-11-06", 0))
        assertTrue(AccountDeleteCopy.warning(loaded(onlyMember)).startsWith("注销后，你的轻享会员（剩余 1 天）将作废且不可恢复。"))
        // 新人礼还没领(领取制)也算会作废;已作废的不再提
        assertEquals(listOf("新人礼"), AccountDeleteCopy.items(nothing.copy(signupGift = "pending")))
        assertTrue(AccountDeleteCopy.items(nothing.copy(signupGift = "voided")).isEmpty())
        // 什么都不作废但有已付订单:仍提醒不退款
        assertTrue(AccountDeleteCopy.warning(loaded(nothing.copy(paidOrders = 1))).contains("已支付的订单不予退款。"))
        // 没买点数包不写「其中包括购买的」
        assertFalse(AccountDeleteCopy.warning(loaded(full.copy(pointsPurchased = 0.0))).contains("购买的"))
    }

    @Test fun `取预览中不能确认；取不到用通用提醒且按会作废写按钮`() {
        assertFalse(AccountDeleteCopy.canConfirm(DeletePreviewState.Loading))
        assertEquals("正在核对你的会员和点数…", AccountDeleteCopy.warning(DeletePreviewState.Loading))
        val w = AccountDeleteCopy.warning(DeletePreviewState.Failed)
        assertTrue(w, w.startsWith("注销后，你的会员、全部点数、新人礼都将作废且不可恢复，已支付的订单不予退款。"))
        assertEquals("放弃权益，确定注销", AccountDeleteCopy.confirmLabel(DeletePreviewState.Failed))
        assertTrue(AccountDeleteCopy.canConfirm(DeletePreviewState.Failed))
    }

    @Test fun `解析后端预览`() {
        val o = Json.parseToJsonElement(
            """{"membership":{"tier":"premium","tierName":"畅享会员","endsAt":1798732800000,"endDay":"2027-01-04","daysLeft":60},
               "points":{"total":45500,"buckets":{"daily":0,"weekly":500,"member":20000,"signup":20000,"admin":0,"legacy":0,"reward":0,"purchase":5000}},
               "signupGift":{"status":"granted","days":30,"active":true},"paidOrders":2,"refundable":false}""",
        ).jsonObject
        assertEquals(full, parseDeletionPreview(o))
        val empty = Json.parseToJsonElement(
            """{"membership":null,"points":{"total":0,"buckets":{}},"signupGift":{"status":"none","days":null,"active":false},"paidOrders":0,"refundable":false}""",
        ).jsonObject
        assertEquals(nothing, parseDeletionPreview(empty))
    }

    @Test fun `十种语言都有，数字照填，有无权益两种说法不同`() {
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt",
            "values-ru", "values-in")
        val previous = UiText.source
        try {
            val texts = folders.map { f ->
                UiText.source = ResFileTexts(f, Locale.ROOT)
                val w = AccountDeleteCopy.warning(loaded(full))
                assertTrue(f, w.contains("60"))
                assertTrue(f, w.contains("45,500"))
                assertTrue(f, w.contains("5,000"))
                val none = AccountDeleteCopy.warning(loaded(nothing))
                assertTrue(f, none != w)
                assertTrue(f, AccountDeleteCopy.confirmLabel(loaded(full)) != AccountDeleteCopy.confirmLabel(loaded(nothing)))
                w
            }
            assertEquals(folders.size, texts.toSet().size)
        } finally {
            UiText.source = previous
        }
    }
}
