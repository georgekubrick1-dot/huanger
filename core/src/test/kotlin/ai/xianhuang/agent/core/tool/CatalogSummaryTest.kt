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

    /**
     * 0732 复核 P-H5:自动截取仍会把 36 个工具的摘要截成半句(如 phone_share_text 截在冒号前,丢了「自己点发送」)。
     * 每个可加载的工具都要有 catalog/<工具>.md 专用摘要,目录里不再出现以「…」结尾的半句。
     */
    @Test fun everyLoadableToolHasADedicatedSummary() {
        // 反例:没有专用摘要时,自动截取得到的是半句
        val shareText = allTools().first { it.name == "phone_share_text" }
        val cut = firstSentence(ai.xianhuang.agent.core.prompt.Prompts.tool("phone_share_text"))
        assertTrue(cut, cut.endsWith("…"))
        assertEquals("Put text into an installed app's share screen, to send or post it there yourself.", shareText.catalogSummary)
        // 不随这个组合提供的(定位、手机状态)也有专用摘要
        for (n in listOf("get_location", "system_status", "system_app_storage")) assertTrue(n, allTools().first { it.name == n }.catalogSummary?.endsWith(".") == true)
        val d = toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(), workspace = { "w" })
        val cutInCatalog = d.ctx.deferrable.filterValues { it.endsWith("…") }.keys
        assertEquals("load_tools catalog lines cut mid-sentence", emptySet<String>(), cutInCatalog)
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
