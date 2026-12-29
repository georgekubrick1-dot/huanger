package ai.xianhuang.agent.chat

import java.io.File
import org.junit.Assert.assertNull
import ai.xianhuang.agent.core.agent.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import java.io.IOException
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConversationStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun persistsAcrossInstances() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        a.append(id, Turn("查天气", "晴", "succeeded"))
        a.append(id, Turn("订票", "验证码\n\"过不去\"", "failed"))
        val b = ConversationStore(dir)
        assertEquals(listOf(Turn("查天气", "晴", "succeeded"), Turn("订票", "验证码\n\"过不去\"", "failed")), b.turns(id))
        assertEquals(emptyList<Turn>(), b.turns(b.newConversation()))
        assertNotEquals(id, b.newConversation())
    }

    /** 如实停下的停法(P1)跟着那一轮存下,重进对话时据此不弹恢复卡;不是如实停下的轮次不写这个字段。 */
    @Test fun persistsHonestStop() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        a.append(id, Turn("查大众点评", "没装大众点评", "failed", runId = "r1", stop = "segment_failed"))
        a.append(id, Turn("订票", "没票了", "failed", runId = "r2"))
        assertEquals(listOf("segment_failed", null), ConversationStore(dir).turns(id).map { it.stop })
        assertFalse("\"stop\"" in java.io.File(dir, "$id.json").readText().substringAfter("没票了"))
    }

    /** 留在后台运行的那一页(站点)和它后来关掉的原因跟着那一轮存下;没留页的轮次不写这两个字段。 */
    @Test fun persistsKeptPage() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        a.append(id, Turn("播放课程,挂着别关", "开始播放了", "succeeded", runId = "r1", keptPage = "course.example.com"))
        a.append(id, Turn("谢谢", "不客气", "succeeded", runId = "r2"))
        assertEquals(listOf("course.example.com", null), ConversationStore(dir).turns(id).map { it.keptPage })
        a.updateTurn(id, "r1") { it.copy(keptPageClosed = "expired") }
        assertEquals("expired", ConversationStore(dir).turns(id).first().keptPageClosed)
        assertFalse("keptPage" in java.io.File(dir, "$id.json").readText().substringAfter("谢谢"))
    }

    /** 这一轮结束时的比价价格表跟着存下(下一轮下单前的确认卡对比价格);没比价的轮次不写这个字段。 */
    @Test fun persistsPriceTable() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        val q = listOf(ai.xianhuang.agent.core.general.PriceQuote("美团 · 特价车", 26.1, 1_762_763_520_000L, "约 17 元高速费需另行支付"))
        a.append(id, Turn("打车比价", "美团最低", "succeeded", runId = "r1", prices = q))
        a.append(id, Turn("谢谢", "不客气", "succeeded", runId = "r2"))
        val t = ConversationStore(dir).turns(id)
        assertEquals(listOf(q, emptyList()), t.map { it.prices })
        assertFalse("prices" in java.io.File(dir, "$id.json").readText().substringAfter("谢谢"))
    }

    /** 路书分享入口(可分享的路线、处理去向、分享编号与返点)跟着那一轮存下;没有的轮次不写这些字段。 */
    @Test fun persistsRouteShare() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        a.append(id, Turn("查车票", "查到了", "succeeded", runId = "r1"))
        a.append(id, Turn("谢谢", "不客气", "succeeded", runId = "r2"))
        a.updateTurn(id, "r1") { it.copy(shareRoute = "route-1") }
        a.updateTurn(id, "r1") { it.copy(shareState = "shared", shareId = "rs_1", shareRebate = 93.5) }
        val t = ConversationStore(dir).turns(id)
        assertEquals(listOf("route-1", null), t.map { it.shareRoute })
        assertEquals("shared", t.first().shareState)
        assertEquals("rs_1", t.first().shareId)
        assertEquals(93.5, t.first().shareRebate!!, 0.0)
        assertFalse("shareRoute" in java.io.File(dir, "$id.json").readText().substringAfter("谢谢"))
    }

    /** 这一轮用过的能力组跟着存下(下一轮开局据此预先展开);没用过的不写这个字段。 */
    @Test fun persistsNarrations() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        a.append(id, Turn("点外卖", "下单了", "succeeded", narrations = listOf("先打开美团", "找到这家店了")))
        a.append(id, Turn("谢谢", "不客气", "succeeded"))
        assertEquals(listOf(listOf("先打开美团", "找到这家店了"), emptyList()), ConversationStore(dir).turns(id).map { it.narrations })
    }

    /** 途中给用户的回复(答插话里的问题)随这一轮存下,重进对话还在正文里;旧记录没有这个字段。 */
    @Test fun persistsRepliesToTheUser() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        val answer = "转转没有 C 级这个叫法,成色筛选只有 99新、95新、9成新。\n你问的低档更接近 9 成新。"
        a.append(id, Turn("买二手机", "买好了", "succeeded", replies = listOf(answer), replyTimes = listOf(42L)))
        a.append(id, Turn("谢谢", "不客气", "succeeded"))
        val back = ConversationStore(dir).turns(id)
        assertEquals(listOf(listOf(answer), emptyList()), back.map { it.replies })
        assertEquals(listOf(42L), back[0].replyTimes)
        assertFalse("replies" in java.io.File(dir, "$id.json").readText().substringAfter("谢谢"))
    }

    /** 云同步:备份出去的原始记录在另一台设备写回,正文里的回复(含提问前提上来的比价表)和时刻都还在。 */
    @Test fun repliesSurviveCloudSync() {
        val a = ConversationStore(tmp.newFolder("a"))
        val id = a.newConversation()
        val table = "| # | 型号 | 到手价 |\n|---|---|---|\n| 1 | 荣耀 X50i | ¥588 |\n\n你看这个组合行不行?"
        a.append(id, Turn("买四台测试机", "付好了", "succeeded", replies = listOf(table, "要你定一下"), replyTimes = listOf(10L, 11L)))
        val b = ConversationStore(tmp.newFolder("b"))
        assertTrue(b.importRaw(id, a.rawJson(id)!!.first, "标题", 1L))
        val t = b.turns(id).single()
        assertEquals(listOf(table, "要你定一下"), t.replies)
        assertEquals(listOf(10L, 11L), t.replyTimes)
    }

    @Test fun deleteTopicRemovesOnlyItsTurnsAndShiftsLaterTopics() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        listOf("天气", "雨伞", "外卖", "加单", "电影").forEach { a.append(id, Turn(it, "好", "succeeded")) }
        a.addTopic(id, 2, "点外卖", 10)
        a.addTopic(id, 4, "看电影", 20)
        assertEquals(0, a.deleteTopic(id, 0))
        assertEquals(2, a.deleteTopic(id, 2))
        val b = ConversationStore(dir)
        assertEquals(listOf("天气", "雨伞", "电影"), b.turns(id).map { it.userText })
        assertEquals(listOf(0, 2), b.topics(id).map { it.start })
        assertEquals("看电影", b.topics(id)[1].title)
    }

    @Test fun persistsUsedGroups() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        a.append(id, Turn("打开设置", "好了", "succeeded", groups = listOf("phone", "web")))
        a.append(id, Turn("谢谢", "不客气", "succeeded"))
        assertEquals(listOf(listOf("phone", "web"), emptyList()), ConversationStore(dir).turns(id).map { it.groups })
        assertFalse("groups" in java.io.File(dir, "$id.json").readText().substringAfter("谢谢"))
    }

    /** 插话打断的那段回复和插话一一对应存下;没打断过的轮次不写这个字段,旧文件读出来是空的。 */
    @Test fun persistsInterruptedReplies() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        a.append(id, Turn("查天气", "明天多云", "succeeded", steers = listOf("改成查明天", "顺便看看后天"), interruptedReplies = listOf("今天晴", "")))
        a.append(id, Turn("谢谢", "不客气", "succeeded", steers = listOf("好")))
        val read = ConversationStore(dir).turns(id)
        assertEquals(listOf(listOf("今天晴", ""), emptyList()), read.map { it.interruptedReplies })
        assertEquals(listOf("改成查明天", "顺便看看后天"), read.first().steers)
        assertFalse("interruptedReplies" in java.io.File(dir, "$id.json").readText().substringAfter("谢谢"))
    }

    /** 插话之前已经说完的回复同样一一对应存下;没有时不写这个字段。 */
    @Test fun persistsFinishedReplies() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        a.append(id, Turn("查天气", "明天多云", "succeeded", steers = listOf("改成查明天"), finishedReplies = listOf("今天晴,最高 25 度。")))
        a.append(id, Turn("谢谢", "不客气", "succeeded", steers = listOf("好")))
        assertEquals(listOf(listOf("今天晴,最高 25 度。"), emptyList()), ConversationStore(dir).turns(id).map { it.finishedReplies })
        assertFalse("finishedReplies" in java.io.File(dir, "$id.json").readText().substringAfter("谢谢"))
    }

    /** 删对话:对话文件、标题、挪到一边的损坏文件、临时文件都删掉,列表里没有了,别的对话不动;删完发一次改动。 */
    @Test fun deleteRemovesTheConversationAndItsSidecars() = kotlinx.coroutines.runBlocking {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val id = store.newConversation()
        val other = store.newConversation()
        store.append(id, Turn("查天气", "晴", "succeeded"))
        store.setTitle(id, "天气")
        store.setPinned(id, true, at = 5L)
        java.io.File(dir, "$id.json.corrupt-1").writeText("x")
        java.io.File(dir, "$id.json.tmp").writeText("x")
        store.append(other, Turn("订票", "好了", "succeeded"))
        val changes = mutableListOf<String>()
        val deletions = mutableListOf<String>()
        val job = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.changes.collect { changes += it } }
        val gone = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.deletions.collect { deletions += it } }
        store.delete(id)
        kotlinx.coroutines.yield()
        job.cancel()
        gone.cancel()
        assertEquals(listOf(id), changes)
        assertEquals(listOf(id), deletions)
        // 对话文件与旁文件都删了;代次文件留着,旧任务的补写靠它认出来已经删过
        assertEquals(setOf("$id.epoch", "$other.body", "$other.json"), dir.list()!!.toSet())
        assertEquals(listOf(other), store.list().map { it.id })
        assertEquals(emptyList<Turn>(), store.turns(id))
        assertEquals(null, store.title(id))
        assertEquals(null, store.pinnedAt(id))
    }

    /** 用户改的名字说了算:后台起标题晚到也不盖掉;起好了的标题用户照样能改;空的不改。 */
    @Test fun renameByUserWinsOverAutoTitle() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val id = store.newConversation()
        store.append(id, Turn("查一下明天上海的天气", "晴", "succeeded"))
        assertTrue(store.rename(id, "  天气  "))
        assertFalse(store.setTitle(id, "上海天气"))
        assertEquals("天气", ConversationStore(dir).title(id))

        val other = store.newConversation()
        store.append(other, Turn("订票", "好了", "succeeded"))
        assertTrue(store.setTitle(other, "订高铁票"))
        assertTrue(store.rename(other, "回家的票"))
        assertFalse(store.rename(other, "   "))
        assertEquals("回家的票", store.title(other))
        assertEquals(setOf("天气", "回家的票"), store.list().map { it.title }.toSet())

        store.delete(other)
        assertFalse(store.rename(other, "再改"))
    }

    /** 置顶记在 `.pin` 里(置顶的时间),重开还在;列表带上置顶时间,不改对话的先后;取消置顶就没了。 */
    @Test fun pinPersistsAndShowsInTheList() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        store.append("a", Turn("一", "好", "succeeded"))
        store.append("b", Turn("二", "好", "succeeded"))
        assertTrue(store.setPinned("a", true, at = 123L))
        val again = ConversationStore(dir)
        assertEquals(123L, again.pinnedAt("a"))
        assertEquals(null, again.pinnedAt("b"))
        assertEquals(mapOf("a" to 123L, "b" to null), again.list().associate { it.id to it.pinnedAt })
        assertTrue(again.setPinned("a", false))
        assertEquals(null, again.pinnedAt("a"))
        assertFalse(java.io.File(dir, "a.pin").exists())
        // 删掉的对话不再置顶回来
        again.delete("b")
        assertFalse(again.setPinned("b", true))
    }

    /** 删之后才到的补写(后台起好的标题、收尾后补的结局)不把对话写回来;再存进一轮就是重新用这个编号。 */
    @Test fun lateWritesDoNotReviveADeletedConversation() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val id = store.newConversation()
        store.append(id, Turn("查天气", "晴", "succeeded", runId = "r1"))
        store.delete(id)
        assertFalse(store.setTitle(id, "天气"))
        store.updateTurn(id, "r1") { it.copy(outcome = "补上的") }
        // 只剩代次文件:对话文件没有写回来
        assertEquals(listOf("$id.epoch"), dir.list()!!.toList())
        assertEquals(emptyList<Turn>(), store.turns(id))

        // 不带代次的写入(对话页、提醒等)照旧是「再存进一轮就是重新用这个编号」
        store.append(id, Turn("再来", "好", "succeeded"))
        assertTrue(store.setTitle(id, "再来"))
        assertEquals(listOf("再来"), store.list().map { it.title })
    }

    @Test fun corruptFileReadsAsEmpty() {
        val dir = tmp.newFolder("c")
        val s = ConversationStore(dir)
        java.io.File(dir, "x.json").writeText("{not json")
        assertEquals(emptyList<Turn>(), s.turns("x"))
        s.append("x", Turn("a", "b", "cancelled"))
        assertEquals(1, s.turns("x").size)
    }

    @Test fun corruptFileIsMovedAsideNotOverwritten() {
        val dir = tmp.newFolder("c")
        val s = ConversationStore(dir)
        java.io.File(dir, "x.json").writeText("{not json")
        s.append("x", Turn("a", "b", "cancelled"))
        val aside = dir.listFiles().orEmpty().filter { it.name.startsWith("x.json.corrupt-") }
        assertEquals(1, aside.size)
        assertEquals("{not json", aside.single().readText())
        assertEquals(listOf(Turn("a", "b", "cancelled")), s.turns("x"))
        assertEquals(listOf("x"), s.list().map { it.id })
    }

    /**
     * 0.6.18.3 真机:清除记忆把一批对话文件同时改写,历史里十几条全显示成同一分钟。
     * 列表时间取各自最后一轮的时刻,不随批量改写变;没有时刻的旧记录才用文件时间。
     */
    @Test fun listTimeIsLastTurnNotFileRewrite() {
        val dir = tmp.newFolder("c")
        val s = ConversationStore(dir)
        val note = ai.xianhuang.agent.core.memory.MemoryNote(ai.xianhuang.agent.core.memory.NoteKind.added, "m1", null, null)
        val a = s.newConversation(); val b = s.newConversation(); val c = s.newConversation(); val old = s.newConversation()
        s.append(a, Turn("查天气", "晴", "succeeded", runId = "ra", at = 1_000_000, endedAt = 1_060_000, memoryNotes = listOf(note)))
        s.append(b, Turn("订票", "好", "succeeded", runId = "rb1", at = 2_000_000, endedAt = 2_010_000, usedMemory = listOf("m1")))
        s.append(b, Turn("改签", "好", "succeeded", runId = "rb2", at = 3_000_000, endedAt = 3_090_000,
            interactions = listOf(ai.xianhuang.agent.core.agent.Interaction("ask", "哪天", at = 3_050_000, answeredAt = 3_095_000))))
        s.append(c, Turn("关通知", "关了", "succeeded", runId = "rc", at = 500_000, endedAt = 0, replyTimes = listOf(600_000), usedMemory = listOf("m1")))
        s.append(old, Turn("旧的", "好", "succeeded", runId = "ro", usedMemory = listOf("m1")))
        File(dir, "$old.json").setLastModified(4_000_000)
        // 别的批量改写(例如没还原时间的旧版本)把所有文件刷成同一刻
        s.stripMemory(null)
        listOf(a, b, c).forEach { File(dir, "$it.json").setLastModified(9_999_000) }
        assertTrue(s.turns(a).single().memoryNotes.isEmpty())
        val times = s.list().associate { it.id to it.updatedAt }
        assertEquals(1_060_000L, times[a])
        assertEquals(3_095_000L, times[b])
        assertEquals(600_000L, times[c])
        // 没有消息时刻的旧记录用文件时间,清除记忆时还原了,不变成此刻
        assertEquals(4_000_000L, times[old])
        assertEquals(listOf(old, b, a, c), s.list().map { it.id })
    }

    @Test fun listsConversationsNewestFirst() {
        val dir = tmp.newFolder("c")
        val s = ConversationStore(dir)
        val a = s.newConversation()
        val b = s.newConversation()
        s.append(a, Turn("查天气", "晴", "succeeded"))
        s.append(b, Turn("订票", "好了", "succeeded"))
        s.append(b, Turn("改签", "好了", "succeeded"))
        java.io.File(dir, "$a.json").setLastModified(1_000)
        java.io.File(dir, "$b.json").setLastModified(2_000)
        java.io.File(dir, "broken.json").writeText("{")
        assertEquals(listOf(b to "订票", a to "查天气"), s.list().map { it.id to it.title })
    }

    @Test fun unverifiedTurnKeepsItsNote() {
        val dir = tmp.newFolder()
        val id = ConversationStore(dir).let { s -> s.newConversation().also { s.append(it, Turn("查余额", "余额 10 元", "unverified", note = "防截屏")) } }
        assertEquals(listOf(Turn("查余额", "余额 10 元", "unverified", note = "防截屏")), ConversationStore(dir).turns(id))
    }

    @Test fun turnKeepsItsRunId() {
        val dir = tmp.newFolder()
        val s = ConversationStore(dir)
        val id = s.newConversation()
        s.append(id, Turn("查天气", "晴", "succeeded", runId = "20261023-120000-abc123"))
        s.append(id, Turn("旧的", "好", "succeeded"))
        assertEquals(listOf("20261023-120000-abc123", null), ConversationStore(dir).turns(id).map { it.runId })
    }

    @Test fun memoryNotesStoredWithoutContentAndStripped() {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        val note = ai.xianhuang.agent.core.memory.MemoryNote(ai.xianhuang.agent.core.memory.NoteKind.added, "m1", "t1", null)
        val other = ai.xianhuang.agent.core.memory.MemoryNote(ai.xianhuang.agent.core.memory.NoteKind.pending, "m2", "t2", "m2")
        store.append("c1", Turn("点外卖", "ok", "succeeded", runId = "r1"))
        store.updateTurn("c1", "r1") { it.copy(memoryNotes = listOf(note, other), usedMemory = listOf("m1", "m3")) }
        val raw = java.io.File(dir, "c1.json").readText()
        assertTrue(raw.contains("\"memoryId\":\"m1\""))
        assertFalse(raw.contains("text"))
        assertEquals(listOf(note, other), ConversationStore(dir).turns("c1").single().memoryNotes)
        store.stripMemory(setOf("m1"))
        val t = ConversationStore(dir).turns("c1").single()
        assertEquals(listOf(other), t.memoryNotes)
        assertEquals(listOf("m3"), t.usedMemory)
        store.stripMemory(null)
        assertTrue(ConversationStore(dir).turns("c1").single().memoryNotes.isEmpty())
    }

    @Test fun filesKeptPerTurn() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        val f = SharedFile("图.png", 1234, "Download/Huanger/图.png", "content://media/external/downloads/7")
        a.append(id, Turn("画图", "好了", "succeeded"), listOf(f))
        a.append(id, Turn("再来", "好", "succeeded"))
        val b = ConversationStore(dir)
        assertEquals(listOf(listOf(f), emptyList()), b.records(id).map { it.second })
        assertEquals(2, b.turns(id).size)
    }

    // 任务结束后补记忆提示、删记忆时,这一轮的文件卡片不能丢
    @Test fun filesSurviveNoteUpdatesAndStrip() {
        val dir = tmp.newFolder("d")
        val store = ConversationStore(dir)
        val f = SharedFile("表.csv", 10, "Download/Huanger/表.csv", "content://media/external/downloads/8")
        store.append("c1", Turn("导出", "好了", "succeeded", runId = "r1"), listOf(f))
        val note = ai.xianhuang.agent.core.memory.MemoryNote(ai.xianhuang.agent.core.memory.NoteKind.added, "m1", "t1", null)
        store.updateTurn("c1", "r1") { it.copy(memoryNotes = listOf(note)) }
        store.stripMemory(null)
        val r = ConversationStore(dir).records("c1").single()
        assertEquals(listOf(f), r.second)
        assertTrue(r.first.memoryNotes.isEmpty())
    }

    // 写过哪个对话就发出它的编号:存进一轮、改一轮、去掉记忆提示
    @Test fun announcesChangedConversations() = kotlinx.coroutines.test.runTest {
        val s = ConversationStore(tmp.newFolder("c"))
        val seen = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { s.changes.collect { seen += it } }
        backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { s.deletions.collect { deleted += it } }
        s.append("a", Turn("查天气", "晴", "succeeded", runId = "r1", usedMemory = listOf("m1")))
        s.append("b", Turn("订票", "好了", "succeeded"))
        s.updateTurn("a", "r1") { it.copy(outcome = "晴转多云") }
        s.updateTurn("a", "missing") { it }
        s.stripMemory(setOf("m1"))
        assertEquals(listOf("a", "b", "a", "a"), seen)
        // 只有删对话才发 deletions
        assertEquals(emptyList<String>(), deleted)
    }

    /** 从哪一页开始的对话:记在旁边的 .page 文件里,列表里带着;旧对话没有它照常读;删对话一起删掉。 */
    @Test fun pageOriginPersistsAndIsOptional() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val plain = a.newConversation()
        a.append(plain, Turn("查天气", "晴", "succeeded"))
        val paged = a.newConversation()
        assertTrue(a.setPageOrigin(paged, PageOrigin("https://shop.example.com/s?k=1", "shop.example.com", "搜索")))
        a.append(paged, Turn("挑一个", "好", "succeeded"))
        val b = ConversationStore(dir)
        assertEquals(PageOrigin("https://shop.example.com/s?k=1", "shop.example.com", "搜索"), b.pageOrigin(paged))
        assertEquals(null, b.pageOrigin(plain))
        val listed = b.list().associateBy { it.id }
        assertEquals("shop.example.com", listed.getValue(paged).page?.host)
        assertEquals(null, listed.getValue(plain).page)
        // 对话文件的格式不变:没有多出来的字段
        assertFalse(java.io.File(dir, "$paged.json").readText().contains("shop.example.com"))
        // 坏了的 .page 当作没有
        java.io.File(dir, "$plain.page").writeText("{not json")
        assertEquals(null, b.pageOrigin(plain))
        b.delete(paged)
        assertFalse(java.io.File(dir, "$paged.page").exists())
        assertFalse(b.setPageOrigin(paged, PageOrigin("https://a.example/", "a.example")))
    }

    /**
     * 「用户此刻在哪个对话」也记下来:进程重启后胶囊据此接着那个对话,而不是靠文件时间猜最近的;
     * 新开还没说话的对话记成 [CurrentChat.Fresh];删掉它时一起清掉;这个文件不进对话列表。
     */
    @Test fun remembersTheConversationOnScreen() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        a.append(id, Turn("查天气", "晴", "succeeded"))
        assertEquals(null, a.currentChat())

        a.setCurrent(CurrentChat.Fresh)
        assertEquals(CurrentChat.Fresh, a.currentChat())
        // 新开的对话还没有对话文件,重启后照样读得回来
        assertEquals(CurrentChat.Fresh, ConversationStore(dir).currentChat())
        assertEquals(listOf(id), ConversationStore(dir).list().map { it.id })

        a.setCurrent(CurrentChat.Open(id))
        assertEquals(CurrentChat.Open(id), ConversationStore(dir).currentChat())
        assertEquals(CurrentChat.Open(id), ConversationStore(dir).current.value)
        // 记在旁边的 current 文件里,不动对话文件、不进列表
        assertEquals(setOf("$id.json", "$id.body", "current"), dir.list()!!.toSet())
        assertEquals(listOf(id), a.list().map { it.id })

        // 删掉这个对话:指向它的记录一起清掉,胶囊回落到最近那个
        a.delete(id)
        assertEquals(null, ConversationStore(dir).currentChat())
    }

    /** 分支复制到选定的那一轮(含在内),之后的不复制;源对话原样不动。 */
    @Test fun branchCopiesThroughTheChosenTurn() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        store.append(source, Turn("二", "乙", "succeeded"))
        store.append(source, Turn("三", "丙", "succeeded"))
        val target = store.newConversation()
        assertTrue(store.branch(source, target, throughTurn = 1))
        assertEquals(
            listOf(Turn("一", "甲", "succeeded"), Turn("二", "乙", "succeeded")),
            ConversationStore(dir).turns(target),
        )
        // 源对话仍是三轮
        assertEquals(listOf("一", "二", "三"), store.turns(source).map { it.userText })
    }

    /** 分支带走标题、网页来源和分支来源,不带走置顶。 */
    @Test fun branchCopiesTitlePageAndOriginButNotPin() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("查天气", "晴", "succeeded"))
        store.setTitle(source, "原对话")
        store.setPinned(source, true, at = 1L)
        val page = PageOrigin("https://a.example/", "a.example", "示例")
        store.setPageOrigin(source, page)
        val target = store.newConversation()
        val origin = BranchOrigin(source, 0, afterTurn = true, at = 123L)
        assertTrue(store.branch(source, target, 0, title = "原对话 · 分支", origin = origin))
        val again = ConversationStore(dir)
        assertEquals("原对话 · 分支", again.title(target))
        assertEquals(page, again.pageOrigin(target))
        assertEquals(origin, again.branchOrigin(target))
        assertEquals(null, again.pinnedAt(target))
    }

    /** 源不存在、源文件损坏、轮次越界、目标已有对话文件:都返回 false,什么都不写。 */
    @Test fun branchRejectsBadInput() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        store.append(source, Turn("二", "乙", "succeeded"))
        val target = store.newConversation()

        assertFalse(store.branch("missing", target, 0))
        assertFalse(java.io.File(dir, "$target.json").exists())

        java.io.File(dir, "broken.json").writeText("{not json")
        assertFalse(store.branch("broken", target, 0))

        assertFalse(store.branch(source, target, throughTurn = 2))
        assertFalse(store.branch(source, target, throughTurn = -1))
        assertFalse(java.io.File(dir, "$target.json").exists())
        assertFalse(java.io.File(dir, "$target.branch").exists())

        store.append(target, Turn("已有", "好", "succeeded"))
        assertFalse(store.branch(source, target, 0))
        assertEquals(listOf("已有"), store.turns(target).map { it.userText })
    }

    /** 分支可以再分支,轮数按上一级的分支内容算,来源指向上一个对话。 */
    @Test fun branchOfBranchWorks() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        store.append(source, Turn("二", "乙", "succeeded"))
        store.append(source, Turn("三", "丙", "succeeded"))
        val middle = store.newConversation()
        assertTrue(store.branch(source, middle, 2, origin = BranchOrigin(source, 2, afterTurn = true, at = 1L)))
        val leaf = store.newConversation()
        assertTrue(store.branch(middle, leaf, 0, origin = BranchOrigin(middle, 0, afterTurn = true, at = 2L)))
        assertEquals(listOf("一"), store.turns(leaf).map { it.userText })
        assertEquals(middle, store.branchOrigin(leaf)?.parentId)
        assertEquals(source, store.branchOrigin(middle)?.parentId)
    }

    /** 删对话时分支来源一起删掉。 */
    @Test fun deleteRemovesBranchSidecar() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        val target = store.newConversation()
        assertTrue(store.branch(source, target, 0, origin = BranchOrigin(source, 0, afterTurn = true, at = 1L)))
        val origin = java.io.File(dir, "$target.branch")
        assertTrue(origin.isFile)
        store.delete(target)
        assertFalse(origin.exists())
        assertEquals(null, store.branchOrigin(target))
    }

    /** 列表带上分支来源;普通对话、没有 .branch 的旧对话为 null。 */
    @Test fun listExposesBranchOrigin() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        val target = store.newConversation()
        val origin = BranchOrigin(source, 0, afterTurn = true, at = 9L)
        assertTrue(store.branch(source, target, 0, origin = origin))
        val listed = ConversationStore(dir).list().associateBy { it.id }
        assertEquals(origin, listed.getValue(target).branchOf)
        assertEquals(null, listed.getValue(source).branchOf)
    }

    /** 从用户消息重新问:只复制这一轮之前的轮次,来源记 after=false。 */
    @Test fun branchBeforeCopiesOnlyEarlierTurns() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        store.append(source, Turn("二", "乙", "succeeded"))
        store.append(source, Turn("三", "丙", "succeeded"))
        val page = PageOrigin("https://a.example/", "a.example", "示例")
        store.setPageOrigin(source, page)
        val target = store.newConversation()
        val origin = BranchOrigin(source, 1, afterTurn = false, at = 2L)

        assertTrue(store.branchBefore(source, target, beforeTurn = 1, title = "原对话 · 分支", origin = origin))

        assertEquals(listOf("一"), ConversationStore(dir).turns(target).map { it.userText })
        assertEquals(origin, store.branchOrigin(target))
        assertEquals(page, store.pageOrigin(target))
        assertEquals(listOf("一", "二", "三"), store.turns(source).map { it.userText })
    }

    /** 第一轮之前没有轮次:分支是空的,不进侧栏;标题和来源已经写好,第一句话存进来后接着用。 */
    @Test fun branchBeforeTheFirstTurnMakesAnEmptyBranch() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        val target = store.newConversation()
        val origin = BranchOrigin(source, 0, afterTurn = false, at = 3L)

        assertTrue(store.branchBefore(source, target, beforeTurn = 0, title = "一 · 分支", origin = origin))

        assertEquals(emptyList<Turn>(), store.turns(target))
        assertTrue(java.io.File(dir, "$target.json").isFile)
        assertTrue(store.list().none { it.id == target })
        assertEquals("一 · 分支", store.title(target))
        assertEquals(origin, store.branchOrigin(target))
        store.append(target, Turn("换个问法", "另一个答", "succeeded"))
        assertEquals(listOf("换个问法"), store.turns(target).map { it.userText })
        assertTrue(store.list().any { it.id == target })
    }

    /** 重新问也拒绝坏输入:源不存在、轮次越界、目标已有文件。 */
    @Test fun branchBeforeRejectsBadInput() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        val target = store.newConversation()

        assertFalse(store.branchBefore("missing", target, 0))
        assertFalse(store.branchBefore(source, target, 1))
        assertFalse(store.branchBefore(source, target, -1))
        assertFalse(java.io.File(dir, "$target.json").exists())

        store.append(target, Turn("已有", "好", "succeeded"))
        assertFalse(store.branchBefore(source, target, 0))
        assertEquals(listOf("已有"), store.turns(target).map { it.userText })
    }

    /** 备份带上置顶、网页来源、分支来源、话题;恢复时不盖掉本机已有的,读不懂的不写;正文被替换时话题跟着换。 */
    @Test fun sidecarsRoundTripWithoutOverwritingLocal() {
        val a = ConversationStore(tmp.newFolder("a"))
        val id = a.newConversation()
        a.append(id, Turn("一", "好", "succeeded")); a.append(id, Turn("二", "好", "succeeded"))
        a.setPinned(id, true, at = 42L)
        a.setPageOrigin(id, PageOrigin("https://e.com/x", "e.com", "页"))
        a.addTopic(id, 1, "新话题", at = 7L)
        val meta = a.sidecars(id)
        assertEquals(setOf("pin", "page", "topics", "body"), meta.keys)

        val b = ConversationStore(tmp.newFolder("b"))
        b.importRaw(id, a.rawJson(id)!!.first, "标题", 1L)
        assertEquals(4, b.importSidecars(id, meta + ("branch" to "not json") + ("evil" to "x")))
        assertEquals(42L, b.pinnedAt(id))
        assertEquals("e.com", b.pageOrigin(id)?.host)
        assertEquals(listOf(0, 1), b.topics(id).map { it.start })
        assertEquals(null, b.branchOrigin(id))

        b.setPinned(id, true, at = 99L)
        assertEquals(0, b.importSidecars(id, mapOf("pin" to "1")))
        assertEquals(99L, b.pinnedAt(id))
        assertEquals(1, b.importSidecars(id, mapOf("topics" to "[]"), replace = true))
        assertEquals(listOf(0), b.topics(id).map { it.start })
    }

    /** 发出时先存进行中的一轮,过程中补上,结束时换成结局:始终只有一轮;进行中的不进 turns/records,列表里列出并标进行中。 */
    @Test fun runningTurnIsFinishedInPlace() {
        val dir = tmp.newFolder("c")
        val s = ConversationStore(dir)
        val id = s.newConversation()
        s.startTurn(id, Turn("订票", "", "running", runKey = "k1", at = 5))
        s.startTurn(id, Turn("订票", "", "running", runKey = "k1", at = 5))
        assertEquals(emptyList<Turn>(), s.turns(id))
        // 0.6.14 S12:新对话里第一个任务还在跑也列进历史记录,标题先用第一句话,标着进行中
        assertEquals(listOf(Triple(id, "订票", true)), s.list().map { Triple(it.id, it.title, it.running) })
        assertEquals(1, s.turns(id, includeRunning = true).size)
        assertTrue(s.updateRunning(id, "k1") { it.copy(runId = "r1", steers = listOf("要靠窗")) })
        assertEquals("r1", ConversationStore(dir).turns(id, includeRunning = true).single().runId)
        // 途中写给用户的回复也存进进行中的那一轮,等用户时被杀也不丢
        assertTrue(s.updateRunning(id, "k1") { it.copy(replies = listOf("西直门站有直达"), replyTimes = listOf(7L)) })
        assertEquals(listOf("西直门站有直达"), ConversationStore(dir).turns(id, includeRunning = true).single().replies)
        assertTrue(s.updateRunning(id, "k1") { it.copy(replies = emptyList(), replyTimes = emptyList()) })

        s.finishTurn(id, "k1", Turn("订票", "订好了", "succeeded", runId = "r1", steers = listOf("要靠窗"), at = 5, endedAt = 9))

        val all = ConversationStore(dir).turns(id, includeRunning = true)
        assertEquals(1, all.size)
        assertEquals(Turn("订票", "订好了", "succeeded", runId = "r1", steers = listOf("要靠窗"), at = 5, endedAt = 9, runKey = "k1"), all.single())
        assertEquals(all, s.turns(id))
        assertFalse(s.list().single().running)
        // 结束之后迟到的过程更新不盖结局
        assertFalse(s.updateRunning(id, "k1") { it.copy(steers = emptyList()) })
        assertEquals("succeeded", s.turns(id).single().status)
    }

    /** 没有进行中那条(旧版本开始的任务、先存失败):照旧接一轮;已被善后改成中断的,用任务自己的结局换掉那条中断。 */
    @Test fun finishTurnFallsBackToAppendAndReplacesInterrupted() {
        val s = ConversationStore(tmp.newFolder("c"))
        val id = s.newConversation()
        s.append(id, Turn("旧的", "好", "succeeded"))
        s.finishTurn(id, null, Turn("没编号", "好", "succeeded"))
        s.finishTurn(id, "k9", Turn("新的", "好", "succeeded"))
        assertEquals(listOf("旧的", "没编号", "新的"), s.turns(id).map { it.userText })

        s.startTurn(id, Turn("被杀", "", "running", runKey = "k2"))
        s.finishTurn(id, "k2", Turn("被杀", "任务中断了", "failed", runKey = "k2"))
        s.finishTurn(id, "k2", Turn("被杀", "已取消", "cancelled"))
        assertEquals(listOf("succeeded", "succeeded", "succeeded", "cancelled"), s.turns(id).map { it.status })
    }

    /** 进行中的轮在后面时,分支和删话题按已结束的轮数,进行中的那条不被复制也不被删。 */
    @Test fun branchAndTopicsIgnoreRunningTurn() {
        val s = ConversationStore(tmp.newFolder("c"))
        val id = s.newConversation()
        s.append(id, Turn("一", "1", "succeeded"))
        s.append(id, Turn("二", "2", "succeeded"))
        s.startTurn(id, Turn("三", "", "running", runKey = "k3"))
        assertFalse(s.branch(id, "b1", 2))
        assertTrue(s.branch(id, "b2", 1))
        assertEquals(listOf("一", "二"), s.turns("b2", includeRunning = true).map { it.userText })
        assertTrue(s.addTopic(id, 1, "另一件"))
        assertEquals(1, s.deleteTopic(id, 1))
        assertEquals(listOf("一", "三"), s.turns(id, includeRunning = true).map { it.userText })
    }

    /** 归档的对话默认不进侧栏;要全部时用 includeArchived;换个实例也还在,取消归档后回来。 */
    @Test fun archivedConversationsHiddenUntilRequested() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        store.append("a", Turn("查天气", "晴", "succeeded"))
        store.append("b", Turn("订票", "好了", "succeeded"))

        assertTrue(store.setArchived("a", true, at = 123L))
        assertEquals(123L, store.archivedAt("a"))
        assertEquals(listOf("b"), store.list().map { it.id })
        assertEquals(setOf("a", "b"), store.list(includeArchived = true).map { it.id }.toSet())
        assertEquals(123L, store.list(includeArchived = true).first { it.id == "a" }.archivedAt)

        val reopened = ConversationStore(dir)
        assertEquals(123L, reopened.archivedAt("a"))
        assertEquals(listOf("b"), reopened.list().map { it.id })

        assertTrue(reopened.setArchived("a", false))
        assertNull(reopened.archivedAt("a"))
        assertEquals(setOf("a", "b"), reopened.list().map { it.id }.toSet())
    }

    /** 取消归档记下恢复时间(自动归档据此给一段宽限);删对话时一起删。 */
    @Test fun unarchiveRecordsTheRestoreTime() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        store.append("a", Turn("查天气", "晴", "succeeded"))
        store.setArchived("a", true, at = 1L)

        assertTrue(store.setArchived("a", false, at = 456L))
        assertEquals(456L, store.restoredAt("a"))
        assertEquals(456L, ConversationStore(dir).list(includeArchived = true).single().restoredAt)

        store.delete("a")
        assertFalse(File(dir, "a.restored").exists())
        assertNull(ConversationStore(dir).restoredAt("a"))
    }

    /** 删掉归档的对话时,旁文件一起删;用新实例看,免得进程里的删除记录挡住。 */
    @Test fun deleteRemovesArchiveSidecar() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        store.append("a", Turn("查天气", "晴", "succeeded"))
        store.setArchived("a", true, at = 1L)
        assertTrue(File(dir, "a.archive").isFile)

        store.delete("a")

        assertFalse(File(dir, "a.archive").exists())
        assertNull(ConversationStore(dir).archivedAt("a"))
        assertTrue(ConversationStore(dir).list(includeArchived = true).isEmpty())
    }

    /** 从归档的对话分出来的分支是新的、活跃的,不继承归档。 */
    @Test fun branchDoesNotInheritArchive() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        store.setArchived(source, true, at = 1L)
        val target = store.newConversation()

        assertTrue(store.branch(source, target, 0))

        assertNull(store.archivedAt(target))
        assertTrue(store.list().any { it.id == target })
        assertTrue(store.list().none { it.id == source })
    }

    /** 归档旁文件读不懂时当作没归档,不挡住列表。 */
    @Test fun corruptArchiveFileIsTreatedAsActive() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        store.append("a", Turn("查天气", "晴", "succeeded"))
        File(dir, "a.archive").writeText("not-a-time")

        assertNull(store.archivedAt("a"))
        assertEquals(listOf("a"), store.list().map { it.id })
    }

    /** 归档的对话来了新的一轮就自动取消归档;只改已有那一轮、只改标题不算。 */
    @Test fun appendClearsArchiveButEditingAnExistingTurnDoesNot() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        store.append("a", Turn("查天气", "晴", "succeeded"))
        store.setArchived("a", true, at = 1L)

        store.updateTurn("a", runId = "missing") { it }
        store.setTitle("a", "天气")
        assertEquals(1L, store.archivedAt("a"))

        store.append("a", Turn("那明天呢", "也晴", "succeeded"))

        assertNull(store.archivedAt("a"))
        assertTrue(store.list().any { it.id == "a" })
    }

    /** 删对话时把代次持久加一:运行按旧代次收尾写回的那一轮被丢弃,不会把已删的对话写回来。 */
    @Test fun staleRunWriteDoesNotReviveADeletedConversation() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val id = store.newConversation()
        val runEpoch = store.epoch(id)
        store.append(id, Turn("查天气", "晴", "succeeded"))

        store.delete(id)
        assertEquals(runEpoch + 1, store.epoch(id))

        store.append(id, Turn("查天气", "已停止", "cancelled", runId = "r1"), runEpoch = runEpoch)
        store.startTurn(id, Turn("查天气", "", ai.xianhuang.agent.core.agent.Conversation.RUNNING, runKey = "k1"), runEpoch = runEpoch)
        store.finishTurn(id, "k1", Turn("查天气", "晴", "succeeded"), runEpoch = runEpoch)

        assertEquals(emptyList<Turn>(), store.turns(id, includeRunning = true))
        assertTrue(store.list(includeArchived = true).isEmpty())
        assertFalse(java.io.File(dir, "$id.json").exists())
        // 墓碑还在:标题这类旁文件也写不回来
        assertFalse(store.setTitle(id, "天气"))
        assertFalse(java.io.File(dir, "$id.title").exists())
    }

    /** 删掉之后新触发的运行取到的是加过的新代次:照旧能在原对话编号下写出首条结果(定时计划不因删除失效)。 */
    @Test fun writeWithTheCurrentEpochStartsAFreshConversationAfterDelete() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val id = store.newConversation()
        val staleEpoch = store.epoch(id)
        store.append(id, Turn("每天查天气", "昨天晴", "succeeded"))
        store.delete(id)

        val freshEpoch = store.epoch(id)
        store.append(id, Turn("每天查天气", "昨天晴", "succeeded", runId = "run-old"), runEpoch = staleEpoch)
        assertTrue(store.turns(id).isEmpty())

        store.append(id, Turn("每天查天气", "今天晴", "succeeded", runId = "run-new"), runEpoch = freshEpoch)
        assertEquals(listOf("今天晴"), store.turns(id).map { it.outcome })
        assertEquals(listOf(id), store.list().map { it.id })

        // 两个运行交错:旧运行再晚一步写回仍被拒收,新结果原样留着
        store.append(id, Turn("每天查天气", "旧运行补的", "cancelled", runId = "run-old"), runEpoch = staleEpoch)
        assertEquals(listOf("今天晴"), store.turns(id).map { it.outcome })
    }

    /** 代次跨进程留着:重新打开的 ConversationStore 没有进程内墓碑,旧代次的写回照样被拒。 */
    @Test fun staleEpochIsRejectedByANewStoreInstance() {
        val dir = tmp.newFolder("c")
        val first = ConversationStore(dir)
        val id = first.newConversation()
        val runEpoch = first.epoch(id)
        first.append(id, Turn("查天气", "晴", "succeeded"))
        first.delete(id)

        val reopened = ConversationStore(dir)
        assertEquals(runEpoch + 1, reopened.epoch(id))
        reopened.append(id, Turn("查天气", "补上的", "succeeded"), runEpoch = runEpoch)

        assertTrue(reopened.turns(id).isEmpty())
        assertTrue(reopened.list().isEmpty())
        assertFalse(java.io.File(dir, "$id.json").exists())
    }

    /** 代次落不了盘就不删:历史还在,不会出现「历史删了、代次还是旧的」。 */
    @Test fun deleteRefusesWhenTheEpochCannotBePersisted() {
        val dir = tmp.newFolder("c")
        val store = ConversationStore(dir)
        val id = store.newConversation()
        store.append(id, Turn("查天气", "晴", "succeeded"))
        val blocker = java.io.File(dir, "$id.epoch.tmp")
        assertTrue(blocker.mkdir())
        java.io.File(blocker, "keep").writeText("data")

        assertThrows(IOException::class.java) { store.delete(id) }
        assertEquals(listOf(id), store.list().map { it.id })
        assertEquals(0L, store.epoch(id))

        blocker.deleteRecursively()
        store.delete(id)
        assertFalse(java.io.File(dir, "$id.json").exists())
        assertEquals(1L, store.epoch(id))
    }
}
