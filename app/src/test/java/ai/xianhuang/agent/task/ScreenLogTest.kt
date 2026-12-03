package ai.xianhuang.agent.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 「后台屏」页的占用记录:最近的在前、有上限、存在本机、删对话时连带删、读坏了从空的开始。 */
class ScreenLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun use(app: String, end: Long, conv: String = "c") = ScreenUse(app, "任务", conv, end - 1_000, end)

    @Test fun newestFirstAndCapped() {
        val file = tmp.root.resolve("screen-log-v1.json")
        val log = ScreenLog(file, limit = 3)
        (1..5).forEach { log.add(use("App$it", it * 10_000L)) }
        assertEquals(listOf("App5", "App4", "App3"), log.entries.value.map { it.app })
        // 重开还在,顺序和上限不变
        assertEquals(listOf("App5", "App4", "App3"), ScreenLog(file, limit = 3).entries.value.map { it.app })
    }

    @Test fun forgetDropsOneConversation() {
        val file = tmp.root.resolve("log.json")
        val log = ScreenLog(file)
        log.add(use("微信", 1_000, "a"))
        log.add(use("高德地图", 2_000, "b"))
        log.forget("a")
        assertEquals(listOf("高德地图"), log.entries.value.map { it.app })
        assertEquals(listOf("高德地图"), ScreenLog(file).entries.value.map { it.app })
    }

    @Test fun corruptFileStartsEmpty() {
        val file = tmp.root.resolve("log.json").apply { writeText("{not json") }
        assertEquals(emptyList<ScreenUse>(), ScreenLog(file).entries.value)
        assertTrue(tmp.root.resolve("log.json.corrupt").isFile)
    }

    @Test fun trackerRecordsOneSegmentPerApp() {
        val out = mutableListOf<ScreenUse>()
        val t = ScreenUseTracker("  查去公司的\n路线 ", "conv", minMs = 1_000) { out += it }
        t.using("高德地图", 0)
        t.using("高德地图", 5_000) // 同一个 App 连着出现只算一段
        t.using("微信", 60_000)
        t.using("设置", 60_500) // 一闪而过,不记
        t.using("微信", 61_000)
        t.close(120_000)
        t.close(130_000) // 已经收过的不再记
        assertEquals(listOf("高德地图" to (0L to 60_000L), "微信" to (61_000L to 120_000L)), out.map { it.app to (it.start to it.end) })
        assertEquals("查去公司的 路线", out.first().goal)
        assertEquals("conv", out.first().conversationId)
    }

    @Test fun longGoalIsShortened() {
        val g = ScreenLog.goalLine("字".repeat(100))
        assertEquals(ScreenLog.GOAL_MAX, g.length)
        assertTrue(g.endsWith("…"))
    }
}
