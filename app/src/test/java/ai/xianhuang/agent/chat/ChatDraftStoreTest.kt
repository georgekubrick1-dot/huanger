package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agent.QuoteMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChatDraftStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun draft(text: String, vararg files: DraftAttachment) = SavedDraft(text, attachments = files.toList(), updatedAt = 7)

    @Test fun eachConversationKeepsItsOwnDraft() {
        val dir = tmp.newFolder()
        val store = ChatDraftStore(dir)
        val quote = QuoteMessage.Quote(QuoteMessage.From.Huanger, "晴天")
        val all = mapOf(
            "a" to SavedDraft("查天气", quote, listOf(DraftAttachment("content://x/1", "表.csv", 10, false)), 5),
            "b" to draft("订票"),
            "fresh" to draft("新对话里写的"),
        )
        assertTrue(store.write(all))
        // 换一个实例(进程重开)读回来一模一样
        assertEquals(all, ChatDraftStore(dir).readAll())
        // 只改 b,a 不受影响
        assertTrue(store.write(all + ("b" to draft("订明天的票"))))
        assertEquals("查天气", store.readAll().getValue("a").text)
        assertEquals("订明天的票", store.readAll().getValue("b").text)
        // 空的不存;全空时文件删掉
        assertTrue(store.write(mapOf("a" to SavedDraft(""))))
        assertTrue(store.readAll().isEmpty())
        assertFalse(File(dir, "drafts.json").exists())
    }

    @Test fun writeIsAtomicAndAFailedWriteKeepsTheOldFile() {
        val dir = tmp.newFolder()
        val store = ChatDraftStore(dir)
        assertTrue(store.write(mapOf("a" to draft("第一版"))))
        val before = File(dir, "drafts.json").readText()
        // 临时文件的位置被一个目录占着:写不成,旧文件原样,不留临时文件
        File(dir, "drafts.json.tmp").mkdirs()
        assertFalse(store.write(mapOf("a" to draft("第二版"))))
        assertEquals(before, File(dir, "drafts.json").readText())
        assertEquals("第一版", store.readAll().getValue("a").text)
        File(dir, "drafts.json.tmp").delete()
        // 写到一半被杀留下的临时文件、损坏的元数据都不当草稿
        File(dir, "drafts.json.tmp").writeText("{\"drafts\":[")
        store.cleanup()
        assertFalse(File(dir, "drafts.json.tmp").exists())
        File(dir, "drafts.json").writeText("{坏的")
        assertTrue(store.readAll().isEmpty())
    }

    @Test fun sharedCopiesLiveAsLongAsADraftUsesThem() {
        val dir = tmp.newFolder()
        val store = ChatDraftStore(dir)
        val local = store.stash("照片.jpg", "图片内容".byteInputStream(), 1024)!!
        val file = store.localFile(local)!!
        assertEquals("图片内容", file.readText())
        val att = DraftAttachment("content://app/drafts/$local", "照片.jpg", file.length(), true, local)
        assertTrue(store.write(mapOf("a" to draft("看看这张", att), "b" to draft("别的"))))
        // 启动清理不删被草稿用着的副本
        store.cleanup()
        assertTrue(file.isFile)
        assertEquals(listOf(att), ChatDraftStore(dir).readAll().getValue("a").attachments)
        // 去掉 a 的草稿(发出去、删了对话):副本跟着删,b 不受影响
        assertTrue(store.write(mapOf("b" to draft("别的"))))
        assertFalse(file.exists())
        assertEquals("别的", store.readAll().getValue("b").text)
    }

    @Test fun strayCopiesAreCleanedAndOversizedOnesRefused() {
        val store = ChatDraftStore(tmp.newFolder())
        val stray = store.stash("a.png", "x".byteInputStream(), 10)!!
        store.cleanup()
        assertNull(store.localFile(stray)?.takeIf { it.exists() })
        assertNull(store.stash("big.bin", ByteArray(20).inputStream(), 10))
        assertNull(store.stash("../逃出去.txt", "x".byteInputStream(), 10))
        assertNull(store.localFile("../../drafts.json"))
        // 草稿指着已经不在的副本:那一项不恢复,文字照旧
        val gone = store.stash("b.png", "y".byteInputStream(), 10)!!
        store.write(mapOf("a" to draft("字", DraftAttachment("u", "b.png", 1, true, gone))))
        store.localFile(gone)!!.delete()
        val back = store.readAll().getValue("a")
        assertEquals("字", back.text)
        assertTrue(back.attachments.isEmpty())
        assertNotNull(back)
    }
}
