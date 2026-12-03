package ai.xianhuang.agent.core.prompt

import ai.xianhuang.agent.core.child.ParallelPurpose
import ai.xianhuang.agent.core.child.PhoneComparisonRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.2 真机:并行子任务的目标里出现「The user's own words this time: {{userWords}}」——
 * 占位符正则只认小写,驼峰名没被填,用户原话没交给子任务。spawn_agent 的 {{maxChars}} 同理。
 */
class CamelPlaceholderTest {
    @Test fun parallelChildGoalCarriesTheUserWords() {
        for (p in ParallelPurpose.entries) {
            val g = PhoneComparisonRequest("com.autonavi.minimap", "查驾车", listOf("同时用高德和小米天气"), purpose = p).goal()
            assertFalse(g, "{{" in g)
            assertTrue(g, "「同时用高德和小米天气」" in g)
        }
    }

    @Test fun camelCaseNamesAreFilled() {
        assertTrue(Prompts.fill("a {{maxChars}} b", mapOf("maxChars" to 9)) == "a 9 b")
    }
}
