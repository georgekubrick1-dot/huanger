package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.MemberOrder
import ai.xianhuang.agent.account.MemberPlan
import ai.xianhuang.agent.account.PayChannel
import ai.xianhuang.agent.account.PurchaseResult
import ai.xianhuang.agent.account.TierBenefits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemberPaySheetTest {
    private val benefits = TierBenefits(1, false, false, false, false, 1000, 0, 1, 1.0)
    private val plan = MemberPlan("lite", "轻享会员", 9.9, 1, benefits)
    private fun order(status: String) = MemberOrder("o1", "lite", "", 9.9, status, status == "paid")

    @Test fun titleAndPriceForNonMember() {
        assertEquals("开通轻享会员", PaySheetCopy.title(null, plan))
        assertEquals("¥9.9", PaySheetCopy.price(plan))
    }

    @Test fun doneUsesPlanNameWhenOrderHasNone() {
        val o = PaySheetCopy.outcome(Result.success(PurchaseResult.Done(order("paid"))), plan)
        assertTrue(o.ok)
        assertEquals("轻享会员已开通", o.title)
    }

    @Test fun pendingCountsAsPaidButWaiting() {
        val o = PaySheetCopy.outcome(Result.success(PurchaseResult.Pending(order("pending"))), plan)
        assertTrue(o.ok)
        assertEquals("支付成功，正在开通", o.title)
    }

    @Test fun cancelledAndErrorsAreNotPaid() {
        val c = PaySheetCopy.outcome(Result.success(PurchaseResult.NotPaid("已取消支付")), plan)
        assertFalse(c.ok)
        assertEquals("已取消支付", c.line)
        val e = PaySheetCopy.outcome(Result.failure(RuntimeException("没有安装微信，暂时无法支付")), plan)
        assertFalse(e.ok)
        assertEquals("没有安装微信，暂时无法支付", e.line)
        assertEquals("请稍后再试", PaySheetCopy.outcome(Result.failure(RuntimeException()), plan).line)
    }

    /**
     * 0.6.16.1 B3(用户拍板):正式服 payChannels 为空时,按钮照常能点、弹窗两个支付方式都能选;
     * 选了以后才说「支付通道接入中」,付款按钮停在那里点不了。运营没开卖也按没接好。不开通任何收款。
     */
    @Test fun noPayChannelSaysChannelPendingOnlyAfterPicking() {
        val none = PaySheetCopy.usableChannels(true, emptyList())
        val rows = PaySheetCopy.channelRows(none, wechatInstalled = true)
        assertTrue(rows.all { it.usable && it.note == null })
        assertEquals(null, PaySheetCopy.pickedNote(null, none))
        assertEquals("支付通道接入中", PaySheetCopy.pickedNote(PayChannel.Wechat, none))
        assertEquals("支付通道接入中", PaySheetCopy.pickedNote(PayChannel.Alipay, none))
        assertEquals("支付通道接入中", PaySheetCopy.payButton(PayChannel.Alipay, 9.9, false, none))
        // 没开卖:有通道也按没接好
        assertEquals("支付通道接入中", PaySheetCopy.pickedNote(PayChannel.Alipay, PaySheetCopy.usableChannels(false, listOf(PayChannel.Alipay))))
        // 接好的照常付
        assertEquals(null, PaySheetCopy.pickedNote(PayChannel.Alipay, listOf(PayChannel.Alipay)))
        assertEquals("支付宝 9.9 元", PaySheetCopy.payButton(PayChannel.Alipay, 9.9, false, listOf(PayChannel.Alipay)))
    }

    /** 0.6.16.1 B5:后端说被同时在线上限挤下线时,登录页明说;老后端没给原因时照旧。 */
    @Test fun kickedByDeviceLimitTellsTheUser() {
        assertEquals("你的账号已在其他设备登录，本机已退出（最多同时 3 台）",
            ai.xianhuang.agent.account.HuangerAccount.signedOutCopy("device_limit", 3))
        assertEquals(ai.xianhuang.agent.account.HuangerAccount.KICKED_NOTE, ai.xianhuang.agent.account.HuangerAccount.signedOutCopy(null, 3))
        assertEquals("你的账号已在PHW110设备登录，本机已退出（最多同时 3 台）",
            ai.xianhuang.agent.account.HuangerAccount.signedOutCopy("device_limit", 3, "PHW110"))
    }
}
