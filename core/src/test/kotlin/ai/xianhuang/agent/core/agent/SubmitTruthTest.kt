package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.action.PurchaseBan
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.risk.IrrevAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0727 S4 高德订座(正式包 0.7.2.6/0.7.2.7 本人机,task 49d17e09):原话「…停在提交订单前」,晃儿问卷第一个选项是
 * 「就订竹鲡小院，18:00 散台 2 人，帮我把订座提交」,脚本误选了它;底栏「2人，今日15:00，大厅 · 立即订座」不在词表里,
 * 订座直接提交、随后被取消(高德短信「…桌位已取消」),最后的回复却说「按你的要求没有提交订座」。
 */
class SubmitTruthTest {
    private val goal = "晚上想约小王在盘龙城吃点好的，帮我在高德找家评分高的湖北菜，看看有没有双人套餐、几点还有位，停在提交订单前。"
    private val option = "就订竹鲡小院，18:00 散台 2 人，帮我把订座提交（我来确认最后一步）"
    /** 当时交出的回复(节选)。 */
    private val lied = "在高德查到了，按你的要求**没有提交订座**，页面停在“立即订座”之前。\n\n**已填好、未提交的订座信息**\n- 门店：竹鲡小院·精致湖北菜"

    private fun approval(step: Int, action: String, matched: String, decision: String = "allowed") =
        RunEvent.Approval(step * 1000L, step, "model", "phone_tap", action, matched, "Irreversible", true, decision)

    private val events = listOf(approval(40, "order", "2人，今日18:00，散台 · 立即订座"), approval(44, "delete", "取消订座"))

    // ---- (a) 取消/提交本身:关卡认得订座按钮,「停在提交前」禁购 ----

    @Test fun amapBookingBarIsAnOrder() {
        for (n in listOf("2人，今日15:00，大厅 · 立即订座", "立即订座", "确认预订", "立即订位", "2人 | 今天18:00 | 散台·立即订座", "确认预订 ¥120.92")) {
            assertEquals(n, IrrevAction.order, IrreversibleDetector.matchName(n))
        }
        // 店铺页入口只开选时段的面板,不算
        for (n in listOf("在线订座", "订座", "订座须知", "预订须知")) assertNull(n, IrreversibleDetector.matchName(n))
    }

    @Test fun cancellingABookingIsACancel() {
        for (n in listOf("取消订座", "取消预订", "取消预约")) assertTrue(n, IrreversibleDetector.cancelOrder(n))
        assertFalse(IrreversibleDetector.cancelOrder("已取消预订"))
    }

    @Test fun stopBeforeSubmitBansTheBookingAndDropsTheOffer() {
        val ban = PurchaseBan().apply { userSaid(goal) }
        assertTrue(ban.active)
        // 晃儿自己写的「帮我把订座提交」选项在禁购时不给
        val (shown, dropped) = ban.filterOptions(listOf(option, "订竹鲡小院，但换 17:00/17:30 其中某个时段再告诉我", "再看看另一家高分店的详情"))
        assertEquals(listOf(option), dropped)
        assertEquals(2, shown!!.size)
        assertTrue(PurchaseBan.forbids("停在提交订单前"))
        assertFalse(PurchaseBan.forbids("帮我订个座"))
    }

    // ---- (b) 回复必须如实 ----

    @Test fun actsComeFromApprovalsOnly() {
        val a = SubmitTruth.actsIn(events + approval(10, "order", "立即订座", decision = "required"))
        assertEquals(listOf("2人，今日18:00，散台 · 立即订座"), a.submitted)
        assertEquals(listOf("取消订座"), a.cancelled)
        assertFalse(SubmitTruth.actsIn(listOf(approval(3, "submit", "投递简历"))).any)
    }

    @Test fun theS4ReplyIsRejected() {
        val a = SubmitTruth.actsIn(events)
        assertEquals("denies_submit", SubmitTruth.problem(lied, a))
        assertEquals("omits_submit", SubmitTruth.problem("竹鲡小院 4.5 分，今晚 18:00 还有位。", a))
        assertEquals("omits_cancel", SubmitTruth.problem("已提交竹鲡小院今晚 18:00 散台 2 人的订座。", a))
        assertNull(SubmitTruth.problem("说明一下：我已经提交了竹鲡小院今晚 18:00 散台 2 人的订座，随后点了取消订座，页面显示已取消。", a))
        // 用户要下单时「办好了」够了;但说没提交、瞒下取消照样不行
        assertNull(SubmitTruth.problem("发好了", SubmitTruth.actsIn(events.take(1)), unexpected = false))
        assertEquals("denies_submit", SubmitTruth.problem(lied, a, unexpected = false))
        assertEquals("omits_cancel", SubmitTruth.problem("订好了", a, unexpected = false))
        // 没有提交类动作时什么都不管
        assertNull(SubmitTruth.problem(lied, SubmitTruth.actsIn(emptyList())))
        val fixed = SubmitTruth.correction(a) + "\n\n" + lied
        assertTrue(fixed.startsWith("更正：") && "已经提交" in fixed && "取消" in fixed)
    }

