package ai.xianhuang.agent.cap.sandbox

import org.junit.Rule
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.core.workspace.SandboxTree
import ai.xianhuang.agent.core.cap.sandbox.SANDBOX_PACKAGES
import ai.xianhuang.agent.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/** 仓库里的自带运行环境与生成的常量、软件包清单、构建脚本彼此一致,并且真能解开。单元测试的工作目录是 app/。 */
class BundledRuntimeTest {
    @get:Rule val texts = ChineseTexts()

    private val asset = File("src/main/assets/${BundledRuntime.ASSET}")
    private val manifest = Json.parseToJsonElement(File("src/main/assets/runtime/packages.json").readText()).jsonObject

    @Test
    fun assetMatchesGeneratedConstants() {
        assertEquals(BundledRuntime.BYTES, asset.length())
        val sha = MessageDigest.getInstance("SHA-256").digest(asset.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("rerun tools/sandbox/build-runtime.py", BundledRuntime.SHA256, sha)
        assertEquals(BundledRuntime.VERSION, manifest.getValue("version").jsonPrimitive.content)
    }

    @Test
    fun buildScriptInstallsSandboxPackages() {
        val script = File("../tools/sandbox/build-runtime.py").readText()
        val want = Regex("""^WANT = \[(.*)]""", RegexOption.MULTILINE).find(script)!!.groupValues[1]
            .split(',').map { it.trim().trim('"') }
        assertEquals(SANDBOX_PACKAGES, want)
        val names = manifest.getValue("packages").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        SANDBOX_PACKAGES.forEach { assertTrue("$it missing from packages.json", it in names) }
    }

    /**
     * 分层升级只换 [RuntimeLayers.ENGINE] 里的路径:引擎以外只能有空目录、链接和安装时重写的桥命令,
     * 否则那个文件升级时既不会换新、也分不清是不是用户的。
     */
    @Test
    fun everythingOutsideTheEngineLayerIsSkeleton() {
        val outside = mutableListOf<String>()
        // 极简 ustar/GNU 读取:只要名字与类型(app 的测试类路径里没有 commons-compress)
        org.tukaani.xz.XZInputStream(asset.inputStream().buffered()).use { input ->
            val header = ByteArray(512)
            var longName: String? = null
            while (true) {
                input.readNBytes(header, 0, 512).let { if (it < 512) return@use }
                if (header.all { it == 0.toByte() }) break
                fun str(off: Int, len: Int) = String(header, off, len, Charsets.UTF_8).substringBefore('\u0000')
                val size = str(124, 12).trim().ifEmpty { "0" }.toLong(8)
                val type = header[156].toInt().toChar()
                val data = input.readNBytes(((size + 511) / 512 * 512).toInt())
                if (type == 'L') { longName = String(data, 0, size.toInt(), Charsets.UTF_8).substringBefore('\u0000'); continue }
                if (type == 'x') {
                    // PAX 扩展头里的 path 覆盖下一个条目的名字
                    longName = String(data, 0, size.toInt(), Charsets.UTF_8).lineSequence()
                        .firstNotNullOfOrNull { Regex("^\\d+ path=(.*)$").find(it)?.groupValues?.get(1) }
                    continue
                }
                if (type == 'g') continue
                val prefix = str(345, 155)
                val name = longName ?: (if (prefix.isEmpty()) str(0, 100) else "$prefix/${str(0, 100)}")
                longName = null
                val rel = name.removePrefix("./").trimEnd('/')
                if (rel.isEmpty() || RuntimeLayers.isEngine(rel) || type == '5' || type == '2') continue
                outside += rel
            }
        }
        assertEquals(listOf("usr/local/bin/huanger"), outside)
    }

    @Test
    fun bundledRuntimeInstalls() = runBlocking {
        val tmp = Files.createTempDirectory("bundled-runtime").toFile()
        val dirs = SandboxDirs(File(tmp, "files/sandbox"), File(tmp, "cache/proot-tmp"), File(tmp, "lib"), JVM_GATE, SandboxTree())
        val state = SandboxState(dirs, File(tmp, "files/sandbox-settings.json")) { listOf("arm64-v8a") }
        val bundle = RuntimeBundle(
            BundledRuntime.VERSION, BundledRuntime.SHA256,
            BundledRuntime.FILE_BYTES + BundledRuntime.FILE_BYTES / 4 + (64L shl 20), BundledRuntime.ENTRIES + 1000,
        ) { asset.inputStream() }
        RootfsInstaller(
            dirs, state, bundle, abis = { listOf("arm64-v8a") }, freeBytes = { 8L shl 30 }, selfTest = { 0 to "huangerrun ok\n" },
            procReadable = { true }, prepareDev = {}, clientScript = { "#!/bin/sh\n".toByteArray() },
        ).install { _, _ -> }
        assertEquals(SandboxStatus.Ready(network = false), state.status.value)
        for (p in listOf("bin/sh", "usr/bin/python3", "usr/bin/node", "usr/local/bin/huanger", "etc/apk/world",
            "usr/share/zoneinfo/Asia/Shanghai", "usr/share/zoneinfo/America/New_York", "usr/share/zoneinfo/Asia/Kathmandu")) {
            assertTrue(p, Files.exists(File(dirs.rootfs, p).toPath(), LinkOption.NOFOLLOW_LINKS))
        }
        assertEquals("only the current bridge command is bundled", setOf("huanger"),
            File(dirs.rootfs, "usr/local/bin").list().orEmpty().toSet())
        val installed = File(dirs.rootfs, "lib/apk/db/installed").readText()
        SANDBOX_PACKAGES.forEach { assertTrue(it, installed.contains("\nP:$it\n")) }
        assertEquals(BundledRuntime.VERSION.substringBefore('-'), File(dirs.rootfs, "etc/alpine-release").readText().trim())
        ai.xianhuang.agent.core.cap.sandbox.RootfsExtractor.deleteTree(tmp)
    }
}
