package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.DeveloperReportProgress
import ai.xianhuang.agent.account.DeveloperReportProgress.Stage
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.content.Intent
import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlinx.coroutines.Dispatchers

/** UI states only; real upload/receipt acceptance needs a device and a live backend. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class DeveloperReportFeedbackUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createEmptyComposeRule(Dispatchers.Main.immediate)
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val proofStamp = System.currentTimeMillis()
    private lateinit var host: MainActivity

    @Before fun openHost() {
        // Avoid ActivityScenario's cross-package helper, which OEM association prompts can block.
        host = InstrumentationRegistry.getInstrumentation().startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    }

    @After fun closeHost() {
        if (::host.isInitialized) compose.runOnUiThread { host.finish() }
    }

    private fun content(body: @Composable () -> Unit) {
        compose.runOnUiThread {
            host.setContent { Box(Modifier.fillMaxSize().safeDrawingPadding()) { body() } }
        }
        compose.waitUntil(5_000) { host.hasWindowFocus() }
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        check(host.hasWindowFocus()) { "Test content is obscured by another window" }
        val dir = File(context.getExternalFilesDir(null), "report-feedback-ui-proof/$proofStamp").apply { mkdirs() }
        val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try { File(dir, name).outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { image.recycle() }
    }

    @Test fun bytesShowActualProgressAndOneHundredPercentIsNotSuccess() {
        var progress by mutableStateOf(DeveloperReportProgress(Stage.Uploading, 500, 1_000))
        content { HuangerTheme {
            DeveloperReportFeedback(progress, null, false, onCancel = {}, onRetry = {})
        } }
        compose.onNodeWithTag("devreport-progress").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.5f, 0f..1f)))
        compose.onNodeWithTag("devreport-byte-count")
            .assertTextContains(Formatter.formatShortFileSize(context, 500), substring = true)
            .assertTextContains(Formatter.formatShortFileSize(context, 1_000), substring = true)
            .assertTextContains("50%", substring = true)
        screenshot("ui-only-upload-50-percent.png")

        compose.runOnIdle { progress = progress.copy(sentBytes = 1_000) }
        compose.onNodeWithTag("devreport-byte-count").assertTextContains("100%", substring = true)
        compose.onNodeWithText(context.getString(R.string.devreport_uploading)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.devreport_reported)).assertDoesNotExist()
        screenshot("ui-only-upload-100-unconfirmed.png")

        compose.runOnIdle { progress = progress.copy(stage = Stage.Confirming) }
        compose.onNodeWithText(context.getString(R.string.devreport_confirming)).assertIsDisplayed()
        compose.onNodeWithTag("devreport-progress").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate))
        compose.onNodeWithTag("devreport-byte-count").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.devreport_reported)).assertDoesNotExist()
        screenshot("ui-only-server-confirming.png")
    }

    @Test fun preparationWaitingAndUnknownSizeDoNotInventPercentages() {
        var progress by mutableStateOf(DeveloperReportProgress(Stage.Preparing))
        content { HuangerTheme {
            DeveloperReportFeedback(progress, null, false, onCancel = {}, onRetry = {})
        } }
        for ((stage, text) in listOf(Stage.Preparing to R.string.devreport_preparing,
            Stage.Waiting to R.string.devreport_waiting, Stage.Uploading to R.string.devreport_uploading)) {
            compose.runOnIdle { progress = DeveloperReportProgress(stage) }
            compose.onNodeWithText(context.getString(text)).assertIsDisplayed()
            compose.onNodeWithTag("devreport-progress").assert(SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate))
            compose.onNodeWithTag("devreport-byte-count").assertDoesNotExist()
            screenshot("ui-only-${stage.name.lowercase()}.png")
        }
        compose.onNodeWithText(context.getString(R.string.devreport_leave_cancels)).assertIsDisplayed()
    }

    @Test fun cancellationAndFailureKeepFeedbackAndExposeExplicitRetry() {
        var progress by mutableStateOf<DeveloperReportProgress?>(DeveloperReportProgress(Stage.Waiting))
        var result by mutableStateOf<String?>(null)
        var details by mutableStateOf<String?>(null)
        var retries = 0
        val cancelled = context.getString(R.string.devreport_cancelled)
        content { HuangerTheme {
            DeveloperReportFeedback(progress, result, result != null,
                onCancel = { progress = null; result = cancelled }, onRetry = { retries++ }, details = details)
        } }
        compose.onNodeWithText(context.getString(R.string.retry)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.cancel)).performClick()
        compose.onNodeWithText(cancelled).assertIsDisplayed()
        compose.onNodeWithTag("devreport-progress").assertDoesNotExist()
        screenshot("ui-only-cancelled-retry.png")
        compose.onNodeWithText(context.getString(R.string.retry)).performClick()
        compose.runOnIdle { assertEquals(1, retries) }
        compose.onNodeWithText(cancelled).assertIsDisplayed()

        val failure = context.getString(R.string.devreport_report_failed, "连接中断")
        val diagnostic = "stage=submit_report HTTP 503 code=unavailable requestId=test-only"
        compose.runOnIdle { result = failure; details = diagnostic }
        compose.onNodeWithText(failure).assertIsDisplayed()
        compose.onNodeWithTag("devreport-error-details").assertDoesNotExist()
        screenshot("ui-only-failure-retry.png")
        compose.onNodeWithText(context.getString(R.string.devreport_show_details)).performClick()
        compose.onNodeWithText(diagnostic).assertIsDisplayed()
        screenshot("ui-only-failure-details.png")
        compose.onNodeWithText(context.getString(R.string.retry)).performClick()
        compose.runOnIdle { assertEquals(2, retries) }
        compose.onNodeWithText(failure).assertIsDisplayed()
    }
}
