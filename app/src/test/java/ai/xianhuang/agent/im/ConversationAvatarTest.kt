package ai.xianhuang.agent.im

import ai.xianhuang.agent.realtime.RealtimeAuth
import ai.xianhuang.agent.ui.biz.BizApiPages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationAvatarTest {
    private val auth = object : RealtimeAuth {
        override val baseUrl = "https://example.invalid"
        override val accountId = MutableStateFlow<String?>("me")
        override suspend fun accessToken(): String? = null
        override suspend fun refreshAccessToken(): String? = null
    }
    private val backend = HttpImBackend(OkHttpClient(), auth) { "me" }

    @Test fun profileAvatarSurvivesParsingAndPageMapping() {
        val c = backend.conversationOf(Json.parseToJsonElement("""
            {"id":"c1","title":"小王","peer":{"accountId":"peer","displayName":"小王","avatarUrl":"https://example.invalid/current-avatar"},"canSend":true,"unreadCount":2}
        """).jsonObject)
        assertEquals("https://example.invalid/current-avatar", c.peerAvatarUrl)
        val page = BizApiPages.conv(c)
        assertEquals(c.peerAvatarUrl, page.avatarUrl)
        assertEquals("peer", page.peerAccountId)
        assertEquals(2, page.unread)
    }

    @Test fun missingNullAndBlankAvatarKeepDefaultFallback() {
        for (peer in listOf("null", "{}", "{\"avatarUrl\":null}", "{\"avatarUrl\":\"\"}", "{\"avatarUrl\":\"  \"}")) {
            val c = backend.conversationOf(Json.parseToJsonElement("""{"id":"c1","peer":$peer}""").jsonObject)
            assertNull(c.peerAvatarUrl)
            assertNull(BizApiPages.conv(c).avatarUrl)
        }
    }
}
