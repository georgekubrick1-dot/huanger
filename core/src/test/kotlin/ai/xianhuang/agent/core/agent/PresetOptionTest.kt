package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 点选 Huanger 给的选项不算用户原话(改签复盘:「别动，原票保留」被记成了长期偏好)。 */
class PresetOptionTest {
    private val options = listOf("改到 16:28 那趟", "别动，原票保留", "退票重买")

    @Test fun tappedOptionIsNotUserWords() {
        assertTrue(UserExchange.isPresetOption("别动，原票保留", options))
        assertTrue(UserExchange.isPresetOption(" 别动,原票保留 ", options))
    }

    @Test fun typedAnswerStaysUserWords() {
        assertFalse(UserExchange.isPresetOption("别动，原票保留，以后改签都先问我", options))
        assertFalse(UserExchange.isPresetOption("别动，原票保留", null))
        assertFalse(UserExchange.isPresetOption("别动，原票保留", emptyList()))
    }
}
