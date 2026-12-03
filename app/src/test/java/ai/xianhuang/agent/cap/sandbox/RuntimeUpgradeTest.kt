package ai.xianhuang.agent.cap.sandbox

import ai.xianhuang.agent.core.cap.sandbox.RootfsExtractor
import ai.xianhuang.agent.core.cap.sandbox.SandboxStatus
import ai.xianhuang.agent.core.workspace.SandboxTree
import ai.xianhuang.agent.i18n.ChineseTexts
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

/**
 * 分层升级(只换引擎层、用户的东西留着)与它的事务:每一个提交点之后被杀、换上后验不过、续做时安装包又换了。
 * 运行环境是用宿主 tar 现做的小包,带一份 apk 数据库,分得清哪些文件归 apk 管。
 */
class RuntimeUpgradeTest {
    @get:Rule val texts = ChineseTexts()

    private val tmp: File = Files.createTempDirectory("runtime-upgrade").toFile()
    private val dirs = SandboxDirs(File(tmp, "files/sandbox"), File(tmp, "cache/proot-tmp"), File(tmp, "lib"), JVM_GATE, SandboxTree())
    private val settings = File(tmp, "files/sandbox-settings.json")
    private val state = SandboxState(dirs, settings) { listOf("arm64-v8a") }
    private val v1 = makeBundle("one", python = "3.12")
    private val v2 = makeBundle("two", python = "3.12")

    @After fun cleanup() = RootfsExtractor.deleteTree(tmp)

    private class Killed(phase: RuntimeLayers.Phase) : RuntimeException("killed after $phase")

    private fun bundle(bytes: ByteArray, version: String, sha: String = sha256(bytes)) =
        RuntimeBundle(version, sha, 64L shl 20, 1000) { ByteArrayInputStream(bytes) }

    private fun installer(
        b: RuntimeBundle,
        probe: suspend () -> String? = { null },
        afterPhase: (RuntimeLayers.Phase) -> Unit = {},
    ) = RootfsInstaller(
        dirs, state, b, abis = { listOf("arm64-v8a") }, freeBytes = { 4L shl 30 }, selfTest = { 0 to "huangerrun ok\n" },
        procReadable = { true }, prepareDev = {}, clientScript = { "#!/bin/sh\n".toByteArray() },
        probe = probe, afterPhase = afterPhase,
    )

    private fun rootfs(rel: String) = File(dirs.rootfs, rel)

    /** 用户在沙箱里留下的东西:home、/usr/local、/opt、自己 pip 装进系统 site-packages 的包、自己的 /etc/pip.conf。 */
    private fun seedUserData() {
        rootfs("root/.bashrc").writeText("alias ll='ls -l'\n")
        rootfs("root/.cache/pip/wheel.whl").apply { parentFile.mkdirs() }.writeText("whl")
        rootfs("home/me/notes.txt").apply { parentFile.mkdirs() }.writeText("mine")
        rootfs("usr/local/bin/mytool").apply { parentFile.mkdirs() }.writeText("#!/bin/sh\n")
        rootfs("usr/local/lib/node_modules/left-pad/index.js").apply { parentFile.mkdirs() }.writeText("pad")
        rootfs("opt/app/data").apply { parentFile.mkdirs() }.writeText("opt")
        rootfs("usr/lib/python3.12/site-packages/userpkg/__init__.py").apply { parentFile.mkdirs() }.writeText("user")
        rootfs("usr/bin/userpkg-cli").writeText("#!/usr/bin/python3\n")
        rootfs("etc/pip.conf").writeText("[global]\nindex-url = https://mirror\n")
        File(dirs.work, "c-conv1/report.md").apply { parentFile.mkdirs() }.writeText("ws")
    }

    private fun assertUserDataKept() {
        assertEquals("alias ll='ls -l'\n", rootfs("root/.bashrc").readText())
        assertEquals("whl", rootfs("root/.cache/pip/wheel.whl").readText())
        assertEquals("mine", rootfs("home/me/notes.txt").readText())
        assertEquals("#!/bin/sh\n", rootfs("usr/local/bin/mytool").readText())
        assertEquals("pad", rootfs("usr/local/lib/node_modules/left-pad/index.js").readText())
        assertEquals("opt", rootfs("opt/app/data").readText())
        assertEquals("user", rootfs("usr/lib/python3.12/site-packages/userpkg/__init__.py").readText())
        assertEquals("#!/usr/bin/python3\n", rootfs("usr/bin/userpkg-cli").readText())
        assertTrue(rootfs("etc/pip.conf").readText().contains("mirror"))
        assertEquals("ws", File(dirs.work, "c-conv1/report.md").readText())
    }

