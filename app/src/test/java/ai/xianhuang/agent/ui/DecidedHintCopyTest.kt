package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** 0.7.1(用户 17:30):决策卡选完后底部提示只写「已决定」,不再写「不能再改」。10 种语言逐条核对。 */
class DecidedHintCopyTest {
    private fun res(): File = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    @Test fun decidedHintIsJustDecided() {
        val want = mapOf(
            "values" to "Decided", "values-zh" to "已决定", "values-b+zh+Hant" to "已決定", "values-ar" to "تم القرار",
            "values-es" to "Decidido", "values-in" to "Sudah diputuskan", "values-ja" to "決定済み", "values-ko" to "결정됨",
            "values-pt" to "Decidido", "values-ru" to "Решено",
        )
        for ((d, text) in want) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(res(), "$d/strings_chat.xml"))
            val nodes = doc.getElementsByTagName("string")
            val got = (0 until nodes.length).map { nodes.item(it) }.first { it.attributes.getNamedItem("name").nodeValue == "decision_hint_decided" }.textContent
            assertEquals(d, text, got)
        }
    }
}
