package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agent.EffectExpect
import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.agent.EffectLedger
import ai.xianhuang.agent.core.agent.EffectStatus
import ai.xianhuang.agent.core.agent.EffectSwitches
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.STATUS_RECORD
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.Verification
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F3/E B2:不可逆点按进写操作账本(复用 IrreversibleDetector 的判定,不改分类)、屏幕动作带 status、U-12 下单标记改看账本。
 * 每条带原句(按钮上的字)和反例。
 */
class IrreversibleEffectTest {
    @After fun reset() { Rules.overrides = { emptyMap() } }

    private val recorder = ActionRecorder(object : ai.xianhuang.agent.core.record.RunSink {
        override fun event(e: ai.xianhuang.agent.core.record.RunEvent) = Unit
    })

    private fun el(ref: String, name: String, y: Int, clickable: Boolean = true, editable: Boolean = false) =
        UiElement(ref, if (editable) "edit" else if (clickable) "button" else "text", name, 500, y * 24 / 10, listOf(0, y - 40, 999, y + 40), null, clickable, editable, false)

    /** 一屏固定元素;点按、打字的结果可调。 */
    private class Page(val pkg: String, val elements: List<UiElement>, val launcher: Boolean = false) : ScreenPort by FakeScreen() {
        var changed: Boolean? = true
        var taps = 0
        override suspend fun snapshot() = ScreenSnapshot("s1", pkg, elements, 1000, 2400, launcher = launcher)
        override suspend fun peek() = snapshot()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps++; return ActionResult.Ok(changed = changed) }
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult =
            ActionResult.Ok(changed = true, verification = Verification.MATCH)
    }

    private fun tap(id: String, ref: String) = Part.ToolCall(id, "phone_tap", """{"ref":"$ref","snapshotId":"s1"}""")

    private fun read(ledger: EffectLedger, text: String, place: String, afterMs: Long = EffectLedger.SETTLE_MIN_MS + 500) =
        ledger.noteRead(Observation(ObsKind.Read, text, place = Place.app(place), id = 10_000, atMs = ledger.all.last().atMs + afterMs))

    private suspend fun setup(page: Page): Pair<ai.xianhuang.agent.core.tool.ToolDispatcher, ActionExecutor> {
        val tools = toolDispatcher(page)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        return tools to ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true,
            askFirstConfirm = AskFirstConfirm { AskFirstChoice.Once })
    }

    // 原句:打「明天见」后点「发送」→ 一笔 send,期望会话里出现「明天见」;读到气泡才核实,气泡后跟「发送失败」不算
    @Test fun sendTapExpectsTypedTextAndFailedBubbleDoesNotCount() = runTest {
        val page = Page("com.chat", listOf(el("@e1", "输入消息", 2200, clickable = true, editable = true), el("@e2", "发送", 2300)))
        val (tools, e) = setup(page)
        e.run(Part.ToolCall("t", "phone_type_text", """{"ref":"@e1","snapshotId":"s1","text":"明天见"}"""), Origin.Model(1))
        e.run(tap("send", "@e2"), Origin.Model(2))
        val ledger = tools.ctx.effects
        val x = ledger.all.single()
        assertEquals(EffectKind.Send, x.kind)
        assertEquals(EffectExpect.Present("明天见", "com.chat"), x.expect)
        assertEquals(EffectStatus.Dispatched, x.status)
        read(ledger, "张三\n明天见 发送失败", "com.chat")          // 反例:失败的气泡
        assertEquals(EffectStatus.Dispatched, x.status)
        read(ledger, "张三\n明天见", "com.chat")
        assertEquals(EffectStatus.DoneVerified, x.status)
    }

    // 原句:闹钟行「07:30 工作日」上点「删除」→ 一笔 delete,期望那一行的字从这个 App 消失
    @Test fun deleteTapExpectsRowTextAbsent() = runTest {
        val page = Page("com.clock", listOf(el("@e1", "07:30 工作日", 600, clickable = false), el("@e2", "删除", 600).copy(centerX = 900, bounds = listOf(800, 560, 999, 640))))
        val (tools, e) = setup(page)
        e.run(tap("del", "@e2"), Origin.Model(1))
        val x = tools.ctx.effects.all.single()
        assertEquals(EffectKind.Delete, x.kind)
        assertEquals(EffectExpect.Absent("07:30 工作日", "com.clock"), x.expect)
        read(tools.ctx.effects, "闹钟\n08:00 每天", "com.clock")
        assertEquals(EffectStatus.DoneVerified, x.status)
    }

    private fun at(name: String, l: Int, t: Int, r: Int, b: Int, role: String = "text", clickable: Boolean = false, states: Set<String> = emptySet()) =
        UiElement("", role, name, (l + r) / 2, (t + b) * 12 / 10, listOf(l, t, r, b), null, clickable, false, false, states = states)

    private suspend fun deleted(pkg: String, elements: List<UiElement>, key: String): Pair<ai.xianhuang.agent.core.agent.EffectLedger, ai.xianhuang.agent.core.agent.Effect> {
        val page = Page(pkg, elements.mapIndexed { i, e -> e.copy(ref = "@e${i + 1}") })
        val (tools, e) = setup(page)
        e.run(tap("del", page.elements.last { it.name == key }.ref), Origin.Model(1))
        return tools.ctx.effects to tools.ctx.effects.all.single()
    }

    // 07311 s23_R2-alarms 真实控件:多选页底栏「关闭 | 分组 | 全部删除」,以前对象记成「关闭」,底栏一收起就算已确认。
    // 现在取勾着的那一样;日期每行都有、拖动把手和「全选」不算
    @Test fun multiSelectDeleteNamesTheCheckedItemNotTheButtonBesideIt() = runTest {
        val checked = setOf("checked")
        val (ledger, x) = deleted("com.sec.android.app.clockpackage", listOf(
            at("已选中 12 个", 276, 125, 724, 182), at("全选", 72, 308, 161, 349, "CheckBox", states = checked), at("全部", 84, 344, 148, 367),
            at("取消", 824, 309, 947, 368, "Button", true),
            at("回归01", 217, 395, 316, 418), at("回归01, 05:05 , 12月17日, 星期四 ", 72, 431, 161, 472, "CheckBox", states = checked),
            at("05:05", 217, 426, 470, 488), at("12月17日, 周四", 576, 439, 807, 464), at("双击并按住，然后拖动以重新排序。", 839, 431, 928, 472, "Button"),
            at("回归02", 217, 554, 320, 577), at("回归02, 05:12 , 12月17日, 星期四 ", 72, 590, 161, 631, "CheckBox", states = checked),
            at("05:12", 217, 585, 456, 647), at("12月17日, 周四", 576, 598, 807, 623), at("双击并按住，然后拖动以重新排序。", 839, 590, 928, 631, "Button"),
            at("关闭", 28, 923, 324, 999, "Button", true), at("关闭", 127, 966, 224, 990),
            at("分组", 352, 923, 648, 999, "Button", true), at("分组", 451, 966, 548, 990),
            at("全部删除", 676, 923, 972, 999, "Button", true), at("全部删除", 743, 966, 904, 990)), "全部删除")
        assertEquals("回归01, 05:05 , 12月17日, 星期四 等 12 项", x.target)
        // 底栏收起、闹钟还在:没删掉,不算确认;真不见了才算
        read(ledger, "闹钟\n回归01, 05:05 , 12月17日, 星期四\n添加闹钟", "com.sec.android.app.clockpackage")
        assertFalse(x.status == EffectStatus.DoneVerified)
        read(ledger, "闹钟\n添加闹钟\n无闹钟", "com.sec.android.app.clockpackage")
        assertEquals(EffectStatus.DoneVerified, x.status)
    }

    // 07311 vivo_R2-note-rm2、13r_R2-note-rm、熄屏优化-1218 honor_alarm1、07311 honor_CMP-memo-rm 的真实控件:各家多选页底栏
    @Test fun toolbarNeighboursAreNeverTheDeletedThing() = runTest {
        fun bar(vararg names: String, top: Int, w: Int, left: Int = 0) = names.flatMapIndexed { i, n ->
            val l = left + i * w
            listOf(at(n, l, top, l + w, 999, "ImageView", true), at(n, l + w / 3, top + 29, l + 2 * w / 3, 985)) }
        val vivo = listOf(at("已选择1项", 400, 74, 599, 99), at("进入多选模式, 已选中, 复验便签", 0, 259, 999, 383, clickable = true),
            at("复验便签", 172, 282, 350, 309), at("测试一下", 172, 311, 934, 332), at("07:31", 172, 342, 264, 359),
            at("已选中", 67, 308, 117, 334, "CheckBox", true, setOf("checked"))) + bar("置顶", "加密", "删除", "移动", "更多", top = 907, w = 167, left = 83)
        assertEquals("测试一下", deleted("com.android.notes", vivo, "删除").second.target)

        val miui = listOf(at("", 31, 242, 969, 353, clickable = true, states = setOf("selected")), at("复验笔记", 81, 261, 811, 287),
            at("测试一下", 81, 287, 811, 308), at("7:21", 81, 315, 151, 334), at("已选择1项", 66, 116, 436, 164)) +
            bar("设为私密", "置顶", "移动到", "删除", top = 910, w = 219, left = 21)
        assertEquals("复验笔记", deleted("com.miui.notes", miui, "删除").second.target)

        val clock = listOf(at("06:35", 65, 77, 253, 119), at("闹钟 | 只响一次", 65, 119, 794, 143), at("删除闹钟", 837, 83, 967, 141, "CheckBox", true, setOf("checked")),
            at("07:30", 65, 189, 253, 231), at("示例：早上好 | 周一至周五", 65, 231, 794, 255), at("删除闹钟", 837, 195, 967, 254, "CheckBox", true),
            at("已选择 1 项", 152, 18, 431, 50), at("删除", 65, 921, 500, 999, "Button", true), at("全选", 500, 921, 935, 999, "Button", true))
        assertEquals("闹钟 | 只响一次", deleted("com.hihonor.deskclock", clock, "删除").second.target)

        // 荣耀笔记的勾读不出来:不拿旁边的键充数,留作没能确认
        val memo = listOf(at("已选择 1 项", 65, 60, 483, 109), at("对比备忘", 106, 371, 816, 398), at("测试一下", 199, 400, 816, 424)) +
            bar("分享", "移到", "删除", "添加笔记锁", "更多", top = 931, w = 200)
        val (_, x) = deleted("com.hihonor.notepad", memo, "删除")
        assertEquals(EffectExpect.None, x.expect)
        assertEquals("删除", x.target)
    }

    // 反例:左滑出来的删除键旁边那一行能点、比键宽得多,是被删的东西;页上开着的开关(没写勾了几项)不是
    @Test fun aWideRowBesideTheKeyIsTheDeletedThingAndASwitchIsNot() = runTest {
        val swiped = listOf(at("张三 明天见", 0, 300, 760, 390, clickable = true), at("删除", 760, 300, 999, 390, "Button", true))
        assertEquals("张三 明天见", deleted("com.chat", swiped, "删除").second.target)
        val edit = listOf(at("响铃时振动", 60, 500, 940, 560, "Switch", true, setOf("checked")), at("删除闹钟", 60, 900, 940, 960, "Button", true))
        assertEquals(EffectExpect.None, deleted("com.clock", edit, "删除闹钟").second.expect)
    }

    // 复验4 honor_c4b_1 原句:桌面确认框「是否移除“时钟”卡片?」上点「移除」,程序不知道刚长按的是哪一样 → 对象不取按钮那一行的字
    // (那一行后面是整页的合并描述「设置 视频 音乐 … 时钟，卡片」,以前按「这串字不见了」记成已确认删除了整页的东西);
    // 反例:不在桌面上的删除照旧取那一行的字(上一条)
    @Test fun launcherDeleteWithoutKnownItemDoesNotTakeRowText() = runTest {
        val whole = el("@e1", "YOYO 建议，卡片 设置 视频 音乐 应用市场 时钟，卡片 图库", 400, clickable = false).copy(bounds = listOf(0, 60, 999, 800))
        val page = Page("com.launcher", listOf(whole, el("@e2", "移除", 600).copy(centerX = 700, bounds = listOf(520, 560, 900, 640))), launcher = true)
        val (tools, e) = setup(page)
        e.run(tap("del", "@e2"), Origin.Model(1))
        val x = tools.ctx.effects.all.single()
        assertEquals(EffectKind.Delete, x.kind)
        assertEquals(EffectExpect.None, x.expect)
        assertEquals("移除", x.target)
        read(tools.ctx.effects, "设置 视频 音乐 应用市场 图库", "com.launcher")
        assertFalse(x.status == EffectStatus.DoneVerified)
        assertTrue(tools.ctx.effects.handback("第 3 步"), tools.ctx.effects.handback("第 3 步").startsWith("已做成并确认:无\n"))
    }

    // 0.7.3.10 N2 原句:购物车「结算(1)」只是进确认订单页 → 不记下单(以前记成「下单 结算(1)」,结尾显示未确认);
    // 「去结算」「立即购买」「领券购买」同理;反例:「提交订单」照旧记一笔(下一条)
    @Test fun checkoutEntryIsNotAnOrderEntry() = runTest {
        for (label in listOf("结算(1)", "去结算", "立即购买", "领券购买")) {
            val page = Page("com.shop", listOf(el("@e1", "合计 ¥6.8", 2200, clickable = false), el("@e2", label, 2300)))
            val (tools, e) = setup(page)
            e.run(tap("go", "@e2"), Origin.Model(1))
            assertEquals(label, 1, page.taps)
            assertTrue(label, tools.ctx.effects.all.isEmpty())
        }
        assertTrue(PurchaseCommitGuard.entryOnly("结算(1)"))
        assertFalse(PurchaseCommitGuard.entryOnly("提交订单"))
        assertFalse(PurchaseCommitGuard.entryOnly("立即支付"))
    }

    // 原句:「提交订单 ¥27999」→ 一笔 order,期望状态词之一;反例:页面上只有「确认订单」标题不算
    @Test fun submitOrderTapIsAnOrderEntry() = runTest {
        val page = Page("com.shop", listOf(el("@e1", "提交订单 ¥27999", 2300)))
        val (tools, e) = setup(page)
        e.run(tap("buy", "@e1"), Origin.Model(1))
        val x = tools.ctx.effects.all.single()
        assertEquals(EffectKind.Order, x.kind)
        assertTrue(x.expect is EffectExpect.AnyOf)
        read(tools.ctx.effects, "确认订单\n收货地址", "com.shop")
        assertEquals(EffectStatus.Dispatched, x.status)
        read(tools.ctx.effects, "订单已提交\n待发货", "com.shop")
        assertEquals(EffectStatus.DoneVerified, x.status)
    }

    // 反例:普通按钮(「查看价格」)不进账;screen 动作在影子档给模型的结果里没有 status,运行记录里是 dispatched(显式声明)
    @Test fun ordinaryTapIsNotRecordedAndCarriesDispatchedInRecord() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.Shadow) }
        val page = Page("com.shop", listOf(el("@e1", "查看价格", 300)))
        val (tools, e) = setup(page)
        val out = e.run(tap("look", "@e1"), Origin.Model(1)) as ActionOutcome.Ran
        assertTrue(tools.ctx.effects.isEmpty)
        assertNull(out.exec.content["status"]); assertNull(out.exec.content["executed"])
        val f3 = out.exec.record[STATUS_RECORD]!!.jsonObject
        assertEquals("dispatched", f3["status"]!!.jsonPrimitive.content)
        assertNull("显式声明,不是推出来的", f3["status_inferred"])
    }

    // type_text 回读一致 → done_verified(on 档写进结果);回读不一致仍是失败
    @Test fun typeTextReadbackMatchIsVerified() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.On) }
        val tools = toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(verification = Verification.MATCH) })
        val r = tools.execute(Part.ToolCall("t", "phone_type_text", """{"ref":"@e1","snapshotId":"snap1","text":"杨枝甘露"}"""))
        assertEquals("done_verified", r.content["status"]!!.jsonPrimitive.content)
        val miss = toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(verification = Verification.MISMATCH) })
            .execute(Part.ToolCall("t", "phone_type_text", """{"ref":"@e1","snapshotId":"snap1","text":"杨枝甘露"}"""))
        assertEquals(JsonPrimitive(false), miss.content["ok"])
        val unknown = toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(verification = Verification.UNKNOWN) })
            .execute(Part.ToolCall("t", "phone_type_text", """{"ref":"@e1","snapshotId":"snap1","text":"杨枝甘露"}"""))
        assertEquals("dispatched", unknown.content["status"]!!.jsonPrimitive.content)
    }

    // U-12:点了「提交订单」但页面没变化 → on 档不置下单标记;影子档照旧置 true(只记差异);页面变了两档都置 true
    @Test fun orderFlagFollowsLedgerOnlyWhenOn() = runTest {
        for ((tier, changed, expected) in listOf(Triple(Tier.On, false, false), Triple(Tier.Shadow, false, true), Triple(Tier.On, true, true))) {
            Rules.overrides = { mapOf(EffectSwitches.RETIRE_SCENE_GUARDS to tier) }
            val page = Page("com.shop", listOf(el("@e1", "提交订单", 2300))).apply { this.changed = changed }
            val (tools, e) = setup(page)
            e.run(tap("buy", "@e1"), Origin.Model(1))
            assertEquals(1, page.taps)
            assertEquals("$tier changed=$changed", expected, tools.ctx.orderPlacedOrHandedOff)
        }
    }

    @Test fun kindMappingSkipsOther() {
        assertEquals(EffectKind.Pay.wire, IrreversibleEffect.kindOf(ai.xianhuang.agent.core.gate.Irreversible(ai.xianhuang.agent.core.risk.IrrevAction.pay, "确认支付")))
        assertNull(IrreversibleEffect.kindOf(ai.xianhuang.agent.core.gate.Irreversible(ai.xianhuang.agent.core.risk.IrrevAction.other, "继续")))
        assertNull(IrreversibleEffect.kindOf(null))
        assertFalse(IrreversibleEffect.placesOrder(null, ai.xianhuang.agent.core.tool.ToolExecution(kotlinx.serialization.json.JsonObject(emptyMap()))))
    }
}