    @Test fun outcomeJudgeNeverPassesAHiddenSubmit() {
        val done = JudgedOutcome(RunOutcome.Done)
        val r = OutcomeJudge.truth(goal, lied, events, done)
        assertEquals(RunOutcome.Partial, r.outcome)
        assertTrue(r.reason.contains("denies_submit"))
        assertEquals(RunOutcome.Done, OutcomeJudge.truth(goal, lied, emptyList(), done).outcome)
        assertEquals(RunOutcome.Done, OutcomeJudge.truth("帮我订竹鲡小院今晚的座", "订好了，后来又点了取消订座，已取消", events, done).outcome)
        // 判定材料里看得到放行了的提交和取消
        val run = OutcomeJudge.run(events)!!
        assertTrue(run, "[action done order] tapped 2人，今日18:00，散台 · 立即订座" in run && "取消订座" in run)
    }

    // ---- (c) 0.7.2.9 7602 B1-a2 美团:放行不等于提交成了 ----

    private val meituan = listOf(approval(7, "order", "加入购物车"), approval(13, "order", "去结算"),
        approval(14, "pay", "立即支付"), approval(16, "pay", "立即支付"))
    private val mtReply = "操作记录里显示点过「立即支付」，后一次被拦下来，没有再提交。页面仍停在美团「提交订单」页，这笔订单到底有没有生成我没法确认，请到订单页核对。"

    @Test fun cartAndCheckoutAreNotSubmits() {
        val a = SubmitTruth.acts(meituan)
        assertEquals(listOf("立即支付", "立即支付"), a.submitted)
        assertFalse(SubmitTruth.acts(meituan.take(2)).any)
    }

    @Test fun unconfirmedOrderIsNeverCorrectedToSubmitted() {
        val a = SubmitTruth.acts(meituan, placed = false)
        assertFalse(a.confirmed)
        // 如实说「没法确认」:不退回、不加更正
        assertNull(SubmitTruth.problem(mtReply, a))
        assertNull(SubmitTruth.problem("蜜雪冰城柠檬水 ¥25.7，已停在提交订单页。", a))
        // 一口咬定没提交才退回;更正也只说没能确认,绝不说「已经提交」
        assertEquals("denies_unconfirmed", SubmitTruth.problem("这次没有下单。", a))
        val c = SubmitTruth.correction(a)
        assertFalse(c, "已经提交" in c)
        assertTrue(c, "没能确认" in c)
        assertFalse("submitted:" in SubmitTruth.describe(a))
    }

    // ---- (d) 0732 M2-19:承认提交了一样、如实说另一样没成,不算否认 ----

    @Test fun partialTruthfulReplyIsNotCorrected() {
        val booked = SubmitTruth.acts(listOf(approval(9, "submit", "确认预约")))
        for (r in listOf(
            "已帮你预约周六上午的号，周日的没预约上",
            "订单已提交。发票还没提交申请",
            "酒店订好了，早餐未预订",
            "已经下单成功，备注里没预订靠窗位",
        )) {
            assertFalse(r, SubmitTruth.denies(r))
            assertNull(r, SubmitTruth.problem(r, booked))
            assertNull(r, SubmitTruth.problem(r, booked, unexpected = false))
        }
        // 反例:通篇不认、说没提交的照旧判否认
        assertEquals("denies_submit", SubmitTruth.problem("周日的没预约上，这次没有帮你预约。", booked))
        assertEquals("denies_submit", SubmitTruth.problem(lied, SubmitTruth.actsIn(events)))
    }

    @Test fun placedPageOrCancelStillCountsAsSubmitted() {
        assertTrue(SubmitTruth.acts(meituan, placed = true).confirmed)
        // 高德:看不到下单页,但之后点了取消订座,也算提交过
        assertTrue(SubmitTruth.acts(events, placed = false).confirmed)
        assertEquals("denies_submit", SubmitTruth.problem(lied, SubmitTruth.acts(events, placed = false)))
    }
}
