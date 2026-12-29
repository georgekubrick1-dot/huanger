package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.knowledge.GuideInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class GuideRecommenderTest {
    /** 索引里每份技能的说明截到 DESCRIPTION_MAX 个单元:切点落在 emoji 中间时退一格,不以半个代理结尾。 */
    @Test fun anIndexedDescriptionIsNotCutInsideAnEmoji() {
        val long = GuideInfo("skill", "s", "S", "d".repeat(GuideRecommender.DESCRIPTION_MAX - 1) + "🎉还有", emptyList(), emptyList(), emptyList())
        assertEquals("- skill:s(S):" + "d".repeat(GuideRecommender.DESCRIPTION_MAX - 1), GuideRecommender.line(long))
    }
}
