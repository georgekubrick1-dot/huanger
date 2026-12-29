package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 确认卡「本次任务内都允许」(移植 Mika #1217,ADR 0062):只有不花钱的删除给这一项;选了之后同一 App、同一对象的删除
 * 本任务内不再问,换对象、换 App、任务结束照旧问。花钱的、取消订单、解约永远每次都问。
 */
class TaskWideConfirmTest {
    private val contacts = "com.android.contacts"
    private val shop = "com.taobao.taobao"
    private var reads = 0
    private fun el(name: String, y: Int) = UiElement("@e$y", "TextView", name, 500, y, listOf(0, y - 20, 1000, y + 20), null, true, false, false)
    private fun screen(pkg: String, vararg names: String) =
        ScreenSnapshot("p${++reads}", pkg, names.mapIndexed { i, n -> el(n, 200 + i * 100) }, 1080, 2400)

    private fun del(matched: String = "删除") = Irreversible(IrrevAction.delete, matched)
    private fun req(target: String, content: String, app: String = contacts, action: IrrevAction = IrrevAction.delete, amount: String? = null) =
        ConfirmationRequest(action, target, content, amount, app)

    @Test fun onlyFreeDeletionsOfferTaskWide() {
        assertTrue(ConfirmationGate.taskWide(req("通讯录", "删除联系人 张三")))
        // 花钱的、发送、提交、下单、付款:每次都问
        assertFalse(ConfirmationGate.taskWide(req("美团", "麻辣烫", shop, IrrevAction.order, "¥32")))
        assertFalse(ConfirmationGate.taskWide(req("美团", "麻辣烫", shop, IrrevAction.submit, "¥32")))
        assertFalse(ConfirmationGate.taskWide(req("妈妈", "晚上回家吃饭", shop, IrrevAction.send, "¥0.01")))
        assertFalse(ConfirmationGate.taskWide(req("收银台", "付款", shop, IrrevAction.pay, "¥32")))
        // 写了金额的删除(屏上有应付)、取消订单 / 订座、解约、免密:每次都问
        assertFalse(ConfirmationGate.taskWide(req("购物车", "删除商品", shop, amount = "¥99")))
        assertFalse(ConfirmationGate.taskWide(req("我的订单", "取消订单", shop)))
        assertFalse(ConfirmationGate.taskWide(req("高德订座", "取消预约", shop)))
        assertFalse(ConfirmationGate.taskWide(req("支付设置", "关闭服务 免密支付", shop)))
    }

    @Test fun taskChoiceSkipsLaterDeletesOfTheSameKindUntilReset() {
        val g = ConfirmationGate()
        val first = req("通讯录", "删除联系人 张三")
        assertEquals(DeclareResult.Pending, g.declare(first, contacts, 3, taskWide = true))
        g.decide(ConfirmChoice.Task, 3)
        assertEquals(listOf(first), g.taskGranted)
        // 这一次照旧按一次性同意核对
        assertEquals(Permit.Allowed, g.permits(del(), screen(contacts, "通讯录", "张三", "删除"), 4))
        // 同一 App、同一对象的下一次删除:不用再申报就放行
        assertEquals(Permit.Allowed, g.permits(del(), screen(contacts, "通讯录", "李四", "删除"), 9))
        // 模型又申报了同类:不再弹卡
        assertEquals(DeclareResult.Reused, g.declare(req("通讯录", "删除联系人 王五"), contacts, 10, taskWide = true))
        g.reset()
        assertTrue(g.taskGranted.isEmpty())
        assertEquals(Permit.NoGrant, g.permits(del(), screen(contacts, "通讯录", "李四", "删除"), 11))
    }

    @Test fun anotherObjectAppOrOnceChoiceStillAsks() {
        val g = ConfirmationGate()
        g.declare(req("通讯录", "删除联系人 张三"), contacts, 3, taskWide = true)
        g.decide(ConfirmChoice.Task, 3)
        g.permits(del(), screen(contacts, "通讯录", "张三", "删除"), 4)
        // 换了对象(屏上没有「通讯录」)、换了 App:照旧问
        assertEquals(Permit.NoGrant, g.permits(del(), screen(contacts, "收藏", "李四", "删除"), 6))
        assertEquals(Permit.NoGrant, g.permits(del(), screen("com.tencent.mm", "通讯录", "删除"), 7))
        assertEquals(DeclareResult.Pending, g.declare(req("收藏", "删除收藏的联系人"), contacts, 8, taskWide = true))
        // 只同意这一次:不记成同类都允许
        val once = ConfirmationGate()
        once.declare(req("通讯录", "删除联系人 张三"), contacts, 3, taskWide = true)
        once.decide(ConfirmChoice.Once, 3)
        assertTrue(once.taskGranted.isEmpty())
    }

    @Test fun taskChoiceIsIgnoredWhereTheCardNeverOfferedIt() {
        // 取消订单的卡上没有这一项:界面万一传回 Task,也只算同意这一次
        val g = ConfirmationGate()
        g.declare(req("我的订单", "取消订单", shop), shop, 3, taskWide = true)
        g.decide(ConfirmChoice.Task, 3)
        assertTrue(g.taskGranted.isEmpty())
        // 调用方没给(taskWide = false)的删除同理
        val h = ConfirmationGate()
        h.declare(req("通讯录", "删除联系人 张三"), contacts, 3)
        h.decide(ConfirmChoice.Task, 3)
        assertTrue(h.taskGranted.isEmpty())
    }

    @Test fun taskGrantNeverCoversCancelPaymentOrPayableScreens() {
        val g = ConfirmationGate()
        g.declare(req("我的订单", "删除订单记录", shop), shop, 3, taskWide = true)
        // 「订单」字样的删除不给这一项
        g.decide(ConfirmChoice.Task, 3)
        assertTrue(g.taskGranted.isEmpty())
        val h = ConfirmationGate()
        h.declare(req("收藏夹", "删除收藏的商品", shop), shop, 3, taskWide = true)
        h.decide(ConfirmChoice.Task, 3)
        h.permits(del(), screen(shop, "收藏夹", "删除"), 4)
        // 取消订单、关闭服务的那一下,和屏上有应付金额时:不按同类放行(隔开几步,不算同一次删除的后续确认)
        assertEquals(Permit.NoGrant, h.permits(del("取消订单"), screen(shop, "收藏夹", "取消订单"), 20))
        assertEquals(Permit.NoGrant, h.permits(del("关闭服务"), screen(shop, "收藏夹", "关闭服务"), 30))
        assertEquals(Permit.NoGrant, h.permits(Irreversible(IrrevAction.pay, "确认付款"), screen(shop, "收藏夹", "确认付款"), 40))
        assertEquals(Permit.NoGrant, h.permits(del(), screen(shop, "收藏夹", "实付 ¥99.00", "删除"), 50))
        // 同一处的普通删除照样放行
        assertEquals(Permit.Allowed, h.permits(del(), screen(shop, "收藏夹", "删除"), 60))
    }
}
