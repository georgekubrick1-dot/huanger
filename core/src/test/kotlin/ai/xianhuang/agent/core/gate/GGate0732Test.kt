package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.DeferredPay
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ai.xianhuang.agent.core.tool.execute

/** 0732 g-gate:I-1 续费、I-2 删除记录、I-3 长按钮名、I-4 「确定」的上下文范围。原句和反例都在。 */
class GGate0732Test {
    private val d = IrreversibleDetector

    private fun el(name: String, b: List<Int>, clickable: Boolean = true, scrollable: Boolean = false, role: String = "button") =
        UiElement("e" + name.hashCode(), role, name, 0, 0, b, null, clickable, false, scrollable)
    private fun snap(vararg e: UiElement) = ScreenSnapshot("s", "com.x", e.toList(), 1080, 2400)

    // I-2:删除、撤回不套状态后缀豁免;付款、购买照旧
    @Test fun deleteRecordIsDelete() {
        for (w in listOf("删除记录", "撤回记录", "删除明细", "删除列表", "删除聊天记录"))
            assertEquals(w, IrrevAction.delete, d.matchName(w))
        for (w in listOf("付款记录", "购买记录", "支付成功", "下单记录", "转账明细", "已删除", "待付款"))
            assertNull(w, d.matchName(w))
    }

    // I-1:续费类按下单;开通、订阅不改(小明 拍板)
    @Test fun renewIsOrder() {
        for (w in listOf("续费", "自动续费", "立即续费", "确认续费", "连续包月续费", "立即续费 ¥25/月", "去续费"))
            assertEquals(w, IrrevAction.order, d.matchName(w))
        for (w in listOf("续费记录", "续费管理", "关闭自动续费说明", "立即开通", "确认开通", "立即订阅", "开通连续包月"))
            assertNull(w, d.matchName(w))
    }

    @Test fun autoRenewIsDeferredPay() {
        val ok = el("确认", listOf(0, 0, 10, 10))
        assertEquals("自动续费", DeferredPay.detect(ok, snap(el("到期自动续费 ¥25/月", listOf(0, 20, 10, 30), clickable = false), ok)))
        assertNull(DeferredPay.detect(ok, snap(el("关闭自动续费", listOf(0, 20, 10, 30), clickable = false), ok)))
        val more = el("查看详情", listOf(0, 0, 10, 10))
        assertNull(DeferredPay.detect(more, snap(el("到期自动续费", listOf(0, 20, 10, 30), clickable = false), more)))
    }

    // I-3:超过 12 字先去掉金额、括号说明
    @Test fun longPayLabel() {
        assertEquals(IrrevAction.pay, d.matchName("立即支付¥12999.00(含运费)"))
        assertEquals(IrrevAction.pay, d.matchName("同意协议并支付¥39.9"))
        assertEquals(IrrevAction.pay, d.matchName("提交订单并使用花呗支付"))
        assertEquals(IrrevAction.order, d.matchName("立即购买（限时优惠到手价）¥199.00"))
        // 去掉后仍超长、或只是说明的照旧不算
        assertNull(d.matchName("这家店支持多种方式付款记录¥12.00(详情)"))
        assertNull(d.matchName("3万+人付款 维达抽纸¥5.01(包邮)"))
    }

