package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * C-4 精准快照退休回归测试:
 * 1. 仍在可见上下文 (visibleReads) 里的 snapshotId 压缩后保持有效，可继续点击。
 * 2. 真正被压缩折出上下文的 snapshotId 退休，返回 ref_expired (ref_expired_compacted)。
 * 3. send() 失败时，不提前污染共享会话的快照状态。
 */
class SelectiveCompactionRetirementTest {
    private class MultiReadScreen : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        var seq = 0
        override suspend fun snapshot(): ScreenSnapshot {
            val id = "p${++seq}"
            return ScreenSnapshot(
                snapshotId = id,
                packageName = "com.example.shop",
                elements = listOf(
                    UiElement("@e1", "Button", "商品详情-${"详情文字".repeat(40)}", 540, 200, listOf(100, 100, 900, 300), null, true, false, false),
                    UiElement("@e2", "Button", "搜索-$id", 540, 400, listOf(100, 350, 900, 450), null, true, false, false),
                ),
                width = 1080,
                height = 2400,
            )
        }
        override suspend fun peek(): ScreenSnapshot = snapshot()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            taps += "$ref@$snapshotId"
            return ActionResult.Ok()
        }
    }

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.firstRef() = this["elements"]!!.jsonArray.first().jsonObject.s("ref")

    @Test fun visibleSnapshotsSurviveCompactionWhileEvictedOnesReturnRefExpiredCompacted() = runTest {
        val screen = MultiReadScreen()
        val d = toolDispatcher(screen, stableRefs = true)
        val r1 = d.execute(Part.ToolCall("c1", "phone_observe", "{}"))
        val r2 = d.execute(Part.ToolCall("c2", "phone_observe", "{}"))
        val r3 = d.execute(Part.ToolCall("c3", "phone_observe", "{}"))
        val sid1 = r1.content.s("snapshotId")
        val sid2 = r2.content.s("snapshotId")
        val sid3 = r3.content.s("snapshotId")
        val ref1 = r1.content.firstRef()
        val ref2 = r2.content.firstRef()
        val ref3 = r3.content.firstRef()

        // 模拟压缩后 sid2 和 sid3 仍在可见上下文中，仅 sid1 被折出
        d.compacted(keepVisible = setOf(sid2, sid3))

        // 被折出的 sid1 必须返回 ref_expired_compacted
        val evictedTap = d.execute(Part.ToolCall("t1", "phone_tap", """{"ref":"$ref1","snapshotId":"$sid1"}""")).content
        assertEquals("ref_expired", evictedTap.s("error"))
        assertTrue("expected compacted message, got: ${evictedTap.s("message")}", "compressed" in evictedTap.s("message"))
        assertTrue(screen.taps.isEmpty())

        // 仍在可见上下文中的 sid2、sid3 必须继续有效
        val ok2 = d.execute(Part.ToolCall("t2", "phone_tap", """{"ref":"$ref2","snapshotId":"$sid2"}""")).content
        assertEquals("true", ok2.s("ok"))
        val ok3 = d.execute(Part.ToolCall("t3", "phone_tap", """{"ref":"$ref3","snapshotId":"$sid3"}""")).content
        assertEquals("true", ok3.s("ok"))
        assertEquals(2, screen.taps.size)
    }

    @Test fun modelCallerRetiresOnlyEvictedSnapshotsAfterSuccessfulCompaction() = runTest {
        val screen = MultiReadScreen()
        val d = toolDispatcher(screen, stableRefs = true)

        val history = mutableListOf(Message(Role.User, listOf(Part.Text("查一下价格")), Author.Huanger))
        val sids = mutableListOf<String>()
        val refs = mutableListOf<String>()
        for (i in 1..6) {
            val call = Part.ToolCall("obs-$i", "phone_observe", "{}")
            val exec = d.execute(call)
            sids += exec.content.s("snapshotId")
            refs += exec.content.firstRef()
            history += Message(Role.Assistant, listOf(call), Author.Huanger)
            history += Message(Role.Tool, listOf(Part.ToolResult(call.id, exec.content.toString(), isError = false)), Author.Huanger)
        }

        val transport = FakeModel(answerReply("done"), contextTokens = 2_000)
        val compactModel = object : ChatModel by transport {
            override val capabilities = transport.capabilities.copy(
                compactionTriggerTokens = 400,
                compactionTargetTokens = 200,
                compactionMinTriggerTokens = 100,
            )
        }
        val events = mutableListOf<RunEvent>()
        val caller = ModelCaller(compactModel, d, null, SpeedFlags.OFF, RetryPolicy.NONE, { events += it }, { 0L })
        caller.reset("")
        caller.ask(history, emptyList(), step = 7)

        assertTrue("compaction should have folded earlier steps", events.any { it is RunEvent.Compressed && it.foldedSteps > 0 })
        val visible = visibleReads(transport.requests.single())
        assertTrue("latest snapshot must stay visible in sent.messages", sids.last() in visible)
        val evictedIdx = sids.indexOfFirst { it !in visible }
        assertTrue("earliest snapshot must be evicted by compaction", evictedIdx >= 0)

        // 1. 被折出的快照调用 phone_tap 必须报 ref_expired (ref_expired_compacted)
        val evictedTap = d.execute(Part.ToolCall("tap-old", "phone_tap", """{"ref":"${refs[evictedIdx]}","snapshotId":"${sids[evictedIdx]}"}""")).content
        assertEquals("ref_expired", evictedTap.s("error"))
        assertTrue("compressed" in evictedTap.s("message"))

        // 2. 仍留在 sent.messages 里的最新快照必须存活、可直接点击
        val latestTap = d.execute(Part.ToolCall("tap-new", "phone_tap", """{"ref":"${refs.last()}","snapshotId":"${sids.last()}"}""")).content
        assertEquals("true", latestTap.s("ok"))
        assertEquals(1, screen.taps.size)
    }

    @Test fun failedSendDoesNotRetireSnapshotsPrematurely() = runTest {
        val screen = MultiReadScreen()
        val d = toolDispatcher(screen, stableRefs = true)
        val history = mutableListOf(Message(Role.User, listOf(Part.Text("查价格")), Author.Huanger))
        val sids = mutableListOf<String>()
        val refs = mutableListOf<String>()
        for (i in 1..6) {
            val call = Part.ToolCall("obs-$i", "phone_observe", "{}")
            val exec = d.execute(call)
            sids += exec.content.s("snapshotId")
            refs += exec.content.firstRef()
            history += Message(Role.Assistant, listOf(call), Author.Huanger)
            history += Message(Role.Tool, listOf(Part.ToolResult(call.id, exec.content.toString(), isError = false)), Author.Huanger)
        }

        val base = FakeModel(answerReply("never"), contextTokens = 2_000)
        val failingModel = object : ChatModel by base {
            override val capabilities = base.capabilities.copy(
                compactionTriggerTokens = 400,
                compactionTargetTokens = 200,
                compactionMinTriggerTokens = 100,
            )
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                throw ModelError.Network(RuntimeException("connection reset"))
            }
        }
        val caller = ModelCaller(failingModel, d, null, SpeedFlags.OFF, RetryPolicy.NONE, {}, { 0L })
        caller.reset("")
        try {
            caller.ask(history, emptyList(), step = 7)
            fail("expected ModelError.Network")
        } catch (_: ModelError.Network) {
            // expected
        }

        // send() 失败后，即使是早期快照和最新快照都不应被提前作废(不报 ref_expired_compacted)
        val tapFirst = d.execute(Part.ToolCall("tap-1", "phone_tap", """{"ref":"${refs.first()}","snapshotId":"${sids.first()}"}""")).content
        assertEquals("true", tapFirst.s("ok"))
        val tapLast = d.execute(Part.ToolCall("tap-last", "phone_tap", """{"ref":"${refs.last()}","snapshotId":"${sids.last()}"}""")).content
        assertEquals("true", tapLast.s("ok"))
        assertEquals(2, screen.taps.size)
    }
}
