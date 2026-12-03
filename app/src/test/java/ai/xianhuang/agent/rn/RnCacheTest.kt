package ai.xianhuang.agent.rn

import ai.xianhuang.agent.core.account.AccountVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** RN 列表缓存:按账号分目录、key 只收安全字符、太大不写、退出登录全删。 */
class RnCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun readsBackWhatWasWrittenPerAccount() {
        val root = tmp.newFolder("rn-cache")
        assertTrue(RnCache.write(root, "a1", "inbox-v1", "[1]"))
        assertEquals("[1]", RnCache.read(root, "a1", "inbox-v1"))
        assertNull(RnCache.read(root, "a2", "inbox-v1"))
        assertTrue(RnCache.write(root, "a1", "inbox-v1", "[2]"))
        assertEquals("[2]", RnCache.read(root, "a1", "inbox-v1"))
        // 目录名是账号哈希,不露账号 id
        assertTrue(File(root, AccountVault.hash("a1")).isDirectory)
        assertFalse(File(root, "a1").exists())
    }

    @Test fun signedOutOrBadKeyReadsNullAndDoesNotWrite() {
        val root = tmp.newFolder("rn-cache")
        assertFalse(RnCache.write(root, null, "inbox-v1", "[]"))
        assertNull(RnCache.read(root, null, "inbox-v1"))
        for (key in listOf("../x", "a/b", "Inbox", "", "x".repeat(41), "a.json")) {
            assertFalse(key, RnCache.write(root, "a1", key, "[]"))
            assertNull(key, RnCache.read(root, "a1", key))
        }
        assertEquals(0, root.walk().count { it.isFile })
    }

    @Test fun tooLargeIsNotWritten() {
        val root = tmp.newFolder("rn-cache")
        assertFalse(RnCache.write(root, "a1", "inbox-v1", "x".repeat(RnCache.MAX_BYTES + 1)))
        assertNull(RnCache.read(root, "a1", "inbox-v1"))
    }

    @Test fun clearAllRemovesEveryAccount() {
        val root = tmp.newFolder("rn-cache")
        RnCache.write(root, "a1", "inbox-v1", "[]")
        RnCache.write(root, "a2", "inbox-v1", "[]")
        RnCache.clearAll(root)
        assertNull(RnCache.read(root, "a1", "inbox-v1"))
        assertNull(RnCache.read(root, "a2", "inbox-v1"))
    }
}
