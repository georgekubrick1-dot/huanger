package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.assembly.knownTools
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

/**
 * 0.6.16 运行过程步骤说明的截图:吊顶展开后的步骤列表、「查看过程」页,深浅色各一张。
 * 同一份运行记录:读技能、调业务工具、核对结果、打开美团、看屏幕、点按钮、输入、滑动、返回。
 * 写到外部文件目录 trace-step-shots/(adb pull 出来人工看)。不跑真机任务。
 */
@RunWith(AndroidJUnit4::class)
class TraceStepShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val now = System.currentTimeMillis()
    private val apps = mapOf("com.sankuai.meituan" to "美团", "com.autonavi.minimap" to "高德地图")
    private val appLabel = { p: String -> apps[p] ?: p }

    /** (步号, 工具, 参数, 活动种类, 地方, 对象, 效果) */
    private val script = listOf(
        Triple(1, "skill_read", """{"name":"local-route"}""") to listOf("observe", null, "本地路线"),
        Triple(2, "biz_transit", "{}") to listOf("act", null, null),
        Triple(3, "biz_route_save", "{}") to listOf("act", null, null),
        Triple(4, "check_results", "{}") to null,
        Triple(5, "phone_launch_app", """{"package":"com.sankuai.meituan"}""") to listOf("act", "com.sankuai.meituan", null),
        Triple(6, "phone_observe", "{}") to listOf("observe", "com.sankuai.meituan", null),
        Triple(7, "phone_tap", """{"ref":"@e12","snapshotId":"s3"}""") to listOf("act", "com.sankuai.meituan", "去结算"),
        Triple(8, "phone_type_text", """{"ref":"@e4","snapshotId":"s4","text":"杨枝甘露"}""") to listOf("act", "com.sankuai.meituan", "搜索框"),
        Triple(9, "phone_swipe", """{"direction":"up"}""") to listOf("act", "com.sankuai.meituan", null),
        Triple(10, "phone_back", "{}") to listOf("act", "com.sankuai.meituan", null),
        Triple(11, "phone_launch_app", """{"package":"com.autonavi.minimap"}""") to listOf("act", "com.autonavi.minimap", null),
        Triple(12, "phone_observe", "{}") to listOf("observe", "com.autonavi.minimap", null),
    )

    private fun activities(): List<RunEvent.Activity> = script.mapNotNull { (call, act) ->
        act?.let { (kind, target, subject) ->
            RunEvent.Activity(now - 60_000 + call.first * 4_000L, call.first, kind!!, call.second, target, "changed", subject = subject,
                input = if (call.second == "phone_type_text") "杨枝甘露" else null)
        }
    }

    private fun record(): Pair<RunStore, String> {
        val dir = Files.createTempDirectory(context.cacheDir.toPath(), "trace-shot").toFile()
        val store = RunStore(dir, { null }, keep = 5, clock = System::currentTimeMillis) { it }
        val h = store.open("帮我排一条去中山公园的路线，顺便点杯杨枝甘露")
        h.event(RunEvent.TaskStarted(now - 60_000, "帮我排一条去中山公园的路线，顺便点杯杨枝甘露", "m1"))
        val acts = activities().associateBy { it.step }
        for ((call, _) in script) {
            val (step, tool, args) = call
            val at = now - 60_000 + step * 4_000L
            h.event(RunEvent.ModelReply(at, step, "", tool, args, 10, 1, null, latencyMs = 1_800 + step * 100L))
            acts[step]?.let(h::event)
            if (tool != "check_results") h.event(RunEvent.ToolResult(at + 500, step, tool, """{"ok":true}""", true, null, durationMs = 300 + step * 20L))
        }
        h.event(RunEvent.TaskEnded(now, "succeeded", "好了"))
        h.close()
        return store to h.runId
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(context.getExternalFilesDir(null), "trace-step-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun ceiling(dark: Boolean) {
        val base = Exchange("帮我排一条去中山公园的路线，顺便点杯杨枝甘露", emptyList(), ExchangeStatus.Working, live = true, runId = "run-1",
            startedAt = now - 60_000, activities = activities(), endedAt = now)
        val ex = base.copy(steps = ChatViewModel.rows(base, ToolLabels(knownTools()), appLabel))
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(400.dp).height(640.dp).testTag("shot")) {
                    HomeBackground {
                        Column(Modifier.ceilingBlock(true, 0f)) {
                            WorkPanelView(ex, WorkPanel.Mode.Ended, reduceMotion = true, usage = "36 点", stateKey = "shot", initiallyOpen = true)
                        }
                    }
                }
            }
        }
        // 结束后的吊顶默认只列最近几步:点「前面还有 N 步」展开全部
        runCatching { compose.onNodeWithTag("work-feed").assertExists() }
        save("ceiling-" + if (dark) "dark" else "light")
    }

    private fun timeline(dark: Boolean) {
        val (store, id) = record()
        val vm = RunTimelineViewModel(store, id, appLabel = appLabel)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(400.dp).height(900.dp).testTag("shot")) { RunTimelineScreen(vm, onBack = {}) }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        save("timeline-" + if (dark) "dark" else "light")
    }

    @Test fun ceilingDark() = ceiling(true)
    @Test fun ceilingLight() = ceiling(false)
    @Test fun timelineDark() = timeline(true)
    @Test fun timelineLight() = timeline(false)
}