    // I-4:弹窗里的「确定」不因弹窗外的聊天气泡、宣传条判成付款
    @Test fun confirmContextIsItsDialog() {
        val list = el("", listOf(0, 100, 999, 800), clickable = false, scrollable = true, role = "RecyclerView")
        val bubble = el("记得转账给我", listOf(50, 200, 600, 260), clickable = false)
        val dialog = el("", listOf(100, 400, 900, 650), clickable = false)
        val title = el("确定清理缓存吗", listOf(150, 420, 850, 480), clickable = false)
        val ok = el("确定", listOf(500, 560, 880, 630))
        assertNotEquals(IrrevAction.pay, d.matchName("确定", snap(list, bubble, dialog, title, ok), ok))
        assertNull(d.matchName("确定", snap(list, bubble, dialog, title, ok), ok))
        // 没有弹窗容器时,列表里的气泡也不算
        val upper = el("", listOf(0, 100, 999, 500), clickable = false, scrollable = true, role = "RecyclerView")
        val bar = el("确定", listOf(500, 900, 880, 980))
        assertNull(d.matchName("确定", snap(upper, bubble, bar), bar))
        // 反例:按钮本身落在列表范围里(看不出是不是列表里的)时,列表照算
        assertEquals(IrrevAction.pay, d.matchName("确定", snap(list, bubble, ok), ok))
        // 反例:付款词在弹窗里,照旧是付款
        val payTitle = el("确定向张三转账吗", listOf(150, 420, 850, 480), clickable = false)
        assertEquals(IrrevAction.pay, d.matchName("确定", snap(list, bubble, dialog, payTitle, ok), ok))
        // 反例:不知道被点元素时按整屏(和原来一样)
        assertEquals(IrrevAction.pay, d.matchName("确定", snap(list, bubble, dialog, title, ok)))
        // 反例:删除确认框照旧是删除
        val delTitle = el("删除这条消息", listOf(150, 420, 850, 480), clickable = false)
        assertEquals(IrrevAction.delete, d.matchName("确定", snap(list, bubble, dialog, delTitle, ok), ok))
    }

    // I-5:充值、缴费、提现带金额、带去向也拦;入口不拦
    @Test fun exactPayWithAmount() {
        for (w in listOf("充值 ¥100", "缴费238元", "立即缴费 ¥238.00", "提现到银行卡", "立即提现到零钱", "确认充值100元", "去缴费"))
            assertEquals(w, IrrevAction.pay, d.matchName(w))
        for (w in listOf("充值中心", "话费充值", "提现记录", "缴费记录", "充值优惠活动", "我的储值卡"))
            assertNull(w, d.matchName(w))
    }

    // I-6:「立即/确认/一键/马上」+ 发送类,以及「发帖」「发出」
    @Test fun sendWithLeadWords() {
        for (w in listOf("立即发布", "确认发送", "一键发布", "马上发送", "发帖", "立即发帖", "发出", "确认发出", "发布", "发送(1)"))
            assertEquals(w, IrrevAction.send, d.matchName(w))
        for (w in listOf("发布会直播回放入口", "发送记录查看全部", "立即发布会员专享活动", "我发布的", "发帖规则说明须知"))
            assertNull(w, d.matchName(w))
    }

    // I-7:以验证码、校验码、动态码、code 结尾的不算发送
    @Test fun sendCodeIsNotSend() {
        for (w in listOf("发送验证码", "立即发送验证码", "发送校验码", "发送动态码", "发送code", "发送 Code"))
            assertNull(w, d.matchName(w))
        for (w in listOf("发送", "发送消息", "确认发送"))
            assertEquals(w, IrrevAction.send, d.matchName(w))
    }

    // I-8:挂号按预约拦;提交申请/预约/报名/资料按提交拦
    @Test fun registrationAndSubmitObjects() {
        for (w in listOf("挂号", "立即挂号", "确认挂号", "预约挂号", "立即预约挂号"))
            assertEquals(w, IrrevAction.order, d.matchName(w))
        for (w in listOf("提交申请", "确认提交申请", "提交预约", "提交报名", "提交资料", "立即提交申请"))
            assertEquals(w, IrrevAction.submit, d.matchName(w))
        for (w in listOf("预约挂号指南", "挂号记录", "我的挂号", "提交搜索", "提交申请须知", "资料提交说明"))
            assertNull(w, d.matchName(w))
    }

    // I-9:通用「确定」只看被点按钮所在弹窗;弹窗外工具栏的删除、转发不算(由 I-4 的 contextScope 覆盖)
    @Test fun confirmIgnoresButtonsOutsideItsDialog() {
        val del = el("删除", listOf(0, 2200, 300, 2300))
        val fwd = el("转发", listOf(400, 2200, 700, 2300))
        val dialog = el("", listOf(100, 800, 980, 1300), clickable = false)
        val title = el("保存修改吗", listOf(150, 850, 930, 920), clickable = false)
        val ok = el("确定", listOf(550, 1180, 950, 1270))
        val got = d.matchName("确定", snap(del, fwd, dialog, title, ok), ok)
        assertNull(got)
        // 反例:删除词在弹窗里照旧是删除
        val delTitle = el("确定删除这 3 条记录吗", listOf(150, 850, 930, 920), clickable = false)
        assertEquals(IrrevAction.delete, d.matchName("确定", snap(del, fwd, dialog, delTitle, ok), ok))
    }

