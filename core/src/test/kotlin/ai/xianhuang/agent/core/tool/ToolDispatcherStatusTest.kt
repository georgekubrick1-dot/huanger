package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.agent.EffectSwitches
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.rules.LoopRuleRegistry
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 分发器统一换算 status:影子档给模型的结果和以前一样(只进运行记录),on 档才写进结果;五个开关键登记为 shadow。 */
class ToolDispatcherStatusTest {
    @After fun reset() { Rules.overrides = { emptyMap() } }

    private fun tap() = Part.ToolCall("c1", "phone_tap", """{"x":500,"y":500}""")

    // 0.7.2.12 起五个键默认 on(写操作评测 vc144 过门槛),shadow / off 只作回退
    @Test fun switchesAreRegisteredAsOn() {
        for (k in EffectSwitches.ALL) {
            val r = LoopRuleRegistry.byKey[k]
            assertTrue(k, r != null && r.tier == Tier.On && !r.safety && r.counter != null)
            assertEquals(k, Tier.On, Rules.tier(k))
        }
        assertEquals("r2 普查条数扣减 0.7.3.6 删除的 M7-01 与 M8-01 后为 104", 104, LoopRuleRegistry.all.size)
    }

    // B2 起点按自己声明 status(不再是推出来的);B1 合入后打开 App 也自己声明了,推导兜底改用仍按 B0 推导的 memory_save
    // (结果里的 status 是记忆的 active/pending,不是统一返回约定,见 f3e-b4 交付第 5 节)来测
    private fun save() = Part.ToolCall("c2", "memory_save",
        ai.xianhuang.agent.core.memory.saveArgs("preference", "用户点外卖不要香菜", "以后点外卖都不要香菜").toString())

    @Test fun shadowKeepsModelResultUnchanged() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.Shadow) }
        val u = ai.xianhuang.agent.core.memory.UserUtterances().apply { add("以后点外卖都不要香菜") }
        val r = toolDispatcher(FakeScreen(), memory = ai.xianhuang.agent.core.memory.memStore(), utterances = u).execute(save())
        assertTrue("记忆自己的 status 不是统一返回约定: ${r.content}", r.content["status"]?.jsonPrimitive?.content != "dispatched")
        assertTrue(r.content["ok"]!!.jsonPrimitive.content == "true")
        val f3 = r.record[STATUS_RECORD]!!.jsonObject
        assertEquals("dispatched", f3["status"]!!.jsonPrimitive.content)
        assertEquals("true", f3["status_inferred"]!!.jsonPrimitive.content)
        // 点按:影子档给模型的结果里同样没有 status / executed,运行记录里是显式声明的 dispatched
        val t = toolDispatcher(FakeScreen()).execute(tap())
        assertNull(t.content["status"]); assertNull(t.content["executed"])
        val tf = t.record[STATUS_RECORD]!!.jsonObject
        assertEquals("dispatched", tf["status"]!!.jsonPrimitive.content)
        assertNull(tf["status_inferred"])
    }

    // e-on B1:on 档推出的统一 status 不覆盖工具自带的同名业务字段(记忆的 active/pending),只进运行记录
    @Test fun onKeepsToolOwnStatusField() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.On) }
        val u = ai.xianhuang.agent.core.memory.UserUtterances().apply { add("以后点外卖都不要香菜") }
        val r = toolDispatcher(FakeScreen(), memory = ai.xianhuang.agent.core.memory.memStore(), utterances = u).execute(save())
        assertEquals("active", r.content["status"]!!.jsonPrimitive.content)
        val f3 = r.record[STATUS_RECORD]!!.jsonObject
        assertEquals("dispatched", f3["status"]!!.jsonPrimitive.content)
        assertEquals("true", f3["status_inferred"]!!.jsonPrimitive.content)
        // 反例:没有同名字段的工具照旧把推出的 status 写进结果
        assertEquals("dispatched", toolDispatcher(FakeScreen()).execute(tap()).content["status"]!!.jsonPrimitive.content)
    }

    @Test fun onWritesInferredStatusIntoResult() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.On) }
        val r = toolDispatcher(FakeScreen()).execute(tap())
        assertEquals("dispatched", r.content["status"]!!.jsonPrimitive.content)
    }

    // F3/E B7:on 档本任务第一个结果附上 status 说明(status_note),之后不再重复;影子档模型看到的不变
    @Test fun onAddsStatusLegendOnce() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.On) }
        val d = toolDispatcher(FakeScreen())
        val first = d.execute(tap()).content
        val note = first[STATUS_LEGEND]!!.jsonPrimitive.content
        assertTrue(note, "done_verified" in note && "ok true = not failed" in note)
        assertNull(d.execute(Part.ToolCall("c3", "phone_tap", """{"x":10,"y":10}""")).content[STATUS_LEGEND])
        // 反例:影子档没有
        Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.Shadow) }
        assertNull(toolDispatcher(FakeScreen()).execute(tap()).content[STATUS_LEGEND])
    }

    @Test fun offRecordsNothing() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.Off) }
        val r = toolDispatcher(FakeScreen()).execute(tap())
        assertNull(r.content["status"]); assertNull(r.record[STATUS_RECORD])
    }
}