    private fun assertEngine(marker: String) {
        assertEquals("$marker\n", rootfs("etc/marker").readText())
        assertEquals("$marker\n", rootfs("usr/lib/python3.12/site-packages/stdlib.py").readText())
        assertTrue(rootfs("usr/lib/engine-$marker").exists())
        for (other in listOf("one", "two", "three").filter { it != marker }) {
            assertFalse("engine file of $other left behind", rootfs("usr/lib/engine-$other").exists())
        }
        assertFalse("upgrade staging is cleaned", File(dirs.root, "upgrade").exists())
    }

    /** 升级本该成功的地方:换回了就把原因报出来。 */
    private suspend fun upgrade(b: RuntimeBundle) {
        try {
            installer(b).install { _, _ -> }
        } catch (e: UpgradeRolledBack) {
            throw AssertionError("rolled back: ${e.reason}", e)
        }
    }

    private suspend fun installV1WithUserData() {
        upgrade(bundle(v1, "v1"))
        seedUserData()
    }

    @Test
    fun upgradeReplacesEngineAndKeepsUserData() = runBlocking {
        installV1WithUserData()
        val steps = mutableListOf<InstallStep>()
        installer(bundle(v2, "v2")).install { s, _ -> steps += s }
        assertEquals(InstallStep.entries.toList(), steps)
        assertEngine("two")
        assertUserDataKept()
        assertEquals("v2", state.installedVersion)
        assertEquals("v2", state.engineVersion)
        assertEquals(SandboxStatus.Ready(network = false), state.status.value)
    }

    @Test
    fun apkOwnedFilesOfTheOldEngineAreNotCarried() = runBlocking {
        installV1WithUserData()
        // apk add 装的包:列在旧的 apk 数据库里,随旧引擎一起换掉(新的数据库里也没有它)
        assertTrue(rootfs("usr/lib/only-in-one").exists())
        upgrade(bundle(v2, "v2"))
        assertFalse(rootfs("usr/lib/only-in-one").exists())
        assertTrue(rootfs("lib/apk/db/installed").readText().contains("engine-two"))
    }

    @Test
    fun userFilesUnderAVanishedPythonAreNotCarried() = runBlocking {
        installV1WithUserData()
        upgrade(bundle(makeBundle("three", python = "3.13"), "v3"))
        assertFalse(rootfs("usr/lib/python3.12").exists())
        assertTrue(rootfs("usr/lib/python3.13/site-packages/stdlib.py").exists())
        // 其余用户的东西照样留着
        assertEquals("mine", rootfs("home/me/notes.txt").readText())
        assertEquals("#!/usr/bin/python3\n", rootfs("usr/bin/userpkg-cli").readText())
    }

    @Test
    fun newBaseSkeletonIsAddedWithoutTouchingUserDirs() = runBlocking {
        installV1WithUserData()
        upgrade(bundle(makeBundle("two", python = "3.12", extraBase = listOf("srv/new-skeleton")), "v2"))
        assertTrue(rootfs("srv/new-skeleton").isDirectory)
        assertUserDataKept()
    }

    /** 每个提交点之后被杀,再启动一次就做完;中间状态从来不显示就绪。 */
    @Test
    fun resumesAfterBeingKilledAtEveryPhase() = runBlocking {
        for (phase in listOf(RuntimeLayers.Phase.Pending, RuntimeLayers.Phase.Carrying, RuntimeLayers.Phase.Versioned)) {
            RootfsExtractor.deleteTree(tmp)
            installV1WithUserData()
            try {
                installer(bundle(v2, "v2"), afterPhase = { if (it == phase) throw Killed(it) }).install { _, _ -> }
                fail("expected kill at $phase")
            } catch (e: Killed) {
                // 被杀
            }
            assertTrue("$phase: not ready while half done", fresh().status.value is SandboxStatus.Broken)
            upgrade(bundle(v2, "v2"))
            assertEngine("two")
            assertUserDataKept()
            assertEquals("$phase", "v2", state.engineVersion)
            assertEquals("$phase", SandboxStatus.Ready(network = false), fresh().status.value)
        }
    }