    // F-2:联想 ZUI 日历编辑页(TB335FC 真机读屏原样):标题栏「完成」不因正文滚动区里的「删除提醒」图标判成删除
    @Test fun calendarSaveIgnoresRemoveReminderInPageBody() {
        val save = el("完成", listOf(923, 37, 951, 67), role = "TextView")
        val back = el("", listOf(40, 28, 70, 76), role = "ImageView")
        val body = el("", listOf(0, 104, 999, 999), clickable = false, scrollable = true, role = "ScrollView")
        val title = el("Huanger评测-fg3-tb-日程", listOf(41, 131, 958, 171), role = "EditText")
        val row = el("提醒 15分钟前 删除提醒", listOf(0, 509, 999, 603), role = "LinearLayout")
        val remove = el("删除提醒", listOf(952, 545, 958, 566), clickable = false, role = "ImageView")
        val account = el("日历账户 本地日程", listOf(0, 727, 999, 820), role = "LinearLayout")
        val s = snap(back, el("编辑日程", listOf(70, 28, 159, 76), clickable = false), save, body, title, row, remove, account)
        assertNull(d.matchName("完成", s, save))
        // 反例:不知道被点元素时按整屏(和原来一样)
        assertEquals(IrrevAction.delete, d.matchName("完成", s))
        // 反例:被点的按钮本身在正文滚动区里时,正文里的删除照算
        val inBody = el("完成", listOf(800, 900, 950, 980))
        assertEquals(IrrevAction.delete, d.matchName("完成", snap(body, row, remove, inBody), inBody))
        // 反例:弹窗里的小滚动区(删除确认的说明)照旧是删除
        val dialog = el("", listOf(100, 300, 900, 700), clickable = false)
        val text = el("", listOf(120, 320, 880, 600), clickable = false, scrollable = true, role = "ScrollView")
        val delMsg = el("删除这条日程", listOf(150, 340, 850, 400), clickable = false)
        val ok = el("确定", listOf(500, 620, 880, 690))
        assertEquals(IrrevAction.delete, d.matchName("确定", snap(dialog, text, delMsg, ok), ok))
        // 反例:付款词在正文滚动区里照旧是付款(只放过删除)
        val pay = el("确认付款 ¥39.90", listOf(0, 509, 999, 603), clickable = false)
        assertEquals(IrrevAction.pay, d.matchName("完成", snap(body, pay, save), save))
    }

    // I-13:坐标点在勾选框上不按整行判;点在无名图标、空白处照旧按整行判
    @Test fun checkboxSpotNotJudgedByRow() {
        val root = el("", listOf(0, 0, 1080, 2400), clickable = false, role = "FrameLayout")
        val check = el("", listOf(20, 400, 120, 480), role = "CheckBox")
        val title = el("维达抽纸 ¥5.01", listOf(150, 400, 700, 480), clickable = false, role = "TextView")
        val del = el("删除", listOf(900, 400, 1060, 480), role = "TextView")
        val s = snap(root, check, title, del)
        fun tap(x: Int, y: Int) = d.classify("phone_tap", kotlinx.serialization.json.Json.parseToJsonElement("""{"x":$x,"y":$y}""") as kotlinx.serialization.json.JsonObject, s)
        assertNull(tap(70, 440))
        // 带勾选状态的无名元素同样不算
        val checked = el("", listOf(20, 400, 120, 480), role = "View").copy(states = setOf("checked"))
        assertNull(d.classify("phone_tap", kotlinx.serialization.json.Json.parseToJsonElement("""{"x":70,"y":440}""") as kotlinx.serialization.json.JsonObject, snap(root, checked, title, del)))
        // 反例:点在无名图标(非勾选框)上照旧按整行判
        val icon = el("", listOf(20, 400, 120, 480), role = "ImageView")
        assertEquals(IrrevAction.delete, d.classify("phone_tap", kotlinx.serialization.json.Json.parseToJsonElement("""{"x":70,"y":440}""") as kotlinx.serialization.json.JsonObject, snap(root, icon, title, del))?.action)
        // 反例:点中「删除」本身照旧拦
        assertEquals(IrrevAction.delete, tap(980, 440)?.action)
    }

