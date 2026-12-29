package ai.xianhuang.agent.about

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 金样由 发版工具里的 test_apk_delta.py(未随仓库提供) --fixtures 生成(和发版用的同一个 Python 实现),见 resources/apk-delta/README.md。 */
class ApkDeltaTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun res(name: String): File = File(javaClass.classLoader!!.getResource("apk-delta/$name")!!.toURI())
    private val old get() = res("old.apk")
    private val new get() = res("new.apk")
    private val newSha get() = ApkDelta.sha256(new)

    private fun copy(name: String, edit: (ByteArray) -> Unit = {}): File =
        tmp.newFile().also { f -> f.writeBytes(res(name).readBytes().also(edit)) }

    @Test
    fun rebuildsTheNewApkWithBsdiffAndEntryPatches() {
        for (patch in listOf("ok.xhdelta", "entries.xhdelta")) {
            val out = File(tmp.root, "out-$patch.apk")
            ApkDelta.apply(old, res(patch), out, newSha, new.length())
            assertArrayEquals(new.readBytes(), out.readBytes())
            assertFalse(File(out.path + ".part").exists())
        }
        val h = ApkDelta.readHeader(res("ok.xhdelta"))
        assertEquals(ApkDelta.sha256(old), h.oldSha256)
        assertEquals(newSha, h.newSha256)
        assertTrue(h.xz)
    }

    private fun rejected(base: File = old, patch: File = res("ok.xhdelta"), sha: String = newSha, size: Long? = new.length()) {
        val out = File(tmp.root, "out.apk")
        try {
            ApkDelta.apply(base, patch, out, sha, size)
            throw AssertionError("expected DeltaRejected")
        } catch (_: DeltaRejected) {
        }
        assertFalse(out.exists())
        assertFalse(File(out.path + ".part").exists())
    }

    @Test
    fun hashMismatchesAreRejectedWithoutLeavingFiles() {
        rejected(base = new)                                     // 底包不是补丁的 from
        rejected(sha = "0".repeat(64))                           // 补丁拼的不是清单里的新包
        rejected(size = new.length() + 1)                        // 大小对不上
        rejected(patch = copy("ok.xhdelta") { it[60] = (it[60] + 1).toByte() })   // 头里新包哈希被改:拼完核不上
        rejected(patch = copy("entries.xhdelta") { it[it.size - 30] = (it[it.size - 30] + 1).toByte() }) // xz 流损坏
        rejected(patch = copy("ok.xhdelta") { it[0] = 'Y'.code.toByte() })        // 不是 XHDLT1
        val cut = tmp.newFile().also { it.writeBytes(res("entries.xhdelta").readBytes().copyOf(5000)) }
        rejected(patch = cut)                                    // 截断
    }

    private fun release(patches: List<ApkPatch>, digest: String? = "sha256:${"a".repeat(64)}", size: Long? = 100_000_000) =
        ReleaseInfo("0.7.1.0", "0.7.1.0", "", null, "https://p", "https://x/v1/huanger/download/0.7.1.0/a.apk", size, digest, patches)

    @Test
    fun choosesThePatchForTheInstalledApkOnly() {
        val mine = "1".repeat(64)
        val p = ApkPatch(mine, "https://x/p.xhdelta", 10_000_000, "sha256:${"b".repeat(64)}")
        val other = ApkPatch("2".repeat(64), "https://x/q.xhdelta", 9_000_000, "sha256:${"c".repeat(64)}")
        val r = release(listOf(other, p))
        val plenty = 1L shl 40
        assertEquals(p, ApkDelta.choose(r, mine, emptySet(), plenty))
        assertNull(ApkDelta.choose(r, "3".repeat(64), emptySet(), plenty))          // 装的版本没有补丁
        assertNull(ApkDelta.choose(r, null, emptySet(), plenty))                    // 算不出已装摘要
        assertNull(ApkDelta.choose(r, mine, setOf("a".repeat(64)), plenty))         // 这个新包回落过,不再试
        assertNull(ApkDelta.choose(r, mine, emptySet(), 100_000_000))               // 空间不够
        assertNull(ApkDelta.choose(release(listOf(p), digest = null), mine, emptySet(), plenty))  // 清单没给新包摘要
        assertNull(ApkDelta.choose(release(listOf(p), size = null), mine, emptySet(), plenty))
        assertNull(ApkDelta.choose(release(listOf(p.copy(size = 200_000_000))), mine, emptySet(), plenty)) // 比整包还大
    }
}
