package ai.xianhuang.agent.chat

import ai.xianhuang.agent.account.SyncedFingerprints
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 0.6.14 重测 C 组荣耀「换号核查」:云同步拉下来的旧对话在历史里全显示成登录那一刻,登录后又全回写了一遍云端。 */
class ConversationImportTimeTest {
    @get:Rule val temp = TemporaryFolder()

    private val nov8 = 1_794_000_000_000L // 2026-11-08 前后
    private val pulledAt = System.currentTimeMillis()

    private fun conv(vararg t: String) = t.joinToString(",", "[", "]")

    @Test fun lastMessageTimeIsLatestOfTurnTimes() {
        val json = conv(
            """{"userText":"a","outcome":"好","status":"succeeded","at":${nov8},"endedAt":${nov8 + 10_000}}""",
            """{"userText":"b","outcome":"好","status":"succeeded","at":${nov8 + 60_000},"narrationTimes":[${nov8 + 61_000}],"replyTimes":[${nov8 + 62_000}],""" +
                """"interactions":[{"kind":"ask","at":${nov8 + 63_000},"answeredAt":${nov8 + 64_000}}],"endedAt":${nov8 + 65_000}}""",
        )
        assertEquals(nov8 + 65_000, ConversationStore.lastMessageAt(Json.parseToJsonElement(json).jsonArray))
        assertNull(ConversationStore.lastMessageAt(Json.parseToJsonElement(conv("""{"userText":"旧","outcome":"","status":"succeeded"}""")).jsonArray))
    }

    @Test fun pulledConversationShowsOriginalTimeNotPullTime() {
        val store = ConversationStore(temp.newFolder()) { "a" }
        val json = conv("""{"userText":"杭州秋季景点","outcome":"好","status":"succeeded","at":${nov8},"endedAt":${nov8 + 5_000}}""")
        assertTrue(store.importRaw("c1", json, "杭州秋季景点", fallbackAt = nov8 + 999_000))
        val s = store.list().single { it.id == "c1" }
        // 文件系统的修改时间精度可能是秒
        assertTrue("updatedAt=${s.updatedAt}", kotlin.math.abs(s.updatedAt - (nov8 + 5_000)) < 2_000)
        assertTrue(s.updatedAt < pulledAt - 86_400_000L)
        assertEquals(s.updatedAt, store.rawJson("c1")!!.second)
    }

    @Test fun recordWithoutTimesFallsBackToCloudTime() {
        val store = ConversationStore(temp.newFolder()) { "a" }
        assertTrue(store.importRaw("c2", conv("""{"userText":"旧","outcome":"好","status":"succeeded"}"""), null, fallbackAt = nov8))
        assertTrue(kotlin.math.abs(store.list().single().updatedAt - nov8) < 2_000)
    }

    @Test fun listOrdersPulledConversationsByOriginalTime() {
        val store = ConversationStore(temp.newFolder()) { "a" }
        store.importRaw("old", conv("""{"userText":"old","outcome":"","status":"succeeded","at":${nov8}}"""), null, 0L)
        store.importRaw("newer", conv("""{"userText":"newer","outcome":"","status":"succeeded","at":${nov8 + 86_400_000L}}"""), null, 0L)
        assertEquals(listOf("newer", "old"), store.list().map { it.id })
    }

    @Test fun pulledUnchangedConversationIsNotUploadedBack() {
        val prefs = HashMap<String, String>()
        val synced = SyncedFingerprints({ prefs[it] }, { k, v -> prefs[k] = v })
        assertTrue(synced.needsUpload("acc:c1", "h1"))
        synced.recordPulled("acc:c1", "h1")
        assertFalse("拉下来没变的不回写", synced.needsUpload("acc:c1", "h1"))
        assertTrue("本机接着聊了(指纹变了)才传", synced.needsUpload("acc:c1", "h2"))
    }
}
