package ai.xianhuang.agent.im

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 名片消息(ADR 0037):后端历史、SDK 自定义类型 `jingyu:contact-card` 的解析与合并。 */
class ContactCardTest {
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test
    fun parsesBackendContactCard() {
        val m = Wire.message(obj("""{"id":"m1","clientMessageId":"c-1","sequence":3,"senderAccountId":"me","kind":"CONTACT_CARD",
            "text":"[名片] 小晃","image":null,"status":"SENT","juggleMessageId":"j1",
            "contactCard":{"accountId":"u2","displayName":"小晃晃","avatarUrl":"https://oss/a.jpg","intro":"周末见","available":true}}"""), "me")
        assertEquals(ChatMessage.Kind.ContactCard, m.kind)
        assertEquals("[名片] 小晃", m.text)
        assertEquals(ChatContactCard("u2", "小晃晃", "https://oss/a.jpg", "周末见", true), m.card)
    }

    @Test
    fun unavailableCardKeepsFlag() {
        val m = Wire.message(obj("""{"id":"m1","kind":"CONTACT_CARD","text":"[名片] 小晃",
            "contactCard":{"accountId":"u2","displayName":"小晃","avatarUrl":null,"intro":null,"available":false}}"""), "me")
        assertFalse(m.card!!.available)
        assertNull(m.card!!.avatarUrl)
    }

    @Test
    fun cardWithoutPayloadFallsBackToText() {
        val m = Wire.message(obj("""{"id":"m1","kind":"CONTACT_CARD","text":"[名片] 小晃","contactCard":null}"""), "me")
        assertEquals(ChatMessage.Kind.Text, m.kind)
        assertEquals("[名片] 小晃", m.text)
    }

    @Test
    fun sdkCustomTypeParsesOnlyContactCards() {
        val card = Wire.sdkCard(
            "jingyu:contact-card", """{"accountId":"u2","displayName":"小晃","intro":"周末见","version":1}""",
        )
        assertEquals(ChatContactCard("u2", "小晃", null, "周末见", true), card)
        assertNull(Wire.sdkCard("jingyu:route", """{"accountId":"u2"}"""))
        assertNull(Wire.sdkCard("jingyu:contact-card", "not json"))
        assertNull(Wire.sdkCard("jingyu:contact-card", """{"displayName":"x"}"""))
    }

    @Test
    fun backendCardReplacesSdkCopy() {
        val sdk = ChatMessage(
            key = "j:j1", id = null, juggleMessageId = "j1", clientMessageId = null, sequence = null, senderAccountId = "u1",
            mine = false, kind = ChatMessage.Kind.ContactCard, text = "[名片] 小晃", image = null, status = ChatMessage.Status.Sent,
            sentAt = null, source = ChatMessage.Source.Sdk, card = ChatContactCard("u2", "小晃", null, null),
        )
        val backend = sdk.copy(key = "m:m1", id = "m1", sequence = 5, source = ChatMessage.Source.Backend,
            card = ChatContactCard("u2", "小晃晃", "https://oss/a.jpg", null))
        val merged = MessageMerger().merge(sdk, 0).merge(backend, 1).messages
        assertEquals(1, merged.size)
        assertEquals("小晃晃", merged.single().card!!.displayName)
        assertEquals("j:j1", merged.single().key)
    }
}
