package ai.xianhuang.agent.ui

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownModelTest {
    private fun para(md: String) = (MarkdownModel.parse(md).single() as MdBlock.Para).text

    @Test
    fun inlineStyles() {
        val t = para("a **粗** *斜* ~~删~~ `code` b")
        assertEquals("a 粗 斜 删 code b", t.text)
        fun styleOf(word: String) = t.spanStyles.single { t.text.substring(it.start, it.end) == word }.item
        assertEquals(FontWeight.SemiBold, styleOf("粗").fontWeight)
        assertEquals(FontStyle.Italic, styleOf("斜").fontStyle)
        assertEquals(TextDecoration.LineThrough, styleOf("删").textDecoration)
        assertEquals(FontFamily.Monospace, styleOf("code").fontFamily)
    }

    @Test
    fun linksOnlyForOpenableSchemes() {
        val t = para("[官网](https://example.com) 和 [脚本](javascript:alert(1))")
        assertEquals("官网 和 脚本", t.text)
        val links = t.getLinkAnnotations(0, t.length)
        assertEquals(1, links.size)
        assertEquals("https://example.com", (links.single().item as LinkAnnotation.Url).url)
        assertEquals("官网", t.text.substring(links.single().start, links.single().end))
    }

    @Test
    fun lineBreaksKept() {
        assertEquals("第一行\n第二行\n第三行", para("第一行\n第二行  \n第三行").text)
    }

    // 1117 高德打车实机:模型回答最后单独一行写了 <br>,聊天里显示出了字面的「<br>」
    @Test
    fun standaloneBrLineIsHidden() {
        val answer = "车已经叫到了。\n\n这趟行程我记到安排里了。\n\n<br>"
        val b = MarkdownModel.parse(answer)
        assertEquals(listOf("车已经叫到了。", "这趟行程我记到安排里了。"), b.map { (it as MdBlock.Para).text.text })
        assertTrue(MarkdownModel.parse("<br>").isEmpty())
        assertTrue(MarkdownModel.parse("<br/>\n\n<BR />").isEmpty())
        assertEquals("车已经叫到了。\n\n这趟行程我记到安排里了。", MarkdownModel.toPlainText(answer))
    }

    @Test
    fun brInsideTextBecomesLineBreak() {
        assertEquals("第一行\n第二行", para("第一行<br>第二行").text)
        assertEquals("第一行\n第二行", para("第一行<br/>第二行").text)
        assertEquals("第一行\n第二行", para("第一行<BR />第二行").text)
    }

    @Test
    fun otherAngleBracketTextKept() {
        assertEquals("a <b> c", para("a <b> c").text)
        assertEquals("1 < 2 且 3 > 2", para("1 < 2 且 3 > 2").text)
        assertEquals("<brand> 不是换行", para("<brand> 不是换行").text)
        assertEquals("<div>保留</div>", para("<div>保留</div>").text)
        assertEquals("写 <br> 就换行", para("写 `<br>` 就换行").text)
    }

    @Test
    fun headingsCodeQuoteRule() {
        val b = MarkdownModel.parse("# 标题\n\n## 小标题\n\n```kotlin\nval x = 1\n```\n\n> 引用\n\n---\n")
        assertEquals(MdBlock.Heading::class, b[0]::class)
        assertEquals(1, (b[0] as MdBlock.Heading).level)
        assertEquals(2, (b[1] as MdBlock.Heading).level)
        assertEquals(MdBlock.Code("kotlin", "val x = 1"), b[2])
        assertEquals("引用", ((b[3] as MdBlock.Quote).blocks.single() as MdBlock.Para).text.text)
        assertEquals(MdBlock.Rule, b[4])
    }

    @Test
    fun nestedLists() {
        val l = MarkdownModel.parse("1. 一\n   - 甲\n   - 乙\n2. 二\n").single() as MdBlock.ListBlock
        assertEquals(1, l.start)
        assertTrue(l.tight)
        assertEquals(2, l.items.size)
        val inner = l.items[0][1] as MdBlock.ListBlock
        assertNull(inner.start)
        assertEquals(listOf("甲", "乙"), inner.items.map { (it.single() as MdBlock.Para).text.text })
        assertEquals(3, (MarkdownModel.parse("3. 三\n4. 四").single() as MdBlock.ListBlock).start)
    }

    @Test
    fun tableRowsPaddedToHeader() {
        val t = MarkdownModel.parse("| 名称 | 价格 |\n|---|---|\n| **苹果** | 5 |\n| 梨 |\n").single() as MdBlock.Table
        assertEquals(listOf("名称", "价格"), t.header.map { it.text })
        assertEquals(listOf(listOf("苹果", "5"), listOf("梨", "")), t.rows.map { r -> r.map { it.text } })
    }

    /** 流式输出写到一半、或格式写坏了,都照常出结果,不抛异常。 */
    @Test
    fun partialAndMalformedInputNeverThrows() {
        val code = MarkdownModel.parse("看这里:\n```py\nprint(1)").last() as MdBlock.Code
        assertEquals("print(1)", code.code)
        assertEquals("**没写完", para("**没写完").text)
        assertEquals("| a | b |\n|--", para("| a | b |\n|--").text)
        assertEquals(emptyList<MdBlock>(), MarkdownModel.parse(""))
        val deep = MarkdownModel.parse(">".repeat(500) + " 很深")
        assertTrue(deep.isNotEmpty())
        MarkdownModel.parse("[x](  \n ![](<) <div> \u0000 ` `` *_*_ \\")
    }

    @Test
    fun streamingPreviewFormatsUnclosedInlineSyntax() {
        val bold = (MarkdownModel.parseStreaming("先说 **重点").single() as MdBlock.Para).text
        assertEquals("先说 重点", bold.text)
        assertEquals(FontWeight.SemiBold, bold.spanStyles.single().item.fontWeight)
        assertEquals("先说", (MarkdownModel.parseStreaming("先说 **").single() as MdBlock.Para).text.text)

        val code = (MarkdownModel.parseStreaming("用 `command").single() as MdBlock.Para).text
        assertEquals("用 command", code.text)
        assertEquals(FontFamily.Monospace, code.spanStyles.single().item.fontFamily)

        val strike = (MarkdownModel.parseStreaming("~~旧内容").single() as MdBlock.Para).text
        assertEquals("旧内容", strike.text)
        assertEquals(TextDecoration.LineThrough, strike.spanStyles.single().item.textDecoration)
    }

    @Test
    fun streamingPreviewHidesIncompleteLinksAndKeepsBlockLayout() {
        val link = (MarkdownModel.parseStreaming("看 [官网](https://exam").single() as MdBlock.Para).text
        assertEquals("看 官网", link.text)
        assertTrue(link.getLinkAnnotations(0, link.length).isEmpty())
        assertEquals("看 官网", (MarkdownModel.parseStreaming("看 [官网").single() as MdBlock.Para).text.text)

        val heading = MarkdownModel.parseStreaming("# 标题\n\n- 列表项")
        assertTrue(heading[0] is MdBlock.Heading)
        assertTrue(heading[1] is MdBlock.ListBlock)
        assertEquals(MdBlock.Code("kotlin", "val x = 1"), MarkdownModel.parseStreaming("```kotlin\nval x = 1").single())
        assertEquals(MdBlock.Code("", "[x](https://unfinished"), MarkdownModel.parseStreaming("```\n[x](https://unfinished").single())

        val pendingTable = (MarkdownModel.parseStreaming("| 名称 | 价格 |\n|---").single() as MdBlock.Para).text
        assertEquals("名称 · 价格", pendingTable.text)
        assertTrue(MarkdownModel.parseStreaming("| 名称 | 价格 |\n|---|---|\n| 苹果 | 5 |").single() is MdBlock.Table)
    }

    /** g5-A:回答正文里没包成 [文字](地址) 的裸网址要能点。 */
    @Test
    fun bareUrlsBecomeLinks() {
        val t = (MarkdownModel.parse("- **Python 官方文档（中文）**：https://docs.python.org/zh-cn/3/").single() as MdBlock.ListBlock)
            .items.single().single().let { (it as MdBlock.Para).text }
        assertEquals("Python 官方文档（中文）：https://docs.python.org/zh-cn/3/", t.text)
        val links = t.getLinkAnnotations(0, t.length)
        assertEquals(1, links.size)
        assertEquals("https://docs.python.org/zh-cn/3/", (links.single().item as LinkAnnotation.Url).url)
        assertEquals("https://docs.python.org/zh-cn/3/", t.text.substring(links.single().start, links.single().end))
    }

    @Test
    fun bareUrlBoundaries() {
        fun urls(s: String) = MarkdownModel.bareUrls(s).map { (r, u) -> s.substring(r) to u }
        // 句末标点、中文标点、汉字都不算进网址
        assertEquals(listOf("https://a.com/x" to "https://a.com/x"), urls("见 https://a.com/x。"))
        assertEquals(listOf("https://a.com" to "https://a.com"), urls("先看https://a.com，再说"))
        assertEquals(listOf("https://a.com/b" to "https://a.com/b"), urls("(https://a.com/b)."))
        // 网址里配对的括号留着
        assertEquals(listOf("https://en.wikipedia.org/wiki/A_(b)" to "https://en.wikipedia.org/wiki/A_(b)"), urls("https://en.wikipedia.org/wiki/A_(b)"))
        // www. 开头补 https://
        assertEquals(listOf("www.python.org" to "https://www.python.org"), urls("官网 www.python.org."))
        // 不是网址的不动
        assertTrue(urls("http:// 和 https://. 还有 abchttp").isEmpty())
    }

    @Test
    fun linkTextAndCodeAreNotAutolinkedAgain() {
        // 已是链接的文字里的网址不再套一层;行内代码里的网址不做成链接
        val t = para("[https://a.com](https://a.com) 和 `https://b.com`")
        val links = t.getLinkAnnotations(0, t.length)
        assertEquals(1, links.size)
        assertEquals("https://a.com", (links.single().item as LinkAnnotation.Url).url)
    }
}
