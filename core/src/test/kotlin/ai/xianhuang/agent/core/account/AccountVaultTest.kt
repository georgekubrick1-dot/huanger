package ai.xianhuang.agent.core.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AccountVaultTest {
    @get:Rule val tmp = TemporaryFolder()

    /** 假的包装:异或一个账号相关的字节;forget 后解不开(模拟删掉 Keystore 钥)。 */
    private class FakeWrap : AccountVault.KeyWrap {
        val forgotten = HashSet<String>()
        override fun wrap(account: String, dek: ByteArray) = dek.map { (it.toInt() xor account.hashCode()).toByte() }.toByteArray()
        override fun unwrap(account: String, data: ByteArray): ByteArray {
            check(account !in forgotten) { "key gone" }
            return data.map { (it.toInt() xor account.hashCode()).toByte() }.toByteArray()
        }
        override fun forget(account: String) { forgotten += account }
    }

    private val entries = listOf("files/conversations", "files/triggers-v3.json*", "files/memory")
    private val clears = listOf("cache/tmp")
    private val dekA = ByteArray(32) { 1 }
    private val dekB = ByteArray(32) { 2 }

    private class Env(val root: File, val vault: AccountVault, val wrap: FakeWrap)

    private fun env(root: File = tmp.newFolder()): Env {
        val wrap = FakeWrap()
        return Env(root, AccountVault(root, File(root, "no_backup/accounts"), wrap, entries, clears), wrap)
    }

    /** 同一目录上「重启进程」:新对象,同一个 Keystore。 */
    private fun Env.restart() = Env(root, AccountVault(root, File(root, "no_backup/accounts"), wrap, entries, clears), wrap)

    private fun Env.write(rel: String, text: String) = File(root, rel).also { it.parentFile.mkdirs() }.writeText(text)
    private fun Env.read(rel: String): String? = File(root, rel).takeIf { it.isFile }?.readText()

    @Test fun switchAccountsHidesAndRestores() {
        var e = env()
        assertEquals(AccountVault.Startup.Nothing, e.vault.onStartup { null })
        assertEquals(AccountVault.AfterLogin.Nothing, e.vault.onSignedIn("A", dekA))
        e.write("files/conversations/c1.json", "A 的对话")
        e.write("files/triggers-v3.json", "A 的定时")
        e.write("files/triggers-v3.json.groups", "A 的分组")
        e.write("cache/tmp/x", "缓存")
        assertTrue(e.vault.plainBelongsTo("A"))

        // A 退出 → 重启时封存
        assertTrue(e.vault.onSignedOut("A"))
        e = e.restart()
        assertTrue(e.vault.onStartup { null } is AccountVault.Startup.Sealed)
        assertEquals(null, e.read("files/conversations/c1.json"))
        assertEquals(null, e.read("files/triggers-v3.json.groups"))
        assertEquals(null, e.read("cache/tmp/x"))
        assertFalse(e.vault.hasKey("A"))
        assertTrue("A" in e.wrap.forgotten)

        // B 登录:看不到 A 的,写自己的
        assertEquals(AccountVault.AfterLogin.Nothing, e.vault.onSignedIn("B", dekB))
        assertFalse(e.vault.plainBelongsTo("A"))
        assertTrue(e.vault.plainBelongsTo("B"))
        e.write("files/conversations/c2.json", "B 的对话")
        assertTrue(e.vault.onSignedOut("B"))
        e = e.restart()
        assertTrue(e.vault.onStartup { null } is AccountVault.Startup.Sealed)

        // A 重新登录(换了一把新的 Keystore 钥,DEK 从服务端取回同一把)
        e.wrap.forgotten.clear()
        assertEquals(AccountVault.AfterLogin.Restart, e.vault.onSignedIn("A", dekA))
        e = e.restart()
        assertTrue(e.vault.onStartup { "A" } is AccountVault.Startup.Unsealed)
        assertEquals("A 的对话", e.read("files/conversations/c1.json"))
        assertEquals("A 的定时", e.read("files/triggers-v3.json"))
        assertEquals("A 的分组", e.read("files/triggers-v3.json.groups"))
        assertEquals(null, e.read("files/conversations/c2.json"))
        assertTrue(e.vault.hasBundles("B"))
    }

    @Test fun noKeyMeansKeepPlaintext() {
        var e = env()
        e.vault.onStartup { null }
        // 取不到 DEK(断网/老后端)
        e.vault.onSignedIn("A", null)
        e.write("files/conversations/c1.json", "A")
        assertFalse(e.vault.onSignedOut("A"))
        e = e.restart()
        assertEquals(AccountVault.Startup.Nothing, e.vault.onStartup { null })
        assertEquals("A", e.read("files/conversations/c1.json"))
    }

    @Test fun lostKeystoreKeyKeepsPlaintext() {
        var e = env()
        e.vault.onStartup { null }
        e.vault.onSignedIn("A", dekA)
        e.write("files/memory/memory.bin", "记忆")
        e.vault.onSignedOut("A")
        e.wrap.forgotten += "A"  // 系统把 Keystore 清了
        e = e.restart()
        assertTrue(e.vault.onStartup { null } is AccountVault.Startup.Failed)
        assertEquals("记忆", e.read("files/memory/memory.bin"))
    }

    @Test fun wrongServerKeyKeepsBundle() {
        var e = env()
        e.vault.onStartup { null }
        e.vault.onSignedIn("A", dekA)
        e.write("files/memory/memory.bin", "记忆")
        e.vault.onSignedOut("A")
        e = e.restart(); e.vault.onStartup { null }
        e.wrap.forgotten.clear()
        e.vault.onSignedIn("A", dekB)  // 服务端给错了
        e = e.restart()
        assertTrue(e.vault.onStartup { "A" } is AccountVault.Startup.Failed)
        assertTrue(e.vault.hasBundles("A"))
    }

    @Test fun upgradeWhileSignedInBelongsToCurrent() {
        val root = tmp.newFolder()
        File(root, "files/conversations").mkdirs()
        File(root, "files/conversations/old.json").writeText("旧对话")
        var e = env(root)
        e.vault.onStartup { "A" }
        assertTrue(e.vault.plainBelongsTo("A"))
        assertEquals(AccountVault.AfterLogin.Nothing, e.vault.onSignedIn("A", dekA))
        assertTrue(e.vault.onSignedOut("A"))
        e = e.restart()
        assertTrue(e.vault.onStartup { null } is AccountVault.Startup.Sealed)
        assertEquals(null, e.read("files/conversations/old.json"))
    }

    @Test fun upgradeSignedOutAsksAndClaims() {
        val root = tmp.newFolder()
        File(root, "files/conversations").mkdirs()
        File(root, "files/conversations/old.json").writeText("旧对话")
        val e = env(root)
        e.vault.onStartup { null }
        assertFalse(e.vault.plainBelongsTo("B"))
        assertEquals(AccountVault.AfterLogin.AskClaim, e.vault.onSignedIn("B", dekB))
        e.vault.claimLegacy("B")
        assertTrue(e.vault.plainBelongsTo("B"))
        assertEquals("旧对话", e.read("files/conversations/old.json"))
    }

    @Test fun upgradeSignedOutDiscard() {
        val root = tmp.newFolder()
        File(root, "files/conversations").mkdirs()
        File(root, "files/conversations/old.json").writeText("旧对话")
        var e = env(root)
        e.vault.onStartup { null }
        e.vault.onSignedIn("B", dekB)
        assertEquals(AccountVault.AfterLogin.Restart, e.vault.discardLegacy("B"))
        assertEquals("旧对话", e.read("files/conversations/old.json"))
        e = e.restart(); e.vault.onStartup { "B" }
        assertEquals(null, e.read("files/conversations/old.json"))
        assertTrue(e.vault.plainBelongsTo("B"))
    }

    @Test fun neverSealsSomeoneElsesPlaintext() {
        var e = env()
        e.vault.onStartup { null }
        e.vault.onSignedIn("A", null)       // A 没拿到 DEK,明文归 A
        e.write("files/memory/m", "A")
        assertFalse(e.vault.onSignedOut("A"))  // 不封,明文留着(0.6.10)
        e = e.restart(); e.vault.onStartup { null }
        // B 登录拿到 DEK:A 的明文不直接归 B,问用户;没选之前 B 退出也不会把 A 的明文封进 B 的包
        assertEquals(AccountVault.AfterLogin.AskClaim, e.vault.onSignedIn("B", dekB))
        assertFalse(e.vault.plainBelongsTo("B"))
        assertFalse(e.vault.onSignedOut("B"))
        assertEquals("A", e.read("files/memory/m"))
    }

    /** 回归 0.6.11-18:A 退出时没封成(没取到 DEK),B 登录后选归入,B 的定时任务、云同步照常。 */
    @Test fun unsealedOtherAccountAsksThenClaims() {
        var e = env()
        e.vault.onStartup { "A" }
        e.vault.onSignedIn("A", null)
        e.write("files/triggers-v3.json", "A 的定时")
        assertFalse(e.vault.onSignedOut("A"))
        e = e.restart(); e.vault.onStartup { null }
        assertEquals(AccountVault.AfterLogin.AskClaim, e.vault.onSignedIn("B", dekB))
        assertFalse(e.vault.plainBelongsTo("B"))
        assertEquals(AccountVault.AfterLogin.Nothing, e.vault.claimLegacy("B"))
        assertTrue(e.vault.plainBelongsTo("B"))
        e = e.restart(); e.vault.onStartup { "B" }
        assertTrue(e.vault.plainBelongsTo("B"))
        assertEquals("A 的定时", e.read("files/triggers-v3.json"))
    }

    /** pm clear 后没登录就建了提醒,再登录:提醒归这个账号,照常触发。 */
    @Test fun triggerCreatedBeforeFirstLoginBelongsToAccount() {
        var e = env()
        e.vault.onStartup { null }
        e.write("files/triggers-v3.json", "登录前建的提醒")
        assertEquals(AccountVault.AfterLogin.Nothing, e.vault.onSignedIn("B", dekB))
        assertTrue(e.vault.plainBelongsTo("B"))
        e = e.restart(); e.vault.onStartup { "B" }
        assertTrue(e.vault.plainBelongsTo("B"))
    }

    @Test fun firstRunWithNothingIsClean() {
        val e = env()
        e.vault.onStartup { null }
        assertEquals(AccountVault.AfterLogin.Nothing, e.vault.onSignedIn("A", dekA))
        assertTrue(e.vault.plainBelongsTo("A"))
    }

    private fun Env.stateFile() = File(root, "no_backup/accounts/state.json")
    private val stateJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun Env.stateOnDisk(): AccountVault.State =
        stateJson.decodeFromString(AccountVault.State.serializer(), stateFile().readText())

    /** 进程在封存/解开中途被杀:磁盘上留下的就是「待办 + 尝试标记」。 */
    private fun Env.killedDuring(edit: (AccountVault.State) -> AccountVault.State) =
        stateFile().writeText(stateJson.encodeToString(AccountVault.State.serializer(), edit(stateOnDisk())))

    /** A 退出封存后重新登录,停在「待解开」(还没重启)。 */
    private fun pendingUnsealA(): Env {
        var e = env()
        e.vault.onStartup { null }
        e.vault.onSignedIn("A", dekA)
        e.write("files/conversations/c1.json", "A 的对话")
        assertTrue(e.vault.onSignedOut("A"))
        e = e.restart()
        assertTrue(e.vault.onStartup { null } is AccountVault.Startup.Sealed)
        e.wrap.forgotten.clear()
        assertEquals(AccountVault.AfterLogin.Restart, e.vault.onSignedIn("A", dekA))
        return e
    }

    @Test fun fuseClearedAfterNormalUnseal() {
        var e = pendingUnsealA()
        e = e.restart()
        assertTrue(e.vault.onStartup { "A" } is AccountVault.Startup.Unsealed)
        val s = e.stateOnDisk()
        assertEquals(null, s.unsealing)
        assertEquals(null, s.sealing)
        assertEquals(null, s.pendingUnseal)
        assertEquals("A 的对话", e.read("files/conversations/c1.json"))
    }

    @Test fun fuseClearedAfterNormalSeal() {
        var e = env()
        e.vault.onStartup { null }
        e.vault.onSignedIn("A", dekA)
        e.write("files/conversations/c1.json", "A 的对话")
        assertTrue(e.vault.onSignedOut("A"))
        e = e.restart()
        assertTrue(e.vault.onStartup { null } is AccountVault.Startup.Sealed)
        assertEquals(null, e.stateOnDisk().sealing)
        assertEquals(null, e.stateOnDisk().pendingSeal)
    }

    @Test fun fuseClearedAfterFailedUnseal() {
        var e = env()
        e.vault.onStartup { null }
        e.vault.onSignedIn("A", dekA)
        e.write("files/memory/memory.bin", "记忆")
        e.vault.onSignedOut("A")
        e = e.restart(); e.vault.onStartup { null }
        e.wrap.forgotten.clear()
        e.vault.onSignedIn("A", dekB)
        e = e.restart()
        assertTrue(e.vault.onStartup { "A" } is AccountVault.Startup.Failed)
        assertEquals(null, e.stateOnDisk().unsealing)
    }

    /** 0.7.2.8:解开改到后台线程后,第一次被杀(用户划掉、系统回收)接着做完,不丢待办。 */
    @Test fun killedOnceDuringUnsealResumes() {
        var e = pendingUnsealA()
        e.killedDuring { it.copy(unsealing = "A", attempts = 1) }
        e = e.restart()
        assertTrue(e.vault.hasStartupWork())
        assertTrue(e.vault.onStartup { "A" } is AccountVault.Startup.Unsealed)
        assertEquals("A 的对话", e.read("files/conversations/c1.json"))
        val s = e.stateOnDisk()
        assertEquals(null, s.unsealing); assertEquals(null, s.pendingUnseal); assertEquals(0, s.attempts)
        assertFalse(e.vault.hasStartupWork())
    }

    /** 解到一半被杀、部分文件已放回:重做时同内容的不再挪一份到旁边。 */
    @Test fun resumedUnsealSkipsFilesAlreadyRestored() {
        var e = pendingUnsealA()
        e.write("files/conversations/c1.json", "A 的对话")  // 上次已放回的那个
        e.killedDuring { it.copy(unsealing = "A", attempts = 1) }
        e = e.restart()
        val r = e.vault.onStartup { "A" } as AccountVault.Startup.Unsealed
        assertEquals(0, r.conflicts)
        assertEquals(listOf("c1.json"), File(e.root, "files/conversations").list()!!.toList())
    }

    @Test fun killedDuringSealResumesOnce() {
        var e = env()
        e.vault.onStartup { null }
        e.vault.onSignedIn("A", dekA)
        e.write("files/conversations/c1.json", "A 的对话")
        assertTrue(e.vault.onSignedOut("A"))
        e.killedDuring { it.copy(sealing = "A", attempts = 1) }
        File(e.root, "no_backup/accounts/A").mkdirs()
        File(e.root, "no_backup/accounts/A/sealed-1.bin.tmp").writeText("半个包")
        e = e.restart()
        assertTrue(e.vault.onStartup { null } is AccountVault.Startup.Sealed)
        assertEquals(null, e.read("files/conversations/c1.json"))
        assertFalse(File(e.root, "no_backup/accounts/A/sealed-1.bin.tmp").exists())
        e.wrap.forgotten.clear()
        e.vault.onSignedIn("A", dekA)
        e = e.restart()
        assertTrue(e.vault.onStartup { "A" } is AccountVault.Startup.Unsealed)
        assertEquals("A 的对话", e.read("files/conversations/c1.json"))
    }

    @Test fun killedDuringUnsealDoesNotLoop() {
        var e = pendingUnsealA()
        // 已经开始过 MAX_ATTEMPTS 次还被杀:保险丝放弃
        e.killedDuring { it.copy(unsealing = "A", attempts = AccountVault.MAX_ATTEMPTS) }
        e = e.restart()
        val r = e.vault.onStartup { "A" }
        assertTrue(r is AccountVault.Startup.Failed && r.what == "unseal")
        val s = e.stateOnDisk()
        assertEquals(null, s.pendingUnseal)
        assertEquals(null, s.unsealing)
        // 用户数据一律留着:封存包、dek.bin、包装钥
        assertTrue(e.vault.hasBundles("A"))
        assertTrue(e.vault.hasKey("A"))
        assertFalse("A" in e.wrap.forgotten)
        assertFalse(e.vault.needsRestart())
        // 再启动:什么都不做,App 能正常起来
        e = e.restart()
        assertEquals(AccountVault.Startup.Nothing, e.vault.onStartup { "A" })
        assertTrue(e.vault.hasBundles("A"))
    }

    @Test fun killedDuringSealDoesNotLoop() {
        var e = env()
        e.vault.onStartup { null }
        e.vault.onSignedIn("A", dekA)
        e.write("files/conversations/c1.json", "A 的对话")
        assertTrue(e.vault.onSignedOut("A"))
        e.killedDuring { it.copy(sealing = "A", attempts = AccountVault.MAX_ATTEMPTS) }
        e = e.restart()
        val r = e.vault.onStartup { null }
        assertTrue(r is AccountVault.Startup.Failed && r.what == "seal")
        val s = e.stateOnDisk()
        assertEquals(null, s.pendingSeal)
        assertEquals(null, s.sealing)
        assertEquals("A", s.plainOwner)
        assertEquals("A 的对话", e.read("files/conversations/c1.json"))
        assertTrue(e.vault.hasKey("A"))
        assertFalse("A" in e.wrap.forgotten)
        e = e.restart()
        assertEquals(AccountVault.Startup.Nothing, e.vault.onStartup { null })
    }

    @Test fun oldStateJsonWithoutFuseFieldsStillWorks() {
        var e = pendingUnsealA()
        // 旧版本写的 state.json:没有 sealing/unsealing 字段
        val old = """{"v":1,"plainOwner":null,"legacy":false,"pendingSeal":null,"pendingUnseal":"A","pendingDiscard":null}"""
        e.stateFile().writeText(old)
        e = e.restart()
        assertEquals(null, e.vault.state().unsealing)
        assertTrue(e.vault.onStartup { "A" } is AccountVault.Startup.Unsealed)
        assertEquals("A 的对话", e.read("files/conversations/c1.json"))
        assertEquals(null, e.stateOnDisk().unsealing)
    }

    @Test fun hashIsStableAndOpaque() {
        assertEquals(AccountVault.hash("acc1"), AccountVault.hash("acc1"))
        assertFalse(AccountVault.hash("acc1").contains("acc1"))
        assertEquals(24, AccountVault.hash("x").length)
    }

    /** 每次启动都在同一处被杀:最多开始 MAX_ATTEMPTS 次,之后不再重来(防循环),封存包和钥匙都在。 */
    @Test fun killedEveryTimeStopsAfterMaxAttempts() {
        var e = pendingUnsealA()
        var starts = 0
        for (i in 0 until 5) {
            e = e.restart()
            if (!e.vault.hasStartupWork()) break
            // 模拟:onStartup 刚写下尝试标记就被杀 —— 直接按它会写的样子写盘
            val s = e.stateOnDisk()
            if (s.pendingUnseal == null) break
            val tries = if (s.unsealing != null) s.attempts else 0
            if (tries >= AccountVault.MAX_ATTEMPTS) { e.vault.onStartup { "A" }; break }
            e.killedDuring { it.copy(unsealing = "A", attempts = tries + 1) }
            starts++
        }
        assertEquals(AccountVault.MAX_ATTEMPTS, starts)
        val s = e.stateOnDisk()
        assertEquals(null, s.pendingUnseal); assertEquals(null, s.unsealing)
        assertTrue(e.vault.hasBundles("A")); assertTrue(e.vault.hasKey("A"))
        assertFalse(e.vault.hasStartupWork())
    }
}