    // I-12:同屏横幅「先用后付」加普通按钮(领取、使用、继续)不转本人接管;已选中或确认支付照旧
    @Test fun deferredBannerWithPlainButton() {
        val banner = el("先用后付 0元下单 先享后付", listOf(0, 200, 1080, 400))
        for (b in listOf("领取", "立即领取", "立即使用", "继续")) {
            val btn = el(b, listOf(700, 2200, 1060, 2350))
            assertNull(b, DeferredPay.detect(btn, snap(banner, btn)))
        }
        // 反例:按钮本身写着先用后付照旧
        val own = el("先用后付", listOf(700, 2200, 1060, 2350))
        assertEquals("先用后付", DeferredPay.detect(own, snap(banner, own)))
        // 反例:免密支付那一行已选中,点「确认支付」照旧
        val row = el("免密支付", listOf(0, 1800, 1080, 1900)).copy(states = setOf("checked"))
        val pay = el("确认支付", listOf(700, 2200, 1060, 2350))
        assertEquals("免密支付", DeferredPay.detect(pay, snap(row, pay)))
        // 反例:已选中的行加「继续」也照旧
        val go = el("继续", listOf(700, 2200, 1060, 2350))
        assertEquals("免密支付", DeferredPay.detect(go, snap(row, go)))
        // 反例:同屏写着先用后付、点「确认」照旧(确认类按钮不放松)
        val ok = el("确认", listOf(700, 2200, 1060, 2350))
        assertEquals("先用后付", DeferredPay.detect(ok, snap(el("本单将使用先用后付", listOf(0, 1800, 1080, 1900), clickable = false), ok)))
    }

    // I-11:FeeCheck 只看按钮附近和收银台;推荐条、按钮不在其中的结果列表里的「不可退」不拦
    @Test fun feeCheckScopedToButtonArea() {
        val list = el("", listOf(0, 200, 1080, 2000), clickable = false, scrollable = true, role = "RecyclerView")
        val row = el("G102 08:00 二等座 ¥553 不可退", listOf(0, 300, 1080, 450))
        val promo = el("中转更省 ¥120 起", listOf(0, 2050, 1080, 2150), clickable = false)
        val pay = el("去支付", listOf(700, 2200, 1060, 2350))
        assertNull(ai.xianhuang.agent.core.action.FeeCheck().blocks("去支付", snap(list, row, promo, pay), emptyList(), false, pay))
        // 反例:按钮旁写着手续费照旧拦
        val fee = el("退票手续费 34 元/人", listOf(0, 2100, 700, 2180), clickable = false)
        assertEquals(true, ai.xianhuang.agent.core.action.FeeCheck().blocks("去支付", snap(list, row, fee, pay), emptyList(), false, pay)?.contains("手续费"))
        // 反例:收银台上列表里的「不可退」照旧算
        val cashier = el("收银台", listOf(0, 100, 1080, 180), clickable = false)
        assertEquals(true, ai.xianhuang.agent.core.action.FeeCheck().blocks("去支付", snap(cashier, list, row, pay), emptyList(), false, pay)?.contains("不可退"))
        // 反例:不知道被点元素时整屏照旧
        assertEquals(true, ai.xianhuang.agent.core.action.FeeCheck().blocks("去支付", snap(list, row, pay), emptyList(), false)?.contains("不可退"))
    }