    @Test
    fun resumesAfterBeingKilledWhilePreparing() = runBlocking {
        installV1WithUserData()
        // 准备到一半:日志写了 Preparing,upgrade/new 里有半个运行环境
        val layers = RuntimeLayers(dirs)
        layers.write(RuntimeLayers.Journal(RuntimeLayers.Phase.Preparing, "v1", "v2", layers.presentEngine(dirs.rootfs), emptyList()))
        File(layers.fresh, "usr/lib/half").apply { parentFile.mkdirs() }.writeText("x")
        state.markStep(InstallStep.Check)
        upgrade(bundle(v2, "v2"))
        assertEngine("two")
        assertUserDataKept()
        assertFalse(rootfs("usr/lib/half").exists())
    }

    @Test
    fun resumesAfterBeingKilledHalfwayThroughTheSwap() = runBlocking {
        installV1WithUserData()
        try {
            installer(bundle(v2, "v2"), afterPhase = { if (it == RuntimeLayers.Phase.Pending) throw Killed(it) }).install { _, _ -> }
            fail("expected kill")
        } catch (e: Killed) {
        }
        // 换了一半:bin、etc 已挪到 upgrade/old 并换上新的,其余还没动
        val layers = RuntimeLayers(dirs)
        for (p in listOf("bin", "etc")) {
            File(layers.old, p).parentFile.mkdirs()
            Files.move(rootfs(p).toPath(), File(layers.old, p).toPath())
            Files.move(File(layers.fresh, p).toPath(), rootfs(p).toPath())
        }
        // 还挪了一半 usr/lib:旧的已挪走,新的还没进来
        Files.move(rootfs("usr/lib").toPath(), File(layers.old, "usr/lib").apply { parentFile.mkdirs() }.toPath())
        upgrade(bundle(v2, "v2"))
        assertEngine("two")
        assertUserDataKept()
    }

    @Test
    fun failedProbeRollsBackToTheOldEngine() = runBlocking {
        installV1WithUserData()
        try {
            installer(bundle(v2, "v2"), probe = { "exit 127: /bin/sh: not found" }).install { _, _ -> }
            fail("expected rollback")
        } catch (e: UpgradeRolledBack) {
            assertTrue(e.message!!.contains("v2"))
        }
        assertEngine("one")
        assertUserDataKept()
        assertEquals("v1", state.installedVersion)
        assertEquals("v1", state.engineVersion)
        // 旧的还能用:就绪(版本旧),下次启动再试
        assertEquals(SandboxStatus.Ready(network = false), fresh().status.value)
        assertTrue(RuntimePreparer.needsWork(state.status.value, state.installedVersion, "v2", skipBroken = false))
        assertFalse(RuntimePreparer.needsWork(state.status.value, state.installedVersion, "v2", skipBroken = true))
    }

    @Test
    fun rollbackKilledHalfwayFinishesOnNextStart() = runBlocking {
        installV1WithUserData()
        try {
            installer(bundle(v2, "v2"), probe = { "bad" }, afterPhase = { if (it == RuntimeLayers.Phase.RollingBack) throw Killed(it) })
                .install { _, _ -> }
            fail("expected kill")
        } catch (e: Killed) {
        }
        assertEquals(RuntimeLayers.Phase.RollingBack, RuntimeLayers(dirs).journal()?.phase)
        try {
            installer(bundle(v2, "v2")).install { _, _ -> }
            fail("expected rollback to finish")
        } catch (e: UpgradeRolledBack) {
        }
        assertEngine("one")
        assertUserDataKept()
        // 再下一次启动重新升级,这回通过
        upgrade(bundle(v2, "v2"))
        assertEngine("two")
        assertUserDataKept()
    }

    @Test
    fun swapErrorRollsBack() = runBlocking {
        installV1WithUserData()
        // 验的时候启动器自己崩了(抛异常而不是返回原因):一样换回
        try {
            installer(bundle(v2, "v2"), probe = { throw java.io.IOException("launcher crashed") }).install { _, _ -> }
            fail("expected rollback")
        } catch (e: UpgradeRolledBack) {
        }
        assertEngine("one")
        assertUserDataKept()
    }

