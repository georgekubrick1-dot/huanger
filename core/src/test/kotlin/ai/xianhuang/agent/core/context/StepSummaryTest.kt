package ai.xianhuang.agent.core.context

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class StepSummaryTest {
    /** 事实和用意按单元截到 100 个:切点落在 emoji 中间时退一格,不以半个代理结尾。 */
    @Test fun clipsWholeCharacters() {
        val long = "x".repeat(99) + "🎉还有"
        val s = StepSummary("g").next("step → done", listOf(buildJsonObject { put("currentApp", long) }), long)
        assertEquals("x".repeat(99) + "…", s.facts["apps visited"]!!.single())
        assertEquals("x".repeat(99) + "…", s.intent)
    }
}
