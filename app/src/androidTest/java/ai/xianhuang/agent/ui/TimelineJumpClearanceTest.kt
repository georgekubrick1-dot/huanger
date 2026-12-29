package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

/**
 * 0.6.16 基线:运行过程页滚到底时,右下角的回顶/回底按钮压住了第 1–2 步右边的「生效」。
 * 深浅色各一遍:滚到底后第 1、2 步的结果文字和按钮不相交,并截一张图写到 timeline-jump-shots/(adb pull 出来人工看)。
 */
@RunWith(AndroidJUnit4::class)
class TimelineJumpClearanceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val now = System.currentTimeMillis()

    /** 14 步都是点按、都「生效」:列表一屏放不下,按钮会出现。 */
    private fun record(): Pair<RunStore, String> {
        val dir = Files.createTempDirectory(context.cacheDir.toPath(), "timeline-jump").toFile()
        val store = RunStore(dir, { null }, keep = 5, clock = System::currentTimeMillis) { it }
        val h = store.open("帮我在美团点一杯杨枝甘露")
        h.event(RunEvent.TaskStarted(now - 120_000, "帮我在美团点一杯杨枝甘露", "m1"))
        for (step in 1..14) {
            val at = now - 120_000 + step * 4_000L
            h.event(RunEvent.ModelReply(at, step, "", "phone_tap", """{"ref":"@e$step","snapshotId":"s$step"}""", 10, 1, null, latencyMs = 1_500))
            h.event(RunEvent.Activity(at + 200, step, "act", "phone_tap", "com.sankuai.meituan", "changed", subject = "按钮$step"))
            h.event(RunEvent.ToolResult(at + 500, step, "phone_tap", """{"ok":true}""", true, null, durationMs = 300))
        }
        h.event(RunEvent.TaskEnded(now, "succeeded", "好了"))
        h.close()
        return store to h.runId
    }

    private fun check(dark: Boolean) {
        val (store, id) = record()
        val vm = RunTimelineViewModel(store, id, appLabel = { if (it == "com.sankuai.meituan") "美团" else it })
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(400.dp).height(720.dp).testTag("shot")) { RunTimelineScreen(vm, onBack = {}) }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
        // 倒序显示,最早的第 1 步在最底下:滚到最后一项
        val list = compose.onNodeWithTag("timeline-list")
        // header、导出对话、trace、「共 N 步」标签,再加 14 步
        list.performScrollToIndex(4 + 14 - 1)
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("timeline-jump")).fetchSemanticsNodes().isNotEmpty() }

        val jump = compose.onNodeWithTag("timeline-jump").getBoundsInRoot().let { Rect(it.left.value, it.top.value, it.right.value, it.bottom.value) }
        for (step in 1..2) {
            val r = compose.onNodeWithTag("timeline-result-$step", useUnmergedTree = true).getBoundsInRoot()
                .let { Rect(it.left.value, it.top.value, it.right.value, it.bottom.value) }
            assertFalse("step $step result $r overlaps jump buttons $jump (dark=$dark)", r.overlaps(jump))
        }
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val out = File(context.getExternalFilesDir(null), "timeline-jump-shots").apply { mkdirs() }
        File(out, "timeline-bottom-" + (if (dark) "dark" else "light") + ".png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun bottomStepsClearOfJumpButtonsLight() = check(false)
    @Test fun bottomStepsClearOfJumpButtonsDark() = check(true)
}
