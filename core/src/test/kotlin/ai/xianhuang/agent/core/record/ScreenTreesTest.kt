package ai.xianhuang.agent.core.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 读屏树的去处(开关 screenTrace 和评测落盘):没人要时不挂回调、不序列化;有人要时每屏只序列化一次。 */
class ScreenTreesTest {
    private class Trace : ScreenTraceSink {
        val got = mutableListOf<Pair<Int, String>>()
        override fun screen(seq: Int, treeJson: String) { got += seq to treeJson }
    }

    private var encoded = 0
    private val encode: (String, Int) -> String = { s, n -> encoded++; "{\"seq\":$n,\"s\":\"$s\"}" }

    @Test fun offGivesNoCallbackAndNeverEncodes() {
        // 开关关着(trace 为 null)、也不是评测:没有回调,读屏那边什么都不多做
        assertNull(ScreenTrees.of<String>(null, null, encode))
        assertEquals(0, encoded)
    }

    @Test fun onWithoutAnImplementationIsStillNothing() {
        // 开关开着但实现还没接上(NONE):同样不挂回调、不序列化
        assertNull(ScreenTrees.of(null, ScreenTraceSink.NONE, encode))
        assertEquals(0, encoded)
    }

    @Test fun onSendsEveryScreenToTheTraceOnce() {
        val trace = Trace()
        val tap = ScreenTrees.of(null, trace, encode)
        assertNotNull(tap)
        tap!!("a"); tap("b")
        assertEquals(listOf(1 to "{\"seq\":1,\"s\":\"a\"}", 2 to "{\"seq\":2,\"s\":\"b\"}"), trace.got)
        assertEquals(2, encoded)
    }

    @Test fun evalOnlyBehavesAsBefore() {
        // 评测落盘开着、屏图原料关着:和以前一样每屏写一份,序号从 1 起
        val files = mutableListOf<Pair<Int, String>>()
        val tap = ScreenTrees.of<String>({ n, json -> files += n to json }, null, encode)!!
        tap("a"); tap("b")
        assertEquals(listOf(1, 2), files.map { it.first })
        assertEquals(2, encoded)
    }

    @Test fun bothShareOneEncodingAndOneSequence() {
        val trace = Trace()
        val files = mutableListOf<Pair<Int, String>>()
        val tap = ScreenTrees.of<String>({ n, json -> files += n to json }, trace, encode)!!
        tap("a"); tap("b"); tap("c")
        assertEquals(3, encoded)
        assertEquals(files, trace.got)
    }

    @Test fun oneSideFailingDoesNotStopTheOther() {
        val trace = Trace()
        val tap = ScreenTrees.of<String>({ _, _ -> error("disk full") }, trace, encode)!!
        tap("a")
        assertEquals(1, trace.got.size)
        val files = mutableListOf<Int>()
        val broken = object : ScreenTraceSink { override fun screen(seq: Int, treeJson: String) = error("boom") }
        ScreenTrees.of<String>({ n, _ -> files += n }, broken, encode)!!("a")
        assertEquals(listOf(1), files)
    }

    // 接到读屏上:开着时每次手机读屏交一份树;开和关读屏次数一样(不为它多读一次屏)
    @Test fun wiredToPhoneReadsWithoutExtraReads() = kotlinx.coroutines.test.runTest {
        fun dispatcher(screen: ai.xianhuang.agent.core.tool.FakeScreen, tap: ((ai.xianhuang.agent.core.uistate.ScreenSnapshot) -> Unit)?) =
            ai.xianhuang.agent.core.assembly.toolDispatcher(screen, screenTrees = tap)
        val read = ai.xianhuang.agent.core.model.Part.ToolCall("o", "phone_observe", "{}")
        val trees = { snap: ai.xianhuang.agent.core.uistate.ScreenSnapshot, n: Int ->
            encoded++; ai.xianhuang.agent.core.uistate.ScreenTreeJson.encode(snap, n, 0).toString()
        }

        val offScreen = ai.xianhuang.agent.core.tool.FakeScreen()
        val off = dispatcher(offScreen, ScreenTrees.of(null, null, trees))
        off.executeRead(read); off.executeRead(read)
        assertEquals(0, encoded)

        val trace = Trace()
        val onScreen = ai.xianhuang.agent.core.tool.FakeScreen()
        val on = dispatcher(onScreen, ScreenTrees.of(null, trace, trees))
        on.executeRead(read); on.executeRead(read)
        assertEquals(offScreen.snapshots, onScreen.snapshots)
        assertEquals(offScreen.calls, onScreen.calls)
        assertEquals(onScreen.snapshots, trace.got.size)
        assertEquals(trace.got.size, encoded)
        assertEquals((1..trace.got.size).toList(), trace.got.map { it.first })
        // 交出去的是界面树:带包名和序号
        val first = kotlinx.serialization.json.Json.parseToJsonElement(trace.got.first().second) as kotlinx.serialization.json.JsonObject
        assertEquals(kotlinx.serialization.json.JsonPrimitive("com.x"), first["package"])
        assertEquals(kotlinx.serialization.json.JsonPrimitive(1), first["seq"])
    }
}
