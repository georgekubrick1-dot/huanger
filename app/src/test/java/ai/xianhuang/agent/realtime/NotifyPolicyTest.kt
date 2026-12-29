package ai.xianhuang.agent.realtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifyPolicyTest {
    private fun msg(id: String = "m1", jid: String? = "j1", conv: String = "c1", sender: String = "peer", notify: Boolean = true) =
        RealtimeEvent.ImMessage(conv, id, 1, jid, sender, "小王", "在吗", notify)

    @Test
    fun notifiesOnceForTheSameMessage() {
        val p = NotifyPolicy()
        assertTrue(p.shouldNotify(msg(), "me", null, appVisible = false))
        assertFalse(p.shouldNotify(msg(), "me", null, appVisible = false))
        // 同一条换了个 id 到(只带 juggle id 对上)也不弹
        assertFalse(p.shouldNotify(msg(id = "other", jid = "j1"), "me", null, appVisible = false))
    }

    @Test
    fun respectsNotifyFlagAndOwnMessages() {
        val p = NotifyPolicy()
        assertFalse(p.shouldNotify(msg(notify = false), "me", null, false))
        assertFalse(p.shouldNotify(msg(id = "m2", jid = null, sender = "me"), "me", null, false))
    }

    @Test
    fun noNotificationWhileViewingThatConversationInForeground() {
        val p = NotifyPolicy()
        assertFalse(p.shouldNotify(msg(id = "a", jid = null), "me", "c1", appVisible = true))
        // 在看别的会话、或 App 在后台(私聊页的「正在看」没来得及清):照弹
        assertTrue(p.shouldNotify(msg(id = "b", jid = null), "me", "c2", appVisible = true))
        assertTrue(p.shouldNotify(msg(id = "c", jid = null), "me", "c1", appVisible = false))
    }

    @Test
    fun rememberedIdsAreBounded() {
        val p = NotifyPolicy(capacity = 2)
        assertTrue(p.shouldNotify(msg(id = "1", jid = null), "me", null, false))
        assertTrue(p.shouldNotify(msg(id = "2", jid = null), "me", null, false))
        assertTrue(p.shouldNotify(msg(id = "3", jid = null), "me", null, false))
        // 最早的 1 已经被挤掉
        assertTrue(p.shouldNotify(msg(id = "1", jid = null), "me", null, false))
        assertFalse(p.shouldNotify(msg(id = "3", jid = null), "me", null, false))
    }
}
