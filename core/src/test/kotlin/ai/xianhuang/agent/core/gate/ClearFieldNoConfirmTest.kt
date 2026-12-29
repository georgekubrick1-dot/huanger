package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val XIANYU = "com.taobao.idlefish"

/**
 * 0.7.2.0 线上(11-21 18:06,「iPhone 折叠屏比价」):闲鱼搜索结果页顶上的搜索框是一个可点的 LinearLayout
 * (keyword_container),无障碍名是关键词和框里清空 × 的描述拼起来的「电瓶车二手 删除」。
 * 点框、往框里打字都被当成删除,「删除前也先问我」开着时先问,模型最后出了一张「要你同意:删除」卡。
 * 清空、改写输入框和搜索框里的字是编辑,不论用什么手段都不问;删订单、聊天、清空购物车照旧先问。
 * 元素照搬那次运行 events.jsonl 第 384 行的读屏(树里的 bounds 和资源 ID)。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClearFieldNoConfirmTest {
    private fun e(ref: String, role: String, name: String, b: List<Int>, res: String?, clickable: Boolean, editable: Boolean = false) =
        UiElement(ref, role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, res, clickable, editable, false)

    /** 闲鱼搜索结果页顶栏(真机读屏);[ids] = false 时去掉资源 ID,只看结构。 */
    private fun xianyuBar(ids: Boolean = true, keyword: String = "电瓶车二手"): List<UiElement> {
        fun id(s: String) = if (ids) "$XIANYU:id/$s" else null
        return listOf(
            e("@e1277", "ImageView", "返回", listOf(0, 52, 102, 101), id("search_bar_back"), true),
            e("@e1278", "LinearLayout", "$keyword 删除", listOf(117, 57, 885, 96), id("keyword_container"), true),
            e("@e1279", "TextView", keyword, listOf(141, 66, 311, 87), id("keyword_text"), false),
            e("@e1280", "ImageView", "删除", listOf(311, 63, 369, 90), id("keyword_delete"), true),
            e("@e1281", "ImageView", "图片搜索", listOf(885, 64, 939, 88), id("photo_search"), true),
            e("@e1282", "FrameLayout", "", listOf(898, 52, 999, 101), null, true),
            e("@e1283", "TextView", "九成新雅迪电动车|刚买八个", listOf(30, 400, 480, 430), null, false),
        )
    }

    private fun snap(els: List<UiElement>, id: String = "p29", app: String = XIANYU) = ScreenSnapshot(id, app, els, 1440, 3200)
    private fun a(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
    private fun tap(args: String, s: ScreenSnapshot) = IrreversibleDetector.classify(GateTarget.Tap, a(args), s, s)
    private fun type(args: String, s: ScreenSnapshot) = IrreversibleDetector.classify(GateTarget.Enter, a(args), s, s)

    // ---- 检测器:这次的路径 ----

    @Test fun tapOnTheSearchBoxContainerIsAnEdit() {
        for (ids in listOf(true, false)) {
            val s = snap(xianyuBar(ids))
            assertNull("ids=$ids", tap("""{"ref":"@e1278","snapshotId":"p29"}""", s))
        }
    }

    @Test fun tapOnTheKeywordTextOrBesideItIsAnEdit() {
        for (ids in listOf(true, false)) {
            val s = snap(xianyuBar(ids))
            assertNull("ids=$ids", tap("""{"ref":"@e1279","snapshotId":"p29"}""", s))
            assertNull("ids=$ids", tap("""{"x":228,"y":76,"target":"搜索框里的关键词文字「电瓶车二手」"}""", s))
            assertNull("ids=$ids", tap("""{"x":714,"y":77,"target":"搜索框右侧空白处（“电瓶车二手”文字后的输入区）"}""", s))
            assertNull("ids=$ids", tap("""{"x":460,"y":78}""", s))
        }
    }

    @Test fun tapOnTheClearIconInsideTheBoxIsAnEdit() {
        for (ids in listOf(true, false)) {
            val s = snap(xianyuBar(ids))
            assertNull("ids=$ids", tap("""{"ref":"@e1280","snapshotId":"p29"}""", s))
            assertNull("ids=$ids", tap("""{"x":340,"y":77,"target":"搜索框里的清空 ×"}""", s))
        }
    }

    @Test fun typingIntoTheBoxAtItsPointIsNotADelete() {
        val s = snap(xianyuBar())
        val hit = type("""{"text":"iPhone Duo 512G","x":500,"y":77,"pressEnter":true}""", s)
        assertNotEquals(IrrevAction.delete, hit?.action)
    }

    @Test fun keywordThatItselfSaysDeleteIsStillJustTheBox() {
        // 用户要搜的词就叫「删除订单」:框里的字是搜索词,不是按钮
        val s = snap(xianyuBar(keyword = "删除订单"))
        assertNull(tap("""{"ref":"@e1278","snapshotId":"p29"}""", s))
    }

    @Test fun clearIconInsideAnEditableFieldIsAnEdit() {
        val s = snap(listOf(
            e("@e1", "EditText", "电瓶车二手", listOf(100, 50, 800, 110), null, true, editable = true),
            e("@e2", "ImageView", "删除", listOf(720, 60, 780, 100), null, true),
            e("@e3", "Button", "清除文本", listOf(740, 60, 790, 100), null, true),
        ))
        assertNull(tap("""{"ref":"@e2","snapshotId":"p29"}""", s))
        assertNull(tap("""{"ref":"@e3","snapshotId":"p29"}""", s))
    }

    // ---- 检测器:真的删除照旧拦 ----

    @Test fun realDeletesStillHit() {
        val orders = snap(listOf(
            e("@e1", "TextView", "我的订单", listOf(0, 40, 999, 100), null, false),
            e("@e2", "Button", "删除订单", listOf(700, 400, 900, 450), null, true),
            e("@e3", "Button", "删除聊天", listOf(700, 600, 900, 650), null, true),
            e("@e4", "Button", "清空购物车", listOf(700, 800, 900, 850), null, true),
        ), app = "com.taobao.taobao")
        assertEquals(IrrevAction.delete, tap("""{"ref":"@e2","snapshotId":"p29"}""", orders)?.action)
        assertEquals(IrrevAction.delete, tap("""{"ref":"@e3","snapshotId":"p29"}""", orders)?.action)
        assertEquals(IrrevAction.delete, tap("""{"ref":"@e4","snapshotId":"p29"}""", orders)?.action)
    }

    @Test fun searchHistoryTrashStillHits() {
        // 搜索页的「历史搜索」旁的垃圾桶删的是 App 里的记录,不是框里的字
        val s = snap(xianyuBar() + listOf(
            e("@e9", "LinearLayout", "历史搜索 删除", listOf(0, 150, 999, 200), "$XIANYU:id/search_history_header", true),
            e("@e10", "TextView", "历史搜索", listOf(30, 160, 200, 190), null, false),
            e("@e11", "ImageView", "删除", listOf(930, 160, 980, 190), "$XIANYU:id/search_history_delete", true),
        ))
        assertEquals(IrrevAction.delete, tap("""{"ref":"@e11","snapshotId":"p29"}""", s)?.action)
        assertEquals(IrrevAction.delete, tap("""{"ref":"@e9","snapshotId":"p29"}""", s)?.action)
    }

    @Test fun cartRowDeleteNextToQuantityStillHits() {
        val s = snap(listOf(
            e("@e1", "EditText", "1", listOf(500, 400, 560, 440), null, true, editable = true),
            e("@e2", "Button", "删除", listOf(600, 400, 680, 440), null, true),
        ), app = "com.taobao.taobao")
        assertEquals(IrrevAction.delete, tap("""{"ref":"@e2","snapshotId":"p29"}""", s)?.action)
    }

    // ---- 整条链路:「删除前也先问我」开着 ----

    private class Port(val app: String, val page: List<UiElement>) : ScreenPort {
        val taps = mutableListOf<String>()
        val typed = mutableListOf<String>()
        var clears = 0
        private var reads = 0
        private fun read(id: String) = ScreenSnapshot(id, app, page, 1440, 3200)
        override suspend fun snapshot() = read("s${++reads}")
        override suspend fun peek() = read("p$reads")
        override suspend fun screenshotPng(): ByteArray? = null
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
        override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { typed += text; return ActionResult.Ok() }
        override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult { clears++; return ActionResult.Ok() }
        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
        override suspend fun back() = ActionResult.Ok()
        override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
        override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun listApps() = listOf(app to "App")
    }

    private class Events : RunSink {
        val all = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { all += e }
    }

    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c${++seq}", name, args)
    private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private val observe get() = tools(call("phone_observe"))
    private val done get() = ai.xianhuang.agent.core.testing.answerReply("好了")

    /** 跑一遍,返回 (确认卡事件, 是否停下来等过用户)。 */
    private suspend fun kotlinx.coroutines.test.TestScope.drive(port: Port, sink: Events, vararg replies: ModelReply): Boolean {
        val loop = AgentLoop(FakeModel(*replies), toolDispatcher(port, utterances = UserUtterances()), "BASE", sink = sink,
            confirmations = ConfirmationGate(), askBeforeDelete = { true })
        var waited = false
        val run = async { loop.run("t") }
        repeat(6) {
            advanceUntilIdle()
            if (loop.state.value is TaskState.WaitingConfirmation) { waited = true; loop.answerConfirmation(ConfirmChoice.Once) }
        }
        run.await()
        return waited
    }

    @Test fun xianyuSearchBoxFlowNeverAsks() = runTest {
        val port = Port(XIANYU, xianyuBar()); val sink = Events()
        val waited = drive(port, sink,
            observe,
            tools(call("phone_tap", """{"ref":"@e1278","snapshotId":"s1"}""")),
            tools(call("phone_tap", """{"x":340,"y":77}""")),
            tools(call("phone_clear_text")),
            tools(call("phone_type_text", """{"text":"iPhone Duo 512G","x":500,"y":77}""")),
            done)
        assertFalse(waited)
        assertTrue(sink.all.toString(), sink.all.none { it is RunEvent.Confirmation })
        // 点框、点框里的 × 都点了(坐标按屏幕像素换算)
        assertEquals(port.taps.toString(), "@e1278", port.taps.first())
        assertTrue(port.taps.toString(), port.taps.size >= 2)
        assertEquals(1, port.clears)
        assertEquals(listOf("iPhone Duo 512G"), port.typed)
    }

    @Test fun modelAskingToClearTheSearchBoxGetsNoCard() = runTest {
        val port = Port(XIANYU, xianyuBar()); val sink = Events()
        val ask = tools(call("request_confirmation",
            """{"action":"delete","target":"闲鱼搜索框中已有的关键词「电瓶车二手」","content":"清空搜索框里的旧搜索词「电瓶车二手」，换成 iPhone Duo 512G","app":"$XIANYU"}"""))
        val waited = drive(port, sink, observe, ask, done)
        assertFalse(waited)
        assertTrue(sink.all.toString(), sink.all.none { it is RunEvent.Confirmation })
        val result = sink.all.filterIsInstance<RunEvent.ToolResult>().first { it.tool == "request_confirmation" }
        assertTrue(result.resultJson, "field_edit" in result.resultJson)
        // I-14:没登记同意就不能回「已同意」;回的是「不用申请」
        assertTrue(result.resultJson, "\"approved\":false" in result.resultJson && "\"no_approval_needed\":true" in result.resultJson)
        assertFalse(result.resultJson, "\"approved\":true" in result.resultJson)
    }

    @Test fun deletingAnOrderChatOrEmptyingTheCartStillAsks() = runTest {
        for ((target, content) in listOf(
            "淘宝 我的订单" to "删除这笔已完成的订单",
            "微信 和张三的聊天" to "删除和张三的聊天记录",
            "淘宝购物车" to "清空购物车里的 3 件商品",
            "闲鱼搜索历史" to "删除搜索历史",
        )) {
            val port = Port("com.taobao.taobao", listOf(e("@e1", "Button", "删除订单", listOf(700, 400, 900, 450), null, true)))
            val sink = Events()
            val ask = tools(call("request_confirmation", """{"action":"delete","target":"$target","content":"$content","app":"com.taobao.taobao"}"""))
            val waited = drive(port, sink, observe, ask, done)
            assertTrue(content, waited)
            assertTrue(content, sink.all.any { it is RunEvent.Confirmation })
        }
    }

    @Test fun deleteOrderButtonStillStopsUntilApproved() = runTest {
        val port = Port("com.taobao.taobao", listOf(
            e("@e1", "TextView", "我的订单", listOf(0, 40, 999, 100), null, false),
            e("@e2", "Button", "删除订单", listOf(700, 400, 900, 450), null, true)))
        val sink = Events()
        drive(port, sink, observe, tools(call("phone_tap", """{"ref":"@e2","snapshotId":"s1"}""")),
            tools(call("end_not_done", """{"message":"没做"}""")))
        assertTrue(port.taps.isEmpty())
        assertTrue(sink.all.any { it is RunEvent.Confirmation && it.decision == "required" })
    }
}

