package ai.xianhuang.agent.core.account

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom

class AccountSealTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_000L
    private fun seal(root: File, chunk: Int = 1 shl 20) = AccountSeal(root, SecureRandom(), { now++ }, chunk)
    private fun key(b: Int = 7) = ByteArray(32) { (it * 31 + b).toByte() }

    private fun fixture(): File {
        val root = tmp.newFolder("data")
        File(root, "files/conversations").mkdirs()
        File(root, "files/conversations/a.json").writeText("{\"text\":\"你好\"}")
        File(root, "files/conversations/b.owner").writeText("acct-1")
        File(root, "files/triggers-v3.json").writeText("[{\"goal\":\"每天八点叫我\"}]")
        File(root, "files/big.bin").writeBytes(ByteArray(3_000_000) { (it % 251).toByte() })
        File(root, "files/empty.txt").writeBytes(ByteArray(0))
        File(root, "files/other.json").writeText("not personal")
        return root
    }

    private val entries = listOf("files/conversations", "files/triggers-v3.json", "files/big.bin", "files/empty.txt", "files/missing.json")

    private fun snapshot(root: File): Map<String, ByteArray> =
        root.walkTopDown().filter { it.isFile && !it.path.contains("accounts") }
            .associate { it.relativeTo(root).invariantSeparatorsPath to it.readBytes() }

    @Test fun sealThenUnsealRoundTrips() {
        val root = fixture()
        val before = snapshot(root)
        val bundles = File(root, "nobackup/accounts/h1")
        val s = seal(root, chunk = 64 * 1024)
        val r = s.seal(key(), "acct-1", entries, bundles) as AccountSeal.SealResult.Sealed
        assertEquals(5, r.files)
        assertTrue(r.kept.isEmpty())
        assertFalse(File(root, "files/conversations/a.json").exists())
        assertFalse(File(root, "files/big.bin").exists())
        assertTrue(File(root, "files/other.json").exists())
        // 密文里找不到明文
        val raw = r.bundle!!.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(raw.contains("goal"))
        assertFalse(raw.contains("acct-1"))

        val u = s.unseal(key(), "acct-1", bundles) as AccountSeal.UnsealResult.Restored
        assertEquals(5, u.files)
        assertTrue(u.conflicts.isEmpty())
        val after = snapshot(root)
        assertEquals(before.keys, after.keys)
        before.forEach { (k, v) -> assertArrayEquals(k, v, after[k]) }
        assertFalse(s.hasBundles(bundles))
    }

    @Test fun wrongKeyKeepsBundleAndTouchesNothing() {
        val root = fixture()
        val bundles = File(root, "nobackup/accounts/h1")
        val s = seal(root)
        s.seal(key(), "acct-1", entries, bundles)
        File(root, "files/triggers-v3.json").writeText("new account data")
        val r = s.unseal(key(9), "acct-1", bundles)
        assertTrue(r is AccountSeal.UnsealResult.Failed)
        assertTrue(s.hasBundles(bundles))
        assertEquals("new account data", File(root, "files/triggers-v3.json").readText())
        assertFalse(File(root, "files/conversations/a.json").exists())
        // 之后用对的钥匙仍能解开
        assertTrue(s.unseal(key(), "acct-1", bundles) is AccountSeal.UnsealResult.Restored)
        assertEquals("{\"text\":\"你好\"}", File(root, "files/conversations/a.json").readText())
    }

    @Test fun otherAccountCannotOpen() {
        val root = fixture()
        val bundles = File(root, "nobackup/accounts/h1")
        val s = seal(root)
        s.seal(key(), "acct-1", entries, bundles)
        assertTrue(s.unseal(key(), "acct-2", bundles) is AccountSeal.UnsealResult.Failed)
        assertTrue(s.hasBundles(bundles))
    }

    @Test fun existingFilesAreNeverOverwritten() {
        val root = fixture()
        val bundles = File(root, "nobackup/accounts/h1")
        val s = seal(root)
        s.seal(key(), "acct-1", entries, bundles)
        File(root, "files/triggers-v3.json").writeText("written meanwhile")
        val u = s.unseal(key(), "acct-1", bundles) as AccountSeal.UnsealResult.Restored
        assertEquals("[{\"goal\":\"每天八点叫我\"}]", File(root, "files/triggers-v3.json").readText())
        assertEquals(1, u.conflicts.size)
        assertEquals("written meanwhile", File(root, u.conflicts[0]).readText())
    }

    @Test fun tamperedOrTruncatedBundleFailsAndIsKept() {
        for (mode in listOf("flip", "truncate", "dropTail")) {
            val root = tmp.newFolder("t-$mode").also { r ->
                File(r, "files").mkdirs()
                File(r, "files/a.bin").writeBytes(ByteArray(200_000) { it.toByte() })
            }
            val bundles = File(root, "nobackup/accounts/h")
            val s = seal(root, chunk = 16 * 1024)
            val b = (s.seal(key(), "x", listOf("files"), bundles) as AccountSeal.SealResult.Sealed).bundle!!
            RandomAccessFile(b, "rw").use { f ->
                when (mode) {
                    "flip" -> { f.seek(f.length() / 2); val v = f.read(); f.seek(f.length() / 2); f.write(v xor 1) }
                    "truncate" -> f.setLength(f.length() - 5)
                    // 去掉整块最后一块：前面每块单独都能认证，只能靠「最后一块」标记发现
                    "dropTail" -> {
                        // 明文 = 条目头(1 + 2+11 + 8 + 8) + 内容 200000 + 结束标记 1
                        val plain = 30 + 200_000 + 1
                        val lastPlain = plain % (16 * 1024)
                        f.setLength(f.length() - (4 + 12 + lastPlain + 16))
                    }
                }
            }
            val r = s.unseal(key(), "x", bundles)
            assertTrue(mode, r is AccountSeal.UnsealResult.Failed)
            assertTrue(mode, b.exists())
            assertFalse(mode, File(root, "files/a.bin").exists())
        }
    }

    @Test fun failedSealKeepsAllPlaintext() {
        val root = fixture()
        val before = snapshot(root)
        // 封存目录是个文件，建不了目录
        val blocker = File(root, "nobackup").also { it.writeText("x") }
        val r = seal(root).seal(key(), "acct-1", entries, File(blocker, "accounts/h1"))
        assertTrue(r is AccountSeal.SealResult.Failed)
        val after = snapshot(root)
        before.forEach { (k, v) -> assertArrayEquals(k, v, after[k]) }
    }

    @Test fun badKeyLengthDoesNothing() {
        val root = fixture()
        val before = snapshot(root)
        val r = seal(root).seal(ByteArray(16), "acct-1", entries, File(root, "nobackup/accounts/h1"))
        assertTrue(r is AccountSeal.SealResult.Failed)
        assertEquals(before.keys, snapshot(root).keys)
    }

    @Test fun nothingToSealWritesNoBundle() {
        val root = tmp.newFolder("empty")
        val bundles = File(root, "nobackup/accounts/h1")
        val r = seal(root).seal(key(), "a", listOf("files/none"), bundles) as AccountSeal.SealResult.Sealed
        assertNull(r.bundle)
        assertTrue(seal(root).unseal(key(), "a", bundles) is AccountSeal.UnsealResult.Nothing)
    }

    @Test fun multipleBundlesRestoreInOrder() {
        val root = tmp.newFolder("multi")
        File(root, "files").mkdirs()
        val bundles = File(root, "nobackup/accounts/h")
        val s = seal(root)
        File(root, "files/a.txt").writeText("first")
        s.seal(key(), "a", listOf("files/a.txt"), bundles)
        File(root, "files/a.txt").writeText("second")
        s.seal(key(), "a", listOf("files/a.txt"), bundles)
        val u = s.unseal(key(), "a", bundles) as AccountSeal.UnsealResult.Restored
        assertEquals(2, u.bundles)
        // 后封的包后解开:最新的在原位,早的挪到旁边
        assertEquals("second", File(root, "files/a.txt").readText())
        assertEquals(1, u.conflicts.size)
        assertEquals("first", File(root, u.conflicts[0]).readText())
    }

    @Test fun pathsOutsideRootAreRejected() {
        val root = fixture()
        val r = seal(root).seal(key(), "a", listOf("../escape"), File(root, "nobackup/accounts/h"))
        assertTrue(r is AccountSeal.SealResult.Failed)
    }
}