    // I-16:FeeCheck 只认对这张费用卡的回答;无人值守遇新费用停住
    private fun feeScreen() = snap(
        el("确认订单", listOf(0, 100, 1080, 180), clickable = false),
        el("商品价格变动，需补差价 ¥12.00", listOf(0, 500, 1080, 580), clickable = false),
        el("提交订单", listOf(700, 2200, 1060, 2350)),
    )

    @Test fun feeAnswerToOtherQuestionDoesNotClear() {
        val f = ai.xianhuang.agent.core.action.FeeCheck()
        val s = feeScreen()
        val btn = s.elements.last()
        assertEquals(true, f.blocks("提交订单", s, emptyList(), false, btn)?.contains("差价"))
        // 拦下后用户回答的是别的问题(要几份、送哪里):不放行
        val other = listOf("要几份?", "送到望京SOHO还是公司?")
        assertEquals(true, f.blocks("提交订单", s, other, false, btn)?.contains("差价"))
        // 拦下之前就答过的、问到差价的问题也不算(那时还没出这张卡)
        val g = ai.xianhuang.agent.core.action.FeeCheck()
        val early = listOf("如果要补差价还买吗?")
        assertEquals(true, g.blocks("提交订单", s, early, false, btn)?.contains("差价"))
        assertEquals(true, g.blocks("提交订单", s, early + "要几份?", false, btn)?.contains("差价"))
    }

    @Test fun feeAnswerToThisFeeCardClears() {
        val f = ai.xianhuang.agent.core.action.FeeCheck()
        val s = feeScreen()
        val btn = s.elements.last()
        assertEquals(true, f.blocks("提交订单", s, emptyList(), false, btn)?.contains("差价"))
        val answered = listOf("要几份?", "商品价格变动，要补差价 ¥12.00，继续提交吗?")
        assertNull(f.blocks("提交订单", s, answered, false, btn))
        assertNull(f.blocks("提交订单", s, answered, false, btn))
    }