class FieldEditDeclaredTest {
    @Test fun fieldTextEditsAreRecognized() {
        assertTrue(FieldEdit.declared(IrrevAction.delete, "闲鱼搜索框中已有的关键词「电瓶车二手」", "清空搜索框里的旧搜索词「电瓶车二手」，换成 iPhone Duo 512G"))
        assertTrue(FieldEdit.declared(IrrevAction.delete, "淘宝搜索栏", "删掉输入框里的旧词"))
        assertTrue(FieldEdit.declared(IrrevAction.other, "京东搜索框", "把关键词改成 iPhone 512G"))
        // 框里原来的词恰好像记录(「订单号」「聊天记录」)也不算:引号里的字不看
        assertTrue(FieldEdit.declared(IrrevAction.delete, "搜索框里的「聊天记录导出」", "清空搜索框"))
    }

    /**
     * 弹窗里的「删除」按钮不是输入框。原话取自 0.7.2.1 荣耀 AGI-AN00 系统时钟(run 20261122-081103-xv6ad1,第 84 行):
     * 「确认框里」被当成「框里」、「闹钟」只在引号里,判成改输入框,回了 approved:true 却没出卡也没登记同意,模型卡死转人工。
     */
    @Test fun aDeleteButtonInsideAConfirmDialogIsNotAFieldEdit() {
        assertFalse(FieldEdit.declared(IrrevAction.delete, "时钟删除确认框里的「删除」按钮",
            "在「是否删除此闹钟？」对话框点「删除」，删掉 09:00「交电费｜每周一」"))
        // 三处各自都够拦:弹窗里的「框里」不算输入框
        assertFalse(FieldEdit.declared(IrrevAction.delete, "确认框里的「删除」", "点它删掉这一条"))
        assertFalse(FieldEdit.declared(IrrevAction.delete, "对话框中的内容", "删除"))
        assertFalse(FieldEdit.declared(IrrevAction.other, "弹框内的选项", "清除"))
        assertFalse(FieldEdit.declared(IrrevAction.delete, "提示框里的「确定」", "删除"))
        // 说到弹窗、按钮就不走这条放行,哪怕同一句里也提了搜索框
        assertFalse(FieldEdit.declared(IrrevAction.delete, "搜索框下方弹窗里的「清空」按钮", "清空"))
        assertFalse(FieldEdit.declared(IrrevAction.delete, "the Delete button in the dialog", "clear the search box"))
        // 记录词在引号里也看(只有框里原来的词除外)
        assertFalse(FieldEdit.declared(IrrevAction.delete, "输入框", "删掉「交电费」这个「闹钟」"))
        assertFalse(FieldEdit.declared(IrrevAction.delete, "搜索框", "清空，然后删除「和张三的聊天」"))
    }

