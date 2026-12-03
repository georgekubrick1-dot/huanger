package ai.xianhuang.agent.realtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeProtocolTest {
    @Test
    fun wsUrlSwapsSchemeAndAppendsWs() {
        assertEquals("wss://test-api.example.com/huanger/api/ws", RealtimeProtocol.wsUrl("https://test-api.example.com/huanger/api"))
        assertEquals("wss://a.b/huanger/api/ws", RealtimeProtocol.wsUrl("https://a.b/huanger/api/"))
        assertEquals("wss://api.example.com/ws", RealtimeProtocol.wsUrl("https://api.example.com"))
        assertEquals("wss://api.example.com/ws", RealtimeProtocol.wsUrl("https://api.example.com/"))
        assertEquals("ws://10.0.2.2:3000/ws", RealtimeProtocol.wsUrl("http://10.0.2.2:3000"))
    }

    @Test
    fun parsesControlFrames() {
        assertEquals(ServerFrame.Ready("acc1"), RealtimeProtocol.parse("""{"type":"ready","accountId":"acc1"}"""))
        assertEquals(ServerFrame.Pong, RealtimeProtocol.parse("""{"type":"pong"}"""))
        assertEquals(ServerFrame.TokenExpiring("2026-11-06T10:00:00Z"), RealtimeProtocol.parse("""{"type":"token_expiring","expiresAt":"2026-11-06T10:00:00Z"}"""))
        assertEquals(ServerFrame.Error("FORBIDDEN", "planning-task:1"), RealtimeProtocol.parse("""{"type":"error","code":"FORBIDDEN","channel":"planning-task:1"}"""))
        assertTrue(RealtimeProtocol.parse("not json") is ServerFrame.Unknown)
        assertTrue(RealtimeProtocol.parse("""{"type":"something_new"}""") is ServerFrame.Unknown)
    }

    @Test
    fun parsesImMessage() {
        val f = RealtimeProtocol.parse(
            """{"type":"event","channel":"account:a","event":"im.message","data":{"conversationId":"c1","messageId":"m1",
              "sequence":"12","juggleMessageId":"j1","senderAccountId":"b","title":"小王","preview":"在吗","notify":false,"extra":1}}""",
        ) as ServerFrame.Event
        assertEquals("account:a", f.channel)
        assertEquals(RealtimeEvent.ImMessage("c1", "m1", 12, "j1", "b", "小王", "在吗", false), f.event)
    }

    @Test
    fun imMessageWithoutIdsIsIgnoredAndMissingNotifyDefaultsTrue() {
        assertNull((RealtimeProtocol.parse("""{"type":"event","channel":"x","event":"im.message","data":{"conversationId":"c1"}}""") as ServerFrame.Event).event)
        val e = RealtimeProtocol.event("im.message", kotlinx.serialization.json.Json.parseToJsonElement(
            """{"conversationId":"c","messageId":"m","sequence":3,"juggleMessageId":null}""") as kotlinx.serialization.json.JsonObject) as RealtimeEvent.ImMessage
        assertTrue(e.notify)
        assertNull(e.juggleMessageId)
        assertEquals(3L, e.sequence)
    }

    @Test
    fun parsesInboxAndMembershipEvents() {
        val inbox = (RealtimeProtocol.parse(
            """{"type":"event","channel":"account:a","event":"inbox.message","data":{"id":"n1","category":"ROUTE","eventType":"route.closed",
              "title":"t","summary":"s","targetType":"ROUTE","targetId":"r1","occurredAt":"2026-11-06T00:00:00Z","notify":true}}""",
        ) as ServerFrame.Event).event
        assertEquals(RealtimeEvent.InboxMessage("n1", "ROUTE", "route.closed", "t", "s", "ROUTE", "r1", "2026-11-06T00:00:00Z", true), inbox)
        assertEquals(RealtimeEvent.InboxChanged, (RealtimeProtocol.parse("""{"type":"event","channel":"a","event":"inbox.changed","data":{}}""") as ServerFrame.Event).event)
        val up = (RealtimeProtocol.parse(
            """{"type":"event","channel":"a","event":"membership.upgraded","data":{"upgrades":[{"kind":"TRACK","code":"explorer","name":"探索","fromLevel":1,"toLevel":2}]}}""",
        ) as ServerFrame.Event).event as RealtimeEvent.MembershipUpgraded
        assertEquals(listOf(RealtimeEvent.MembershipUpgraded.Upgrade("TRACK", "explorer", "探索", 1, 2)), up.upgrades)
        assertNull((RealtimeProtocol.parse("""{"type":"event","channel":"a","event":"route.progress","data":{}}""") as ServerFrame.Event).event)
    }

    @Test
    fun parsesSyncHandoffEvents() {
        val req = (RealtimeProtocol.parse(
            """{"type":"event","channel":"account:a","event":"sync.handoff","data":{"action":"requested","id":"00112233445566778899aabbccddeeff","kid":"deadbeef","fingerprint":"300c9c9603b92a4b39ed3958bf924011","deviceName":"Xiaomi 15","expiresAt":1732000300000}}""",
        ) as ServerFrame.Event).event
        assertEquals(
            RealtimeEvent.SyncHandoff("requested", "00112233445566778899aabbccddeeff", "deadbeef", "300c9c9603b92a4b39ed3958bf924011", "Xiaomi 15", 1732000300000L),
            req,
        )
        val app = (RealtimeProtocol.parse(
            """{"type":"event","channel":"account:a","event":"sync.handoff","data":{"action":"approved","id":"00112233445566778899aabbccddeeff","kid":"deadbeef"}}""",
        ) as ServerFrame.Event).event
        assertEquals(
            RealtimeEvent.SyncHandoff("approved", "00112233445566778899aabbccddeeff", "deadbeef", null, null, null),
            app,
        )
        val rej = (RealtimeProtocol.parse(
            """{"type":"event","channel":"account:a","event":"sync.handoff","data":{"action":"rejected","id":"00112233445566778899aabbccddeeff","kid":"deadbeef"}}""",
        ) as ServerFrame.Event).event
        assertEquals(RealtimeEvent.SyncHandoff("rejected", "00112233445566778899aabbccddeeff", "deadbeef", null, null, null), rej)
        assertNull((RealtimeProtocol.parse("""{"type":"event","channel":"account:a","event":"sync.handoff","data":{"action":"unknown","id":"1","kid":"k"}}""") as ServerFrame.Event).event)
        assertTrue(RealtimeProtocol.SUPPORTED_EVENTS.contains("sync.handoff"))
    }

    @Test
    fun authMessage() {
        assertEquals("""{"type":"auth","accessToken":"tok"}""", RealtimeProtocol.auth("tok"))
    }

    @Test
    fun backoffDoublesUpTo30sAndResets() {
        val b = Backoff()
        assertEquals(listOf(1_000L, 2_000, 4_000, 8_000, 16_000, 30_000, 30_000), List(7) { b.next() })
        b.reset()
        assertEquals(1_000L, b.next())
        assertEquals(30_000L, b.max())
        repeat(100) { b.next() }
        assertEquals(30_000L, b.next())
    }
}
