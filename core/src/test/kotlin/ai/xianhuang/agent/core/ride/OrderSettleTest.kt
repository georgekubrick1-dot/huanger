package ai.xianhuang.agent.core.ride

import ai.xianhuang.agent.core.action.McpCancel
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.cap.mcp.McpAnnotations
import ai.xianhuang.agent.core.cap.mcp.McpConnection
import ai.xianhuang.agent.core.cap.mcp.McpContractIdentity
import ai.xianhuang.agent.core.cap.mcp.McpEndpoint
import ai.xianhuang.agent.core.cap.mcp.McpNonPaymentContract
import ai.xianhuang.agent.core.cap.mcp.McpPromptDescriptor
import ai.xianhuang.agent.core.cap.mcp.McpResourceDescriptor
import ai.xianhuang.agent.core.cap.mcp.McpResult
import ai.xianhuang.agent.core.cap.mcp.McpToolDescriptor
import ai.xianhuang.agent.core.cap.mcp.McpTrust
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolInfo
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.1 待修清单第 9 节:MCP 叫车挂单后晃儿反复「调用接口 → 等待 10 秒 → 继续等待司机接单」(63 步没出结果)。
 * 下单类连接工具已挂单就出卡收尾;查询类连着 3 次结果没变也出卡收尾;取消叫车先问用户。
 */
class OrderSettleTest {
    // ---- 纯规则 ----

    private class Info(override val name: String, override val readsOnly: Boolean, override val capability: String? = "mcp:connector-didi",
                       override val verb: Verb = Verb.Interact) : ToolInfo {
        override val batchable = false
        override val routable = false
        override val label: String? = null
    }

    private fun result(text: String, ok: Boolean = true) = buildJsonObject { put("ok", ok); put("text", "<untrusted>\n$text\n</untrusted>") }
    private val none = buildJsonObject { }
    private val rideArgs = buildJsonObject { put("from_name", "三五酒店"); put("to_name", "新苗幼儿园"); put("product", "快车") }

    @Test fun orderToolReportingPendingSettlesWithFullCard() {
        val s = OrderSettle()
        val text = """{"order_id":"DD20261119001","status_text":"已挂单，等待司机接单","estimate_price":"18.5","car_type":"快车",
            "start":{"name":"三五酒店（奥特莱斯店）"},"end":{"name":"新苗幼儿园"}}"""
        val done = s.after("mcp_didi__taxi_create_order", Info("mcp_didi__taxi_create_order", readsOnly = false), true, none, result(text))
        assertNotNull(done); done!!
        assertEquals(OrderSettle.Why.OrderPlaced, done.why)
        val card = done.card!!
        assertTrue(card.pending)
        assertEquals("已挂单，等待司机接单", card.status)
        assertEquals("三五酒店（奥特莱斯店）", card.pickup)
        assertEquals("新苗幼儿园", card.dropoff)
        assertEquals("快车", card.carType)
        assertEquals("约18.5元", card.price)
        assertEquals("DD20261119001", card.orderId)
        // 存进卡片批次再读回来字段不丢
        val back = RideResult.of(RideResult.TYPE, card.toCard("x", null).extra)!!
        assertEquals(card, back)
    }

    @Test fun pendingWordsInPlainTextAndArgsStillMakeACard() {
        for (t in listOf("订单已提交，正在为您呼叫附近司机，订单号: TX12345", "叫车成功 等待应答 预估 23 元", "Order placed, waiting for a driver")) {
            val done = OrderSettle().after("mcp_x__call_car", Info("mcp_x__call_car", readsOnly = false), true, rideArgs, result(t))
            assertNotNull(t, done)
            assertEquals(t, "三五酒店", done!!.card!!.pickup)
            assertEquals(t, "快车", done.card!!.carType)
        }
        assertEquals("TX12345", OrderSettle().after("mcp_x__call_car", Info("mcp_x__call_car", false), true, rideArgs,
            result("订单已提交，正在为您呼叫附近司机，订单号: TX12345"))!!.card!!.orderId)
    }

    @Test fun failuresCancellationsScreenToolsAndPlainWritesDoNotSettle() {
        val order = Info("mcp_didi__taxi_create_order", readsOnly = false)
        assertNull(OrderSettle().after(order.name, order, true, none, result("下单失败：等待接单超时")))
        assertNull(OrderSettle().after(order.name, order, true, none, result("订单已取消")))
        assertNull(OrderSettle().after(order.name, order, true, none, result("已挂单", ok = false)))
        // 不是连接工具(核心工具、手机屏幕上的)不管
        assertNull(OrderSettle().after("phone_tap", Info("phone_tap", false, capability = null, verb = Verb.Tap), false, none, result("等待接单")))
        assertNull(OrderSettle().after(order.name, null, true, none, result("等待接单")))
        // 只读查询一次看到「等待接单」不算挂单(那是查询,走下面的连着不变)
        val q = Info("mcp_didi__taxi_query_order", readsOnly = true)
        assertNull(OrderSettle().after(q.name, q, true, none, result("等待司机接单")))
        // 和下单、打车都无关的写操作说「已提交」不算
        val note = Info("mcp_notes__save_note", readsOnly = false)
        assertNull(OrderSettle().after(note.name, note, true, none, result("已提交")))
    }