    @Test fun realDeletesAreNot() {
        assertFalse(FieldEdit.declared(IrrevAction.delete, "淘宝 我的订单", "删除这笔已完成的订单"))
        assertFalse(FieldEdit.declared(IrrevAction.delete, "微信 和张三的聊天", "删除聊天记录"))
        assertFalse(FieldEdit.declared(IrrevAction.delete, "淘宝购物车", "清空购物车"))
        assertFalse(FieldEdit.declared(IrrevAction.delete, "闲鱼搜索框下的搜索历史", "清空搜索历史"))
        assertFalse(FieldEdit.declared(IrrevAction.delete, "收货地址", "删除这个地址"))
        assertFalse(FieldEdit.declared(IrrevAction.order, "搜索框", "清空"))
    }

    @Test fun approvalTargetInQuotesMatchesTheScreen() {
        // 用户同意后同一目标又判 mismatch(第 559 行):对象写成一句话、屏上的字在引号里
        val g = ConfirmationGate()
        val s = ScreenSnapshot("s", "com.notes", listOf(
            UiElement("@e1", "text", "雅迪电动车 800元", 500, 100, listOf(0, 80, 999, 120), null, false, false, false),
            UiElement("@e2", "button", "删除", 900, 100, listOf(850, 80, 950, 120), null, true, false, false)), 1080, 2400)
        assertEquals(DeclareResult.Pending, g.declare(ConfirmationRequest(IrrevAction.delete, "我发布的闲置「雅迪电动车」", "删除这条闲置", null, "com.notes"), "com.notes"))
        g.decide(true, 1)
        assertEquals(Permit.Allowed, g.permits(Irreversible(IrrevAction.delete, "删除"), s, 2))
    }
}
