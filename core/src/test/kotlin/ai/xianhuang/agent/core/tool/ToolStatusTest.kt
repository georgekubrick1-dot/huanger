package ai.xianhuang.agent.core.tool

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F3 换算规则(施工图 2.2):推导表逐条、显式声明优先、旧 JSON 兼容、ok 冻结为「没失败」。 */
class ToolStatusTest {
    private fun j(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    @Test fun inferenceTable() {
        // 原句:ok:false 且 executed:false → refused(c-tools 的 notDoneObj)
        assertEquals(ToolStatusKind.Refused, ToolStatus.infer(j("""{"ok":false,"executed":false,"counts_as_failure":false}""")))
        // ok:false → failed
        assertEquals(ToolStatusKind.Failed, ToolStatus.infer(j("""{"ok":false,"error":"x"}""")))
        // 自核三种写法 → done_verified
        assertEquals(ToolStatusKind.DoneVerified, ToolStatus.infer(j("""{"ok":true,"verified":true}""")))
        assertEquals(ToolStatusKind.DoneVerified, ToolStatus.infer(j("""{"ok":true,"verification":"match"}""")))
        assertEquals(ToolStatusKind.DoneVerified, ToolStatus.infer(j("""{"ok":true,"check":"verified"}""")))
        // 读工具 → done_verified
        assertEquals(ToolStatusKind.DoneVerified, ToolStatus.infer(j("""{"ok":true}"""), readTool = true))
        // 反例:没声明的写工具默认 dispatched,宁可少报成功;闹钟 earlier_alarm_first 不算核实
        assertEquals(ToolStatusKind.Dispatched, ToolStatus.infer(j("""{"ok":true}""")))
        assertEquals(ToolStatusKind.Dispatched, ToolStatus.infer(j("""{"ok":true,"check":"earlier_alarm_first"}""")))
        assertEquals(ToolStatusKind.Dispatched, ToolStatus.infer(j("""{"ok":true,"verification":"mismatch"}""")))
    }

    @Test fun declaredStatusWinsOnlyWithExecuted() {
        val v = ToolStatus.of(verifiedObj("readback", "07:30"))
        assertEquals(ToolStatusKind.DoneVerified, v.kind); assertFalse(v.inferred); assertTrue(v.executed)
        assertEquals(ToolStatusKind.Dispatched, ToolStatus.of(dispatchedObj(null)).kind)
        assertEquals(ToolStatusKind.Partial, ToolStatus.of(partialObj(listOf("a"), listOf("b"))).kind)
        // 反例:别的含义的 status(子任务 phase、业务错误码、草稿)不当结果语义
        assertNull(ToolStatus.declared(j("""{"ok":true,"status":"completed"}""")))
        assertNull(ToolStatus.declared(j("""{"ok":false,"status":"failed"}""")))
        assertEquals(ToolStatusKind.Failed, ToolStatus.of(j("""{"ok":false,"status":"failed"}""")).kind)
        assertEquals(ToolStatusKind.Dispatched, ToolStatus.of(j("""{"ok":true,"status":"draft_opened"}""")).kind)
    }

    @Test fun okIsFrozenToNotFailed() {
        for (k in ToolStatusKind.entries) {
            val s = ToolStatus(k, true, false, false)
            assertEquals(k.name, k == ToolStatusKind.DoneVerified || k == ToolStatusKind.Dispatched || k == ToolStatusKind.Partial, s.notFailed)
        }
        for ((o, kind) in listOf(verifiedObj("r", "w") to true, dispatchedObj(null) to true, partialObj(emptyList(), emptyList()) to true))
            assertEquals(kind, o["ok"].toString() == "true")
    }

    @Test fun oldRecordsStillReadAsBefore() {
        // 0.7.2.8 前的运行记录:只有 ok,executed 跟着 ok 走(切屏、额度行为不变)
        val old = ToolStatus.of(j("""{"ok":true,"changed":true}"""))
        assertEquals(ToolStatusKind.Dispatched, old.kind); assertTrue(old.executed); assertTrue(old.inferred)
        val bad = ToolStatus.of(j("""{"ok":false,"error":"x"}"""))
        assertFalse(bad.executed); assertTrue(bad.countsAsFailure); assertTrue(bad.failedHard)
        val refused = ToolStatus.of(j("""{"ok":false,"executed":false,"counts_as_failure":false}"""))
        assertFalse(refused.countsAsFailure); assertFalse(refused.failedHard)
        assertEquals(ToolStatusKind.Dispatched, ToolStatus.of(j("{}")).kind)
    }

    @Test fun writesDeclaredAsReadAreNotReadTools() {
        assertTrue(listOf("memory_save", "plan_add", "order_followup", "cycle_care").all { it in ToolStatus.WRITES_DESPITE_READ })
    }
}
