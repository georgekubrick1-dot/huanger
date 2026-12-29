package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.order.DeliveryResult
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.20:开局等目标说明等满 4 秒以后,开局自己还要一两秒(打开 App、关弹窗、拼资料)才发第一次请求。
 * 农场 12-24、12-25(0.7.3.18 包)69 次等满时限,52 次在第一次请求发出之前就写好了,但只读标记、结果卡工具和计划卡片都没跟着补。
 * 这时一次请求都没发,没有缓存可失效,和按时写好的一样全部生效。
 */
class LateSpec07320Test {
    private class Seen(val events: List<RunEvent>, val readOnly: Boolean, val said: String, val loaded: Set<String>)

    /** 目标说明在开局刚说「不等了」之后写好:[json] 是它写的内容,主模型第一次被问到时记下看到了什么。 */
    private fun lateBeforeTheFirstRequest(words: String, json: String): Seen = runBlocking {
        val go = CompletableDeferred<Unit>()
        val events = java.util.Collections.synchronizedList(mutableListOf<RunEvent>())
        val sink = object : RunSink {
            override fun event(e: RunEvent) {
                events += e
                // 开局接着往下走以前,让后台那次写完
                if (e is RunEvent.State && e.name == "task_spec") { go.complete(Unit); Thread.sleep(300) }
            }
        }
        val dispatcher = toolDispatcher(FakeScreen())
        dispatcher.ctx.deferrable += DeliveryResult.TOOL to "订单结果卡"
        dispatcher.ctx.loadedTools -= DeliveryResult.TOOL
        var readOnly = false
        var said = ""
        var loaded = emptySet<String>()
        val main = object : ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                readOnly = dispatcher.ctx.readOnlyTask
                loaded = dispatcher.ctx.loadedTools.toSet()
                said = messages.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
                return answerReply("查到了")
            }
        }
        val spec = object : ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                go.await()
                return answerReply(json)
            }
        }
        withContext(Dispatchers.Default) {
            AgentLoop(main, dispatcher, "B", specJudge = spec, skills = GuideCatalog.loadBundled(), sink = sink).run(words)
        }
        Seen(events.toList(), readOnly, said, loaded)
    }

    private fun List<RunEvent>.state(name: String) = filterIsInstance<RunEvent.State>().filter { it.name == name }.map { it.detail }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun aSpecThatArrivesBeforeTheFirstRequestCountsInFull() {
        val seen = lateBeforeTheFirstRequest("帮我处理一下这件事",
            """{"intent":"read","list":"pick 3","goal":"查明天下午去长沙的三班高铁","tier":"mid","skills":["train-ticket"],"plan":["打开飞猪","按时间看三班"],"eta_minutes":3}""")
        assertEquals(listOf("deferred"), seen.events.state("task_spec"))
        assertEquals(1, seen.events.state("task_spec_late").size)
        assertTrue(seen.said, "查明天下午去长沙的三班高铁" in seen.said && "skill:train-ticket" in seen.said)
        assertTrue("read-only flag follows the spec", seen.readOnly)
        assertEquals(listOf("false->true"), seen.events.state("task_spec_late_readonly"))
        assertTrue(seen.loaded.toString(), DeliveryResult.TOOL in seen.loaded)
        val card = seen.events.filterIsInstance<RunEvent.Plan>().single()
        assertTrue(card.toString(), "按时间看三班" in card.toString())
    }

    @Test fun aLateQuickSpecSendsNoCard() {
        val seen = lateBeforeTheFirstRequest("帮我处理一下这件事", """{"intent":"act","list":"no","goal":"把亮度调高一档","tier":"quick","skills":[]}""")
        assertEquals(1, seen.events.state("task_spec_late").size)
        assertTrue(!seen.readOnly && seen.events.none { it is RunEvent.Plan })
        assertTrue(seen.events.state("task_spec_late_readonly").isEmpty())
    }
}
