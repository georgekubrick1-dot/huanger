package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agent.Turn
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 对话列表摘要缓存(0.7.0.0 侧栏性能):[ConversationStore.list] 不再每次整份读每个对话文件,
 * 但经本存储的写入、别处直接改的文件、旁文件的增删都要当场反映出来,和不缓存时一样。
 */
class ConversationListCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store(dir: File, owner: () -> String? = { null }) = ConversationStore(dir, owner = owner)

    @Test fun everyWritePathShowsUpInTheNextList() {
        val dir = tmp.newFolder("c")
        val s = store(dir)
        s.append("a", Turn("查天气", "晴", "succeeded", at = 1_000, endedAt = 1_100))
        s.append("b", Turn("订票", "好", "succeeded", at = 2_000, endedAt = 2_100))
        assertEquals(listOf("b", "a"), s.list().map { it.id })
        // 标题、置顶、归档、网页来源、新的一轮、改一轮、话题、删除:下一次 list 都看得到
        s.setTitle("a", "天气")
        assertEquals("天气", s.list().first { it.id == "a" }.title)
        s.rename("a", "明天天气")
        assertEquals("明天天气", s.list().first { it.id == "a" }.title)
        s.setPinned("a", true, at = 5)
        assertEquals(5L, s.list().first { it.id == "a" }.pinnedAt)
        s.setPageOrigin("a", PageOrigin("https://x.example/", "x.example"))
        assertEquals("x.example", s.list().first { it.id == "a" }.page?.host)
        s.setArchived("b", true, at = 9)
        assertEquals(listOf("a"), s.list().map { it.id })
        assertEquals(9L, s.list(includeArchived = true).first { it.id == "b" }.archivedAt)
        s.append("b", Turn("改签", "好", "succeeded", runId = "r2", at = 3_000, endedAt = 3_100))
        // 新的一轮自动取消归档,时间跟着最后一轮
        assertEquals(listOf("b", "a"), s.list().map { it.id })
        assertEquals(3_100L, s.list().first { it.id == "b" }.updatedAt)
        s.updateTurn("b", "r2") { it.copy(replyTimes = listOf(4_000)) }
        assertEquals(4_000L, s.list().first { it.id == "b" }.updatedAt)
        assertTrue(s.addTopic("b", 1, "改签的事", at = 3_000))
        assertEquals(listOf(0, 1), s.topics("b").map { it.start })
        s.delete("a")
        assertEquals(listOf("b"), s.list().map { it.id })
    }

    @Test fun runningTurnThenFinishedTurnUpdatesTheRow() {
        val dir = tmp.newFolder("c")
        val s = store(dir)
        s.startTurn("a", Turn("查天气", "", ai.xianhuang.agent.core.agent.Conversation.RUNNING, runKey = "k1", at = 1_000))
        assertTrue(s.list().single().running)
        s.finishTurn("a", "k1", Turn("查天气", "晴", "succeeded", at = 1_000, endedAt = 1_500))
        val row = s.list().single()
        assertEquals(false, row.running)
        assertEquals(1_500L, row.updatedAt)
    }

    /** 别处直接改了文件(云恢复的旧版本、测试):键对不上就重读,不会一直给旧的。 */
    @Test fun filesChangedBehindTheStoreAreReread() {
        val dir = tmp.newFolder("c")
        val s = store(dir)
        s.append("a", Turn("查天气", "晴", "succeeded"))
        assertEquals("查天气", s.list().single().title)
        // 旁文件出现、消失
        File(dir, "a.title").writeText("手写的标题")
        assertEquals("手写的标题", s.list().single().title)
        File(dir, "a.archive").writeText("7")
        assertTrue(s.list().isEmpty())
        File(dir, "a.archive").delete()
        assertEquals(1, s.list().size)
        // 对话文件被换成另一份(修改时间不同)
        val other = ConversationStore(tmp.newFolder("d")).apply { append("a", Turn("订票", "好", "succeeded")); append("a", Turn("改签", "好", "succeeded")) }
        File(tmp.root, "d/a.json").copyTo(File(dir, "a.json"), overwrite = true)
        File(dir, "a.json").setLastModified(123_000)
        File(dir, "a.title").delete()
        assertEquals("订票", s.list().single().title)
        assertNull(other.title("a"))
        // 文件没了
        File(dir, "a.json").delete()
        assertTrue(s.list().isEmpty())
        // 别处新放进来的对话
        File(tmp.root, "d/a.json").copyTo(File(dir, "n.json"))
        assertEquals(listOf("n"), s.list().map { it.id })
    }

    /** 账号归属:缓存里记着 owner,换了登录的账号列表跟着变;claim 之后当场归属。 */
    @Test fun ownershipFollowsTheSignedInAccount() {
        val dir = tmp.newFolder("c")
        var me: String? = "u1"
        val s = store(dir) { me }
        val mine = s.newConversation()
        s.append(mine, Turn("我的", "好", "succeeded"))
        me = null
        val loose = s.newConversation()
        s.append(loose, Turn("没归属", "好", "succeeded"))
        me = "u2"
        assertEquals(listOf(loose), s.list().map { it.id })
        assertEquals(1, s.claimUnowned("u2"))
        me = "u1"
        assertEquals(listOf(mine), s.list().map { it.id })
        assertEquals(2, s.listAll().size)
    }

    /** 预热后 list 不再读对话文件:把文件内容换掉但保持大小和修改时间,list 仍给缓存里的(证明没重读)。 */
    @Test fun warmedListDoesNotRereadUnchangedFiles() {
        val dir = tmp.newFolder("c")
        val s = store(dir)
        s.append("a", Turn("查天气", "晴", "succeeded"))
        s.warm()
        val f = File(dir, "a.json")
        val mtime = f.lastModified()
        val text = f.readText()
        f.writeText(text.replace("查天气", "查雨天"))
        f.setLastModified(mtime)
        assertEquals("查天气", s.list().single().title)
        // 经本存储写:当场失效
        s.setPinned("a", true)
        assertEquals("查雨天", s.list().single().title)
    }
}