    // ---- 0732 M2-23:只说「已提交」不等于叫到了车 ----

    @Test fun submittedWordsOnlyGiveAnUnconfirmedCardAndDoNotEndTheRound() {
        val order = Info("mcp_didi__taxi_create_order", readsOnly = false)
        // 只有「已提交 / 下单成功」:待确认卡,不当挂单
        for (t in listOf("""{"msg":"订单已提交"}""", """{"order":"下单成功","errorCode":0}""")) {
            val d = OrderSettle().after(order.name, order, true, rideArgs, result(t))
            assertNotNull(t, d)
            assertEquals(t, OrderSettle.Why.Unconfirmed, d!!.why)
            assertEquals(t, OrderSettle.UNCONFIRMED_STATUS, d.card!!.status)
        }
        // 「预估价已提交,请确认后下单」根本没下单
        assertNull(OrderSettle().after(order.name, order, true, rideArgs, result("""{"msg":"预估价已提交,请确认后下单"}""")))
        // 反例:看得出挂单、等接单的照旧收尾
        assertEquals(OrderSettle.Why.OrderPlaced,
            OrderSettle().after(order.name, order, true, rideArgs, result("订单已提交，正在为您呼叫附近司机"))!!.why)
        assertEquals(OrderSettle.Why.OrderPlaced,
            OrderSettle().after(order.name, order, true, rideArgs, result("""{"status":"等待接单","errorCode":0}"""))!!.why)
    }

    @Test fun sameQueryThreeTimesUnchangedSettlesEvenWithWaitsBetween() {
        val s = OrderSettle()
        val q = Info("mcp_didi__taxi_query_order", readsOnly = true)
        val args = buildJsonObject { put("order_id", "DD1") }
        val text = """{"order_id":"DD1","status":"等待司机接单","price":"约18元"}"""
        assertNull(s.after(q.name, q, true, args, result(text)))
        // 中间的等待不打断
        assertNull(s.after("wait", Info("wait", true, capability = null, verb = Verb.Wait), true, none, result("waited")))
        assertNull(s.after(q.name, q, true, args, result(text)))
        val done = s.after(q.name, q, true, args, result(text))
        assertNotNull(done)
        assertEquals(OrderSettle.Why.Unchanged, done!!.why)
        assertEquals("DD1", done.card!!.orderId)
        assertTrue(done.card!!.pending)
    }

    @Test fun changedResultOrOtherArgsRestartTheCount() {
        val s = OrderSettle()
        val q = Info("mcp_didi__taxi_query_order", readsOnly = true)
        val a1 = buildJsonObject { put("order_id", "DD1") }
        val a2 = buildJsonObject { put("order_id", "DD2") }
        assertNull(s.after(q.name, q, true, a1, result("等待司机接单")))
        assertNull(s.after(q.name, q, true, a1, result("等待司机接单")))
        assertNull(s.after(q.name, q, true, a2, result("等待司机接单")))  // 别的订单另算
        assertNull(s.after(q.name, q, true, a1, result("司机距您 2 公里")))  // 变了:重新数
        assertNull(s.after(q.name, q, true, a1, result("司机距您 2 公里")))
        assertNotNull(s.after(q.name, q, true, a1, result("司机距您 2 公里")))
        // 不像打车的查询也收尾,只是不出打车卡
        val w = Info("mcp_wx__get_job_status", readsOnly = true)
        val s2 = OrderSettle()
        repeat(2) { assertNull(s2.after(w.name, w, true, none, result("processing"))) }
        val d = s2.after(w.name, w, true, none, result("processing"))
        assertNotNull(d); assertNull(d!!.card)
    }

    @Test fun mcpCancelToolsAreRecognisedButNotTheirQueries() {
        for (n in listOf("mcp_didi__taxi_cancel_order", "mcp_x__cancelRide", "mcp_x__cancel", "mcp_x__order_cancel")) assertTrue(n, McpCancel.cancels(n))
        for (n in listOf("mcp_didi__taxi_query_order", "mcp_x__cancel_reasons", "mcp_x__get_cancel_fee", "mcp_x__create_order")) assertFalse(n, McpCancel.cancels(n))
        assertNull(McpCancel.hit("mcp_didi__taxi_cancel_order", null, none))  // 不是连接工具
        assertEquals("取消订单 DD1", McpCancel.hit("mcp_didi__taxi_cancel_order", "mcp:x", buildJsonObject { put("order_id", "DD1") })!!.matched)
    }

    // ---- 整条循环 ----