    @Test
    fun anotherBundleWhileHalfUpgradedRollsBackThenUpgrades() = runBlocking {
        installV1WithUserData()
        try {
            installer(bundle(v2, "v2"), afterPhase = { if (it == RuntimeLayers.Phase.Pending) throw Killed(it) }).install { _, _ -> }
            fail("expected kill")
        } catch (e: Killed) {
        }
        // 没等续做,用户又装了一个更新的版本
        val v3 = makeBundle("three", python = "3.12")
        upgrade(bundle(v3, "v3"))
        assertEngine("three")
        assertUserDataKept()
        assertEquals("v3", state.engineVersion)
    }

    @Test
    fun corruptUpgradeLeavesOldEngineAndNoStaging() = runBlocking {
        installV1WithUserData()
        try {
            installer(bundle(v2, "v2", sha = "0".repeat(64))).install { _, _ -> }
            fail("expected failure")
        } catch (e: java.io.IOException) {
        }
        assertFalse(File(RuntimeLayers(dirs).fresh, "bin").exists())
        assertEquals("one\n", rootfs("etc/marker").readText())
        assertUserDataKept()
        // 再来一次(这回包是好的)照常升级
        upgrade(bundle(v2, "v2"))
        assertEngine("two")
    }

    @Test
    fun symlinkedUsrDoesNotLeadTheSwapOutside() = runBlocking {
        upgrade(bundle(v1, "v1"))
        val outside = File(tmp, "outside").apply { mkdirs() }
        File(outside, "lib/keep.txt").apply { parentFile.mkdirs() }.writeText("keep")
        // 沙箱里的命令把 /usr 换成了指向宿主别处的链接
        RootfsExtractor.deleteTree(rootfs("usr"))
        Files.createSymbolicLink(rootfs("usr").toPath(), outside.toPath())
        upgrade(bundle(v2, "v2"))
        assertEquals("keep", File(outside, "lib/keep.txt").readText())
        assertFalse(File(outside, "lib/engine-two").exists())
        assertFalse(Files.isSymbolicLink(rootfs("usr").toPath()))
        assertEngine("two")
    }

    @Test
    fun readOnlyDirsInTheOldEngineDoNotBlockTheUpgradeOrReset() = runBlocking {
        installV1WithUserData()
        val ro = rootfs("usr/lib/ro").apply { mkdirs() }
        File(ro, "f").writeText("x")
        Files.setPosixFilePermissions(ro.toPath(), PosixFilePermissions.fromString("r-xr-xr-x"))
        Files.setPosixFilePermissions(rootfs("usr/lib").toPath(), PosixFilePermissions.fromString("r-xr-xr-x"))
        try {
            installer(bundle(v2, "v2"), afterPhase = { if (it == RuntimeLayers.Phase.Carrying) throw Killed(it) }).install { _, _ -> }
            fail("expected kill")
        } catch (e: Killed) {
        }
        // 升级停在一半时重置(#629):upgrade/ 里的只读目录也删得掉
        installer(bundle(v2, "v2")).reset()
        assertFalse(dirs.root.exists())
        assertEquals(SandboxStatus.NotInstalled, fresh().status.value)
        upgrade(bundle(v2, "v2"))
        assertEngine("two")
    }

