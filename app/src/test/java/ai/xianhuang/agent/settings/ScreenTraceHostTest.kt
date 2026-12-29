package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.record.ScreenTraceSink
import ai.xianhuang.agent.core.screentrace.ScreenTraceEvents
import ai.xianhuang.agent.core.screentrace.ScreenTraceRecorder
import ai.xianhuang.agent.core.screentrace.ScreenTraceStore
import ai.xianhuang.agent.core.screentrace.TraceApp
import ai.xianhuang.agent.core.screentrace.TraceDevice
import ai.xianhuang.agent.core.screentrace.withScreenTrace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 屏图原料在 App 里的接法:哪种包许记、一次运行拿到的是哪一份、运行事件有没有交过去。包名是为测试编的。 */
class ScreenTraceHostTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pkg = "com.example.shop"
    private fun tree(seq: Int) =
        """{"seq":$seq,"atMs":${1000L * seq},"snapshotId":"p-$seq","package":"$pkg","width":1080,"height":2400,""" +
            """"elements":[{"ref":"@e1","role":"Button","name":"搜索","bounds":[900,100,1040,180],"clickable":true}],""" +
            """"tree":{"role":"FrameLayout","bounds":[0,0,1080,2400]}}"""

    private fun recorder(dir: File, on: Boolean) = ScreenTraceRecorder(
        ScreenTraceStore(dir), TraceDevice("vivo", "V2357A", 34) { TraceApp("8.1.0", 810L) }, enabled = { on })

    private fun files(dir: File) = if (!dir.exists()) emptyList() else dir.walkTopDown().filter { it.isFile }.toList()

    @Test fun devAndReleaseBuildsBothRecord() {
        // 用户 2026-11-22 改定:正式包也记
        assertTrue(ScreenTraceHost.allowed(devInstall = true))
        assertTrue(ScreenTraceHost.allowed(devInstall = false))
    }

    @Test fun recorderAndUploaderShareOneStorePerDirectory() {
        val dir = tmp.newFolder("shared")
        val a = ScreenTraceHost.store(dir)
        assertSame("记录器和上传器拿到的是同一个库", a, ScreenTraceHost.store(dir))
        val id = a.put(pkg, "8.1.0", "vivo", 34, """{"n":1}""")
        assertEquals(listOf(id), ScreenTraceHost.store(dir).ids())
        assertNotSame(a, ScreenTraceHost.store(tmp.newFolder("other")))
    }

    @Test fun switchedOffWritesNothing() {
        val dir = tmp.newFolder("off")
        ScreenTraceHost.forRun(recorder(dir, on = false), "run-1").screen(1, tree(1))
        assertEquals(emptyList<File>(), files(dir))
    }

    @Test fun recorderIsOpenedPerRunWithItsRunId() {
        val dir = tmp.newFolder("on")
        val rec = recorder(dir, on = ScreenTraceHost.allowed(devInstall = true))
        val run = ScreenTraceHost.forRun(rec, "run-7")
        assertNotSame(rec, run)
        assertTrue(run is ScreenTraceEvents)
        run.screen(1, tree(1))
        val meta = files(dir).first { it.name.startsWith("meta") }.readText()
        assertTrue(meta, "\"run\":\"run-7\"" in meta)
    }

    @Test fun missingRunIdGetsALocalOne() {
        val dir = tmp.newFolder("norec")
        ScreenTraceHost.forRun(recorder(dir, on = true), null) { 36L }.screen(1, tree(1))
        val meta = files(dir).first { it.name.startsWith("meta") }.readText()
        assertTrue(meta, "\"run\":\"norec-10\"" in meta)
    }

    @Test fun otherSinksPassThroughUntouched() {
        assertSame(ScreenTraceSink.NONE, ScreenTraceHost.forRun(ScreenTraceSink.NONE, "run-1"))
        // 什么都不做的那个不认事件:运行记录的接收方不套
        val inner = object : RunSink { override fun event(e: RunEvent) {} }
        assertSame(inner, inner.withScreenTrace(ScreenTraceHost.forRun(ScreenTraceSink.NONE, "run-1")))
        assertSame(inner, inner.withScreenTrace(null))
    }

    @Test fun runSinkIsWrappedWhenTheRunHasATrace() {
        val seen = mutableListOf<RunEvent>()
        val inner = object : RunSink { override fun event(e: RunEvent) { seen += e } }
        val wrapped = inner.withScreenTrace(ScreenTraceHost.forRun(recorder(tmp.newFolder("wrap"), on = true), "run-9"))
        assertNotSame(inner, wrapped)
        val e = RunEvent.State(1L, "x", "y")
        wrapped.event(e)
        assertEquals(listOf<RunEvent>(e), seen)
    }
}
