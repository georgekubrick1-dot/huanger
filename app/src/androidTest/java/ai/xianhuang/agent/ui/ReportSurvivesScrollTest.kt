package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 运行过程页里「上报问题」那一行是列表项,往下翻看步骤时会滑出屏幕被回收。上报的协程和状态由页面这一层的
 * [ConversationReportState] 持有:那一行被回收时上传照常进行、进度还在;整页离开时才取消。
 */
@RunWith(AndroidJUnit4::class)
class ReportSurvivesScrollTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun rowLeavingCompositionKeepsTheUploadUntilThePageLeaves() {
        var page by mutableStateOf(true)
        var rowShown by mutableStateOf(true)
        lateinit var state: ConversationReportState
        compose.setContent {
            if (page) {
                state = rememberConversationReportState("run-scroll")
                if (rowShown) ConversationExportRow("run-scroll", state)
            }
        }
        lateinit var upload: Job
        compose.runOnIdle {
            upload = state.scope.launch { awaitCancellation() }
            state.job = upload
            state.busy = true
        }
        // 翻走:那一行离开组合
        compose.runOnIdle { rowShown = false }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue("那一行被回收时上传不该被取消", upload.isActive)
            assertTrue(state.busy)
        }
        // 翻回来:还是同一份状态
        compose.runOnIdle { rowShown = true }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(upload.isActive) }
        // 离开这一页:取消
        compose.runOnIdle { page = false }
        compose.waitForIdle()
        compose.runOnIdle { assertFalse("离开这一页才取消", upload.isActive) }
    }
}