    @Test
    fun installsFromThePre071LayoutWithoutLosingUserData() = runBlocking {
        installV1WithUserData()
        // 0.7.1 之前的记录没有 engine 一项;旧安装器也许留下了 rootfs.old/rootfs.new
        val rec = File(dirs.root, "state.json")
        rec.writeText(rec.readText().replace(Regex(""","engine":"[^"]*""""), ""))
        assertFalse(rec.readText().contains("engine"))
        assertEquals("v1", state.engineVersion)
        File(dirs.root, "rootfs.new/usr/x").apply { parentFile.mkdirs() }.writeText("x")
        upgrade(bundle(v2, "v2"))
        assertEngine("two")
        assertUserDataKept()
        assertFalse(File(dirs.root, "rootfs.new").exists())
    }

    /** 0.7.1 之前的安装器在换上新包的两次改名之间被杀:旧的根文件系统在 rootfs.old 里,不能当垃圾删掉。 */
    @Test
    fun pre071InterruptedSwapKeepsUserData() = runBlocking {
        installV1WithUserData()
        Files.move(dirs.rootfs.toPath(), File(dirs.root, "rootfs.old").toPath())
        File(dirs.root, "rootfs.new/bin").mkdirs()
        state.markStep(InstallStep.Check)
        upgrade(bundle(v2, "v2"))
        assertEngine("two")
        assertUserDataKept()
        assertFalse(File(dirs.root, "rootfs.old").exists())
    }

    @Test
    fun missingShellIsRepairedInPlace() = runBlocking {
        installV1WithUserData()
        // 同一版本,但 /bin/sh 被删了(Broken「文件不完整」):只换引擎就修好,用户的东西不丢
        Files.delete(rootfs("bin/sh").toPath())
        assertTrue(fresh().status.value is SandboxStatus.Broken)
        state.markStep(InstallStep.Check) // 设置页「重试」走的就是从解包重来
        upgrade(bundle(v1, "v1"))
        assertTrue(Files.exists(rootfs("bin/sh").toPath(), LinkOption.NOFOLLOW_LINKS))
        assertUserDataKept()
    }

    @Test
    fun journalRoundTrips() {
        val layers = RuntimeLayers(dirs)
        assertNull(layers.journal())
        val j = RuntimeLayers.Journal(RuntimeLayers.Phase.Pending, null, "v9", listOf("bin"), listOf("bin", "usr/lib"))
        layers.write(j)
        assertEquals(j, layers.journal())
        File(layers.staging, "journal.json").writeText("{broken")
        assertNull(layers.journal())
    }

    @Test
    fun apkDatabaseOwnership() {
        val (files, owned) = RuntimeLayers.apkOwned("P:a\nF:usr/lib/python3.12\nR:x.py\nF:usr/bin\nR:a\n\nP:b\nR:top\n")
        assertEquals(setOf("usr/lib/python3.12/x.py", "usr/bin/a", "top"), files)
        assertEquals(setOf("usr", "usr/lib", "usr/lib/python3.12", "usr/bin"), owned)
    }

    @Test
    fun engineContainsNoUserDirectories() {
        for (user in listOf("root", "home", "usr/local", "usr/local/bin", "opt", "srv", "var", "tmp", "mnt", "media")) {
            assertFalse(user, RuntimeLayers.isEngine(user))
        }
        for (e in RuntimeLayers.ENGINE) for (o in RuntimeLayers.ENGINE) if (e != o) assertFalse("$e nests in $o", e.startsWith("$o/"))
    }

    /** 重新读状态文件(像进程重启那样)。 */
    private fun fresh() = SandboxState(dirs, settings) { listOf("arm64-v8a") }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /**
     * 小运行环境:引擎层的文件带 [marker],一份 apk 数据库列出它们;基础层是空骨架(root、home、usr/local……)。
     * 引擎里有个只在这一版的 `usr/lib/only-in-<marker>`(apk 管的),模拟随旧版本消失的包。
     */
    private fun makeBundle(marker: String, python: String, extraBase: List<String> = emptyList()): ByteArray {
        val src = Files.createTempDirectory(tmp.toPath(), "src").toFile()
        val engineFiles = linkedMapOf(
            "bin/sh" to "#!/bin/busybox\n",
            "etc/marker" to "$marker\n",
            "etc/hosts" to "old\n",
            "usr/bin/python3" to "py $python\n",
            "usr/lib/engine-$marker" to "$marker\n",
            "usr/lib/only-in-$marker" to "$marker\n",
            "usr/lib/python$python/site-packages/stdlib.py" to "$marker\n",
            "usr/share/doc" to "$marker\n",
        )
        for ((rel, text) in engineFiles) File(src, rel).apply { parentFile.mkdirs() }.writeText(text)
        val db = engineFiles.keys.groupBy { it.substringBeforeLast('/', "") }.entries.joinToString("") { (dir, fs) ->
            "F:$dir\n" + fs.joinToString("") { "R:${it.substringAfterLast('/')}\n" }
        }
        File(src, "lib/apk/db/installed").apply { parentFile.mkdirs() }.writeText("C:x\nP:engine\nV:$marker\n$db\n")
        for (d in listOf("root", "home", "usr/local/bin", "usr/local/lib", "opt", "srv", "tmp", "var/cache") + extraBase) File(src, d).mkdirs()
        val tar = File(tmp, "rootfs-$marker-$python.tar")
        val p = ProcessBuilder("tar", "-cf", tar.path, "-C", src.path, ".").redirectErrorStream(true)
            .apply { environment()["COPYFILE_DISABLE"] = "1" }.start()
        val log = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "tar failed: $log" }
        RootfsExtractor.deleteTree(src)
        val out = java.io.ByteArrayOutputStream()
        XZOutputStream(out, LZMA2Options()).use { it.write(tar.readBytes()) }
        tar.delete()
        return out.toByteArray()
    }
}