    private class Didi : McpEndpoint {
        override val serverId = "didi"
        override val instructions: String? = null
        private val obj = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("order_id", buildJsonObject { put("type", "string") }) })
        }
        val create = McpToolDescriptor("taxi_create_order", "Create a ride order", obj, McpAnnotations(readOnlyHint = false))
        val query = McpToolDescriptor("taxi_query_order", "Query ride order", obj, McpAnnotations(readOnlyHint = true))
        val cancel = McpToolDescriptor("taxi_cancel_order", "Cancel ride order", obj, McpAnnotations(readOnlyHint = false))
        val calls = mutableListOf<String>()
        override fun tools() = listOf(create, query, cancel)
        override fun resources() = emptyList<McpResourceDescriptor>()
        override fun prompts() = emptyList<McpPromptDescriptor>()
        override suspend fun call(name: String, arguments: JsonObject): McpResult {
            calls += name
            return when (name) {
                "taxi_create_order" -> McpResult("""{"order_id":"DD9","status_text":"已挂单，等待司机接单","estimate_price":"18.5","car_type":"快车","start":{"name":"三五酒店"},"end":{"name":"新苗幼儿园"}}""")
                "taxi_query_order" -> McpResult("""{"order_id":"DD9","status":"等待司机接单"}""")
                else -> McpResult("""{"ok":true}""")
            }
        }
        override suspend fun readResource(uri: String) = McpResult("")
        override suspend fun getPrompt(name: String, arguments: JsonObject) = McpResult("")
    }

    private class Port : RideCardPort {
        val batches = mutableListOf<BizCardBatch>()
        override fun runId() = "turn-1"
        override fun saveMap(png: ByteArray): String? = null
        override fun publish(batch: BizCardBatch) { batches += batch }
    }

    private fun dispatcher(d: Didi, port: Port) = toolDispatcher(FakeScreen(), conversationId = "c1", rideCards = port,
        runSpec = RunSpec(RunId("r"), "帮我叫车", "c1"),
        mcpServers = listOf(McpConnection(d, trust = McpTrust.TrustAnnotations, nonPaymentContracts = d.tools().map { t ->
            McpNonPaymentContract(McpContractIdentity("stdio", "controlled-test-package", "didi", "1", "test-v1"), d, t, permitsArguments = { true })
        })))

    private fun name(t: ai.xianhuang.agent.core.tool.ToolDispatcher, raw: String) =
        t.definitions().map { it.name }.firstOrNull { it.endsWith(raw) } ?: t.index.names.first { it.endsWith(raw) }

    private fun call(n: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("c-$n-${args.hashCode()}", n, args)), StopReason.ToolUse, null)
    private fun sink(events: MutableList<RunEvent>) = object : RunSink { override fun event(e: RunEvent) { events += e } }

    @Test fun placedRideEndsTheRoundWithACardInsteadOfWaitLoop() = runTest {
        val d = Didi(); val port = Port(); val t = dispatcher(d, port)
        val create = name(t, "taxi_create_order")
        // 挂单后收尾那一问不再给查询、等待工具;模型直接回答
        val model = FakeModel(call(create), answerReply("已帮你叫车，正在等司机接单，订单号 DD9。"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(model, t, "BASE", sink = sink(events)).run("帮我从三五酒店叫个快车去新苗幼儿园")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(listOf("taxi_create_order"), d.calls)  // 挂单之后不再查询、不再等
        assertTrue("收尾那一问只给放弃: ${model.offeredTools.last()}", model.offeredTools.last().none { it.endsWith("taxi_query_order") || it == "wait" })
        assertTrue(events.any { it is RunEvent.State && it.name == "order_settled" })
        val card = RideResult.of(RideResult.TYPE, port.batches.single().items.single().extra)!!
        assertTrue(card.pending); assertEquals("DD9", card.orderId); assertEquals("快车", card.carType)
    }

    @Test fun repeatedUnchangedQueryStopsAfterThree() = runTest {
        val d = Didi(); val port = Port(); val t = dispatcher(d, port)
        val query = name(t, "taxi_query_order")
        val q = call(query, """{"order_id":"DD9"}""")
        val w = call("wait", """{"seconds":10}""")
        val model = FakeModel(q, w, q, w, q, answerReply("订单 DD9 还在等司机接单。"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(model, t, "BASE", sink = sink(events)).run("帮我叫个快车去新苗幼儿园，订单 DD9 等司机接单了就告诉我")
        val results = events.filterIsInstance<RunEvent.ToolResult>().map { it.tool + " " + it.resultJson.take(160) }
        assertTrue("$end $results", end is TaskState.Succeeded)
        assertEquals(results.toString(), 3, d.calls.count { it == "taxi_query_order" })
        assertEquals(1, port.batches.size)
    }

    @Test fun cancellingTheRideAsksFirst() = runTest {
        val d = Didi(); val port = Port(); val t = dispatcher(d, port)
        val cancel = name(t, "taxi_cancel_order")
        val model = FakeModel(call(cancel, """{"order_id":"DD9"}"""), answerReply("取消前要先经过你同意。"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        AgentLoop(model, t, "BASE", sink = sink(events), confirmations = ConfirmationGate()).run("帮我取消叫车订单 DD9")
        assertFalse("没同意就不能真的取消: ${d.calls}", "taxi_cancel_order" in d.calls)
        assertTrue(events.filterIsInstance<RunEvent.ToolResult>().any { "confirmation_required" in it.resultJson })
    }
}