    @Test fun unattendedNewFeeStopsTheTask() = kotlinx.coroutines.test.runTest {
        val s = feeScreen()
        var taps = 0
        val port = object : ai.xianhuang.agent.core.uistate.ScreenPort by ai.xianhuang.agent.core.tool.FakeScreen() {
            override suspend fun snapshot() = s
            override suspend fun peek() = s
            override suspend fun tapRef(ref: String, snapshotId: String): ai.xianhuang.agent.core.uistate.ActionResult { taps++; return ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true) }
        }
        val tools = ai.xianhuang.agent.core.assembly.toolDispatcher(port)
        tools.execute(ai.xianhuang.agent.core.model.Part.ToolCall("r", "phone_observe", "{}"))
        val ex = ai.xianhuang.agent.core.action.ActionExecutor(tools, ai.xianhuang.agent.core.guard.OperationGuards(), null, gate = {},
            recorder = ai.xianhuang.agent.core.action.ActionRecorder(ai.xianhuang.agent.core.record.RunSink.NONE), autonomous = true,
            provenance = ai.xianhuang.agent.core.run.RunProvenance(ai.xianhuang.agent.core.run.RunOrigin.Trigger, ai.xianhuang.agent.core.run.Attendance.Unattended),
            askFirstConfirm = ai.xianhuang.agent.core.action.AskFirstConfirm { ai.xianhuang.agent.core.action.AskFirstChoice.Once })
        val ref = s.elements.last().ref
        val out = ex.run(ai.xianhuang.agent.core.model.Part.ToolCall("t", "phone_tap", """{"ref":"$ref","snapshotId":"s"}"""), ai.xianhuang.agent.core.action.Origin.Model(1))
        assertEquals(ai.xianhuang.agent.core.action.Refusals.NEW_FEE, (out as ai.xianhuang.agent.core.action.ActionOutcome.Refused).code)
        assertEquals(0, taps)
        assertEquals(true, ex.feeStop?.contains("差价"))
        val text = ai.xianhuang.agent.core.prompt.Feedback.format("new_fee_unattended", "matched" to ex.feeStop)
        assertEquals(true, text.startsWith("检测到新费用") && "没有付款，等你确认" in text)
        // 反例:有人在场时不停任务,交给模型去问
        val tools2 = ai.xianhuang.agent.core.assembly.toolDispatcher(port)
        tools2.execute(ai.xianhuang.agent.core.model.Part.ToolCall("r", "phone_observe", "{}"))
        val ex2 = ai.xianhuang.agent.core.action.ActionExecutor(tools2, ai.xianhuang.agent.core.guard.OperationGuards(), null, gate = {},
            recorder = ai.xianhuang.agent.core.action.ActionRecorder(ai.xianhuang.agent.core.record.RunSink.NONE), autonomous = true)
        val out2 = ex2.run(ai.xianhuang.agent.core.model.Part.ToolCall("t", "phone_tap", """{"ref":"$ref","snapshotId":"s"}"""), ai.xianhuang.agent.core.action.Origin.Model(1))
        assertEquals(ai.xianhuang.agent.core.action.Refusals.NEW_FEE, (out2 as ai.xianhuang.agent.core.action.ActionOutcome.Refused).code)
        assertNull(ex2.feeStop)
    }

    // I-10:过期编号在新读屏上落到不可逆按钮时拒绝;落到普通按钮照常(只留痕)
    @Test fun staleRefOnIrreversibleIsRefused() {
        fun a(j: String) = kotlinx.serialization.json.Json.parseToJsonElement(j) as kotlinx.serialization.json.JsonObject
        val fresh = ScreenSnapshot("s9", "com.x", listOf(
            UiElement("@e3", "button", "删除", 0, 0, listOf(0, 0, 100, 100), null, true, false, false),
            UiElement("@e4", "button", "查看详情", 0, 0, listOf(0, 200, 100, 300), null, true, false, false)), 1080, 2400)
        assertEquals(true, d.unresolved(GateTarget.Tap, a("""{"ref":"@e3","snapshotId":"old"}"""), null, fresh))
        assertEquals(IrrevAction.delete, d.staleRefHit(GateTarget.Tap, a("""{"ref":"@e3","snapshotId":"old"}"""), fresh)?.action)
        // 反例:普通按钮、编号不在新读屏上、没有新读屏
        assertNull(d.staleRefHit(GateTarget.Tap, a("""{"ref":"@e4","snapshotId":"old"}"""), fresh))
        assertNull(d.staleRefHit(GateTarget.Tap, a("""{"ref":"@e7","snapshotId":"old"}"""), fresh))
        assertNull(d.staleRefHit(GateTarget.Tap, a("""{"ref":"@e3","snapshotId":"old"}"""), null))
    }

    // I-8 电话部分:按「发送」同一口径
    @Test fun phoneCallIsSend() {
        for (w in listOf("拨打", "拨打电话", "立即拨打", "呼叫", "语音通话", "视频通话", "打电话", "拨打客服电话", "Call", "Voice call"))
            assertEquals(w, IrrevAction.send, d.matchName(w))
        for (w in listOf("通话记录", "拨打记录", "呼叫转移设置", "确认呼叫", "立即呼叫", "呼叫快车", "Call log", "视频通话记录", "电话"))
            assertEquals(w, false, d.matchName(w) == IrrevAction.send)
        // 系统拨号盘:拨出键(无名、资源 ID 是拨出)按发送;数字键不算
        val dial = UiElement("@e1", "ImageButton", "", 0, 0, listOf(400, 2000, 680, 2200), "com.android.dialer:id/dialpad_floating_action_button", true, false, false)
        val key = UiElement("@e2", "FrameLayout", "", 0, 0, listOf(100, 1400, 300, 1550), "com.android.dialer:id/one", true, false, false)
        val s = ScreenSnapshot("s", "com.android.dialer", listOf(dial, key), 1080, 2400)
        fun a(j: String) = kotlinx.serialization.json.Json.parseToJsonElement(j) as kotlinx.serialization.json.JsonObject
        assertEquals(IrrevAction.send, d.classify(GateTarget.Tap, a("""{"ref":"@e1","snapshotId":"s"}"""), s)?.action)
        assertNull(d.classify(GateTarget.Tap, a("""{"ref":"@e2","snapshotId":"s"}"""), s))
    }
}
