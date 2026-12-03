package ai.xianhuang.agent.chat

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConversationOwnershipTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun ownershipNeverChangesOnAccountSwitch() {
        var account: String? = "a"
        val store = ConversationStore(temp.newFolder()) { account }
        val a = store.newConversation()
        account = "b"
        assertTrue(store.belongsTo(a, "a"))
        assertFalse(store.belongsTo(a, "b"))
        val b = store.newConversation()
        assertTrue(store.belongsTo(b, "b"))
        account = null
        val legacy = store.newConversation()
        assertFalse(store.belongsTo(legacy, "a"))
        assertFalse(store.belongsTo(legacy, "b"))
        assertThrows(IllegalStateException::class.java) { store.markRestoredOwner(a, "b") }
        store.append(legacy, ai.xianhuang.agent.core.agent.Turn("旧对话", "完成", "succeeded"))
        store.claimLocal(legacy, "a")
        assertTrue(store.belongsTo(legacy, "a"))
        assertThrows(IllegalStateException::class.java) { store.claimLocal(legacy, "b") }
    }

    /** 开启同步时没有归属的旧对话归入当前账号,已归属别的账号的不动。 */
    @Test fun enablingSyncClaimsOnlyUnownedConversations() {
        var account: String? = null
        val store = ConversationStore(temp.newFolder()) { account }
        store.append("legacy", ai.xianhuang.agent.core.agent.Turn("旧", "好", "succeeded"))
        account = "b"
        val other = store.newConversation()
        store.append(other, ai.xianhuang.agent.core.agent.Turn("b 的", "好", "succeeded"))
        assertEquals(1, store.claimUnowned("a"))
        assertTrue(store.belongsTo("legacy", "a"))
        assertTrue(store.belongsTo(other, "b"))
        assertEquals(0, store.claimUnowned("a"))
    }

    /** 编号在别处起好(电脑交来的任务)的新对话,头一轮落盘时归当时的账号;已有内容的旧对话不被认领。 */
    @Test fun firstTurnOfExternallyNumberedConversationGetsOwner() {
        var account: String? = null
        val store = ConversationStore(temp.newFolder()) { account }
        store.append("old", ai.xianhuang.agent.core.agent.Turn("旧", "好", "succeeded"))
        account = "a"
        store.append("old", ai.xianhuang.agent.core.agent.Turn("又一轮", "好", "succeeded"))
        assertFalse(store.belongsTo("old", "a"))
        store.append("remote-1", ai.xianhuang.agent.core.agent.Turn("电脑交来", "好", "succeeded"))
        assertTrue(store.belongsTo("remote-1", "a"))
    }

    /** 退出登录或换账号后,上一个账号的对话不列出、当前对话不再指向它;没归属的旧对话谁都看得到;清理磁盘仍能看到全部。 */
    @Test fun otherAccountsConversationsAreHidden() {
        var account: String? = "a"
        val dir = temp.newFolder()
        val store = ConversationStore(dir) { account }
        val a = store.newConversation()
        store.append(a, ai.xianhuang.agent.core.agent.Turn("a 的对话", "好", "succeeded"))
        account = null
        store.append("legacy", ai.xianhuang.agent.core.agent.Turn("旧", "好", "succeeded"))
        account = "a"
        store.setCurrent(CurrentChat.Open(a))
        assertEquals(setOf(a, "legacy"), store.list().map { it.id }.toSet())

        account = null
        assertEquals(listOf("legacy"), store.list().map { it.id })
        assertFalse(store.visible(a))
        store.forgetForeignCurrent()
        assertNull(store.currentChat())

        account = "b"
        assertEquals(listOf("legacy"), store.list().map { it.id })
        assertEquals(setOf(a, "legacy"), store.listAll().map { it.id }.toSet())
        // 重开 App 也读不回别人的当前对话
        account = "a"; store.setCurrent(CurrentChat.Open(a)); account = "b"
        assertNull(ConversationStore(dir) { account }.currentChat())

        account = "a"
        assertTrue(store.list().any { it.id == a })
    }
}
