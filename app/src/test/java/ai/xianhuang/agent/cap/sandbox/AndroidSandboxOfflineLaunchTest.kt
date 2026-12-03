package ai.xianhuang.agent.cap.sandbox

import ai.xianhuang.agent.core.cap.sandbox.SandboxStatus
import ai.xianhuang.agent.core.workspace.SandboxTree
import ai.xianhuang.agent.core.cap.sandbox.openPerPreference
import ai.xianhuang.agent.core.cap.sandbox.runPerPreference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/** Runs AndroidSandbox's actual prepare/tree/argv/env/launch path, replacing only OS process creation.
 * Does not prove native network isolation or Android socket bridge behavior.
 * 开关关:强制断网入口 --net off、不给代理和 DNS;开关开(runPerPreference / openPerPreference):--net on、带代理。
 * 见 docs/decisions/0026-沙箱联网开关打开后完全放开.md。
 */
class AndroidSandboxOfflineLaunchTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FinishedProcess : Process() {
        private val output = ByteArrayOutputStream()
        override fun getOutputStream() = output
        override fun getInputStream() = ByteArrayInputStream("offline-output".toByteArray())
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun waitFor() = 0
        override fun waitFor(timeout: Long, unit: TimeUnit) = true
        override fun exitValue() = 0
        override fun destroy() {}
        override fun isAlive() = false
    }

    @Test fun offlineAuthoritySurvivesSuspendedPreparationForCommandAndStdio() = runBlocking {
        for (stdio in listOf(false, true)) coroutineScope {
            val root = tmp.newFolder(if (stdio) "stdio" else "command")
            val dirs = SandboxDirs(File(root, "sandbox"), File(root, "cache"), File(root, "lib"), JVM_GATE, SandboxTree())
            var allowed = false
            var prepares = 0
            var launches = 0
            var proxyReads = 0
            var dnsReads = 0
            val preparing = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val sb = AndroidSandbox(dirs, { SandboxStatus.Ready(allowed) }, { dnsReads++; listOf("1.1.1.1") },
                allowNetwork = { allowed }, proxy = { proxyReads++; "http://proxy.invalid:8080" },
                sync = { prepares++; preparing.complete(Unit); release.await() },
                startProcess = { builder ->
                    launches++
                    val argv = builder.command()
                    assertEquals("off", argv[argv.indexOf("--net") + 1])
                    assertEquals(listOf("printf", "ok"), argv.takeLast(2))
                    assertTrue(argv.contains("${dirs.workspace("c1").path}:/workspace"))
                    assertEquals("c1", builder.environment()["HUANGER_CONVERSATION"])
                    assertFalse(builder.environment().keys.any { it.contains("proxy", ignoreCase = true) })
                    assertFalse(builder.environment().containsKey("HUANGER_BRIDGE"))
                    assertFalse(builder.environment().containsKey("HUANGER_TOKEN"))
                    assertEquals(!stdio, builder.redirectErrorStream())
                    FinishedProcess()
                })
            val running = async {
                if (stdio) sb.openOfflineProcess("c1", listOf("printf", "ok"), null).use {
                    assertEquals("offline-output", it.stdout.bufferedReader().readText())
                } else {
                    val result = sb.runOfflineWithPhone("c1", listOf("printf", "ok"), null, 1_000, {}, null)
                    assertFalse(result.network)
                    assertEquals(0, result.exitCode)
                    assertEquals("offline-output", result.output)
                }
            }
            preparing.await()
            assertEquals(0, launches)
            allowed = true // User preference changes while prepare is suspended; this invocation stays offline.
            release.complete(Unit)
            running.await()
            assertTrue(sb.networkAllowed()) // Never change the user's global preference to implement offline.
            assertEquals(1, prepares)
            assertEquals(1, launches)
            assertEquals(0, proxyReads)
            assertEquals(0, dnsReads)
        }
    }

    /** 每次执行按此刻的开关选入口:关 → 强制断网;开 → 联网(带代理、写 DNS)。两种都覆盖,命令和 stdio 都覆盖。 */
    @Test fun perPreferenceLaunchFollowsSwitchForCommandAndStdio() = runBlocking {
        for (stdio in listOf(false, true)) {
            val root = tmp.newFolder(if (stdio) "pp-stdio" else "pp-command")
            val dirs = SandboxDirs(File(root, "sandbox"), File(root, "cache"), File(root, "lib"), JVM_GATE, SandboxTree())
            File(dirs.rootfs, "etc").mkdirs() // 联网时要写 /etc/resolv.conf
            var allowed = false
            val nets = mutableListOf<String>()
            val proxies = mutableListOf<Boolean>()
            val sb = AndroidSandbox(dirs, { SandboxStatus.Ready(allowed) }, { listOf("1.1.1.1") },
                allowNetwork = { allowed }, proxy = { "http://proxy.invalid:8080" },
                startProcess = { builder ->
                    val argv = builder.command()
                    nets += argv[argv.indexOf("--net") + 1]
                    proxies += builder.environment().keys.any { it.contains("proxy", ignoreCase = true) }
                    FinishedProcess()
                })
            suspend fun launch(): Boolean? =
                if (stdio) { sb.openPerPreference("c1", listOf("printf", "ok"), null).close(); null }
                else sb.runPerPreference("c1", listOf("printf", "ok"), null, 1_000, {}, null).network
            assertEquals(if (stdio) null else false, launch())
            allowed = true // 改完下一条就生效
            assertEquals(if (stdio) null else true, launch())
            allowed = false
            assertEquals(if (stdio) null else false, launch())
            assertEquals(listOf("off", "on", "off"), nets)
            assertEquals(listOf(false, true, false), proxies)
            assertTrue(File(dirs.rootfs, "etc/resolv.conf").readText().contains("1.1.1.1"))
        }
    }
}
