package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.assembly.allTools
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.sandbox.FakeSandbox
import ai.xianhuang.agent.core.cap.web.FakeWebPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** load_tools 目录:摘要不截在缩写或词中间;按需加载的工具只要提供了就在目录里(0729 审查 P-H3、P-H5)。 */
class CatalogSummaryTest {
    @Test fun abbreviationsDoNotEndTheSentence() {
        assertEquals("Save what the user asked, e.g. a preference, for later.", firstSentence("Save what the user asked, e.g. a preference, for later. More text."))
        assertEquals("Read it, i.e. the page.", firstSentence("Read it, i.e. the page. Then go."))
    }

    @Test fun longSentencesAreCutAtAWordBoundary() {
        val s = firstSentence("Set an alarm in the phone's clock app through the standard Android alarm action, without opening the app at all here.")
        assertTrue(s, s.endsWith("…") && s.length <= CATALOG_CHARS + 1)
        val word = s.removeSuffix("…")
        assertTrue(s, "Set an alarm in the phone's clock app through the standard Android alarm action, without opening".startsWith(word))
        assertTrue(s, word.last().isLetter())
    }

    @Test fun dedicatedSummariesAreUsed() {
        val d = toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(), workspace = { "w" })
        val catalog = d.ctx.deferrable
        assertEquals("Open a link, a settings page or a biz_union_search item directly on the phone.", catalog["phone_open_link"])
        assertEquals("Set an alarm or a short-notice reminder in the phone's clock app without opening it.", catalog["phone_set_alarm"])
        // 每份专用摘要都对应一个按需加载的工具,而且是一句完整的话
        val known = allTools().map { it.name }.toSet()
        for (f in java.io.File("src/main/resources/prompts/catalog").listFiles().orEmpty()) {
            val name = f.name.removeSuffix(".md")
            assertTrue("catalog/${f.name}: unknown tool", name in known)
            val text = f.readText().trim()
            assertTrue("catalog/${f.name} must be one full sentence ≤ 100 chars", text.endsWith(".") && text.length <= 100 && "\n" !in text)
        }
    }

    @Test fun everyOfferedOnDemandToolIsInTheCatalog() {
        val known = allTools().map { it.name }.toSet()
        assertEquals("ON_DEMAND names unknown tools", emptySet<String>(), ToolDisclosure.ON_DEMAND - known)
        val d = toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(), workspace = { "w" })
        val offered = d.definitions().map { it.name }.toSet()
        val missing = ToolDisclosure.ON_DEMAND.filter { it in offered && it !in d.deferrableNames() && it != "phone_open_link" }
        assertEquals("on-demand tools offered but missing from load_tools", emptyList<String>(), missing)
    }
}
