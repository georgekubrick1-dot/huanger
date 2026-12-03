package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agent.AttachmentLines
import ai.xianhuang.agent.core.agent.QuoteMessage
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.cap.web.AttachedPage
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.userscreen.UserScreenMessage
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.ui.ChatCopy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 历史记录搜索(移植自上游 Mika #459 / #494 / #566):只搜对话页上显示的字,命中带回那条正文的编号。 */
class ConversationSearchTest {
    @get:Rule val texts = ChineseTexts()
    @get:Rule val tmp = TemporaryFolder()

    /** 候选和历史记录一样:名字先过 ChatCopy.plainTitle。 */
    private fun candidates(store: ConversationStore) =
        store.list().map { SearchCandidate(it.id, listOf(ChatCopy.plainTitle(it.title)), it.pinnedAt != null, it.updatedAt) }

    private fun hits(store: ConversationStore, q: String, c: List<SearchCandidate> = candidates(store)) =
        runBlocking { store.search.search(q, c) }

    private fun ids(store: ConversationStore, q: String) = hits(store, q).hits.map { it.id }

    @Test fun findsTitleAndBodyAcrossTurns() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("帮我订票", "验证码一直过不去", "failed"))
        store.append("b", Turn("查天气", "明天晴", "succeeded"))
        assertEquals(listOf("a"), ids(store, "订票"))
        val hit = hits(store, "验证码").hits.single()
        assertEquals("a", hit.id)
        assertFalse(hit.inTitle)
        assertEquals("验证码一直过不去", hit.snippet)
        assertEquals(emptyList<String>(), ids(store, "没有这个词"))
        // 全角空格、NBSP 也算分隔;每个词至少出现在一处
        assertEquals(listOf("a"), ids(store, "订票\u3000验证码"))
        assertEquals(emptyList<String>(), ids(store, "订票 明天"))
    }

    @Test fun searchesOnlyWhatTheChatPageShows() {
        val store = ConversationStore(tmp.newFolder())
        val withFile = AttachmentLines.compose("看看这份合同", listOf("/workspace/inbox/合同.pdf" to "2 KB"))
        val onPage = AttachedPage.compose(AttachedPage.Page("https://example.com/a", "某页", "选中的那段"), "这页说的是什么")
        val quoting = QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Huanger, "明天下午有雨"), "那后天呢")
        store.append("a", Turn(withFile, "好的", "succeeded", result = "done"))
        store.append("b", Turn(onPage, "讲的是**天气**,见[链接](https://w.example/x)", "succeeded"))
        store.append("c", Turn("查天气", "晴", "succeeded", steers = listOf(quoting)))
        store.append("d", Turn(UserScreenMessage.compose("s1", "屏幕上这个按钮是干嘛的"), "是设置", "succeeded"))
        store.append("e", Turn(AttachmentLines.compose("", listOf("/workspace/inbox/IMG_0001.jpg" to "2 MB")), "收到", "succeeded"))
        store.setTitle("e", "照片")
        for (q in listOf("workspace", "inbox", "KB", "done", "succeeded", "Title", "Quoting", "https", "screen", "IMG", "jpg", "**", "w.example")) {
            assertEquals(q, emptyList<String>(), ids(store, q))
        }
        assertEquals(listOf("a"), ids(store, "合同.pdf"))
        assertEquals(listOf("b"), ids(store, "example.com"))
        assertEquals(listOf("b"), ids(store, "选中的那段"))
        // Markdown 只搜显示出来的字
        assertEquals(listOf("b"), ids(store, "天气,见链接"))
        assertEquals(listOf("c"), ids(store, "明天下午有雨"))
        assertEquals(listOf("c"), ids(store, "后天"))
        assertEquals(listOf("d"), ids(store, "按钮"))
    }

    /** 「晃儿帮你主动跟进」那一轮:只搜那句说明,替用户发的内部指令原文不搜。 */
    @Test fun followUpSearchesTheNoteNotTheInternalInstruction() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("[internal] poll order 12345 status", "外卖还在路上", "succeeded", systemNote = "查看「老王面馆」的外卖进度"))
        store.setTitle("a", "外卖进度")
        assertEquals(listOf("a"), ids(store, "老王面馆"))
        assertEquals(emptyList<String>(), ids(store, "internal"))
        assertEquals(emptyList<String>(), ids(store, "12345"))
    }

    @Test fun hiddenBodyIsNotSearchedAndSearchDoesNotWriteTheLedger() {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        store.startTurn("a", Turn("比较两家配送", "", "running", runKey = "p", at = 1))
        store.publishBody(RunEvent.BodyMessage(2, "e1", 1, "a", "p", "progress", "第一家二十分钟送达"))
        store.finishTurn("a", "p", Turn("比较两家配送", "选第一家", "succeeded", runKey = "p", at = 1, endedAt = 3))
        assertEquals(listOf("a"), ids(store, "二十分钟"))
        store.hideBody("a", "e1")
        assertEquals(emptyList<String>(), ids(store, "二十分钟"))

        // 旧轮次的回答只在内存里迁移来搜:搜索不往正文账本里写
        store.append("old", Turn("旧对话里的话", "旧回答", "succeeded"))
        val ledger = java.io.File(dir, "old.body")
        val before = ledger.takeIf { it.isFile }?.readText()
        assertEquals(listOf("old"), ids(store, "旧回答"))
        assertEquals(before, ledger.takeIf { it.isFile }?.readText())
    }

    @Test fun bodyHitsCarryTheMessageEventId() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("第一轮", "回答一", "succeeded"))
        store.append("a", Turn("第二轮", "回答二", "succeeded", steers = listOf("改成靠窗")))
        val body = store.shownBody("a")
        fun eventOf(text: String) = body.single { it.text == text }.eventId
        assertEquals(eventOf("回答二"), hits(store, "回答二").hits.single().eventId)
        assertEquals(eventOf("改成靠窗"), hits(store, "靠窗").hits.single().eventId)
        assertEquals(eventOf("第二轮"), hits(store, "第二轮").hits.single().eventId)
    }

    @Test fun titleOnlyHitsHaveNoTargetAndNoRepeatedSnippet() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("正文里没有那个词", "回答", "succeeded"))
        store.rename("a", "苹果")
        assertNull(hits(store, "苹果").hits.single().eventId)
        assertNull(store.search.titleMatches("苹果", candidates(store)).single().eventId)

        // 标题就是第一句话:名字已中时不重复给片段,也不跳到第一句
        store.append("b", Turn("香蕉怎么挑", "看斑点", "succeeded"))
        val b = hits(store, "香蕉").hits.single()
        assertNull(b.snippet)
        assertNull(b.eventId)
    }

    @Test fun topicNamesAreSearchedAndShown() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("帮我订票", "好", "succeeded"))
        val c = listOf(SearchCandidate("a", listOf("周末吃什么", "订票")))
        val hit = store.search.titleMatches("订票", c).single()
        assertEquals("订票", hit.title)
        assertTrue(hit.inTitle)
    }

    @Test fun cacheFollowsChanges() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("问一下", "答一下", "succeeded"))
        assertEquals(emptyList<String>(), ids(store, "新的词"))
        Thread.sleep(1100) // 文件修改时间精度
        store.append("a", Turn("再问", "新的词在这里", "succeeded"))
        assertEquals(listOf("a"), ids(store, "新的词"))
    }

    @Test fun rankingPrefersTitleThenPinned() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("随便聊聊", "提到了咖啡", "succeeded"))
        store.append("b", Turn("咖啡店推荐", "有三家", "succeeded"))
        assertEquals(listOf("b", "a"), ids(store, "咖啡"))
    }

    @Test fun snippetIsWindowedAndKeepsEmojiWhole() {
        val store = ConversationStore(tmp.newFolder())
        val long = "开头".repeat(30) + "😀关键词" + "结尾".repeat(40)
        store.append("a", Turn("问", long, "succeeded"))
        val s = hits(store, "关键词").hits.single().snippet
        assertNotNull(s)
        s!!
        assertTrue(s, s.startsWith("…") && s.endsWith("…") && "😀关键词" in s)
        assertEquals(0, s.count { Character.isSurrogate(it) } % 2)
    }

    @Test fun termsSplitOnAllSpaces() {
        assertEquals(listOf("a", "b"), ConversationSearch.termsOf(" a\u3000b\u00A0a "))
        assertEquals(8, ConversationSearch.termsOf((1..12).joinToString(" ")).size)
    }
}
