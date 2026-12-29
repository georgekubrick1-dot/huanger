package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.ClipboardManager
import ai.xianhuang.agent.about.CheckStatus
import ai.xianhuang.agent.about.HuangerLinks
import ai.xianhuang.agent.about.ReleaseInfo
import ai.xianhuang.agent.about.UpdateState
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.ui.theme.HuangerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AboutScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()

    private val r020 = ReleaseInfo(
        "0.2.0", "Huanger 0.2.0", "### 新增\n- 附件面板", "2026-11-05",
        "https://xianhuang.fun/huanger/releases/tag/v0.2.0", "https://github.com/x/huanger-0.2.0.apk",
    )

    private class Calls {
        val urls = mutableListOf<String>()
        var checks = 0
        var licenses = 0
    }

    private val sampleDiagnostics = "Huanger 诊断信息 / Huanger diagnostics\n\n[App]\nversion: 0.1.0 (build abc1234)\n"

    private fun about(update: UpdateState = UpdateState()): Calls {
        val calls = Calls()
        compose.setContent {
            HuangerTheme {
                AboutScreen(
                    versionName = "0.1.0", build = "abc1234", beta = true, update = update, issueUrl = "issue://prefilled",
                    onCheck = { calls.checks++ }, onOpenUrl = { calls.urls += it },
                    onBack = {}, onOpenLicense = { calls.licenses++ },
                    diagnostics = { sampleDiagnostics },
                )
            }
        }
        return calls
    }

    private fun scrollTo(text: String) {
        compose.awaitOne(text).performScrollTo()
        compose.waitForIdle()
    }

    @Test
    fun showsHeroRowsNoteAndFooter() {
        about()
        compose.onAllNodesWithText("闲晃").assertCountEquals(0)
        compose.onAllNodesWithText(AboutCopy.TAGLINE).assertCountEquals(0)
        compose.onNodeWithText("版本 0.1.0").assertIsDisplayed()
        compose.onNodeWithText("Beta").assertIsDisplayed()
        compose.onNodeWithText("· 构建 abc1234").assertIsDisplayed()
        for (t in listOf("检查更新", "更新记录", "反馈问题", "闲晃官网", "帮助与支持", AboutCopy.DATA_NOTE, AboutCopy.AUTHOR)) {
            scrollTo(t)
            compose.onNodeWithText(t).assertIsDisplayed()
        }
    }

    @Test
    fun externalRowsOpenLinks() {
        val calls = about()
        compose.onNodeWithText("xianhuang.ai").performScrollTo().assertIsDisplayed()
        for (t in listOf("闲晃官网", "帮助与支持")) {
            scrollTo(t)
            compose.onNodeWithText(t).performClick()
        }
        assertEquals(listOf(HuangerLinks.WEBSITE, HuangerLinks.README), calls.urls)
    }

    /** 0.7.3.5:完整包的关于页也有《隐私政策》《用户协议》两行,各开各的网页;「帮助与支持」还在。 */
    @Test
    fun legalRowsOpenAgreementPages() {
        val calls = about()
        compose.onAllNodesWithTag("about-legal").assertCountEquals(1)
        for (t in listOf("隐私政策", "用户协议")) {
            scrollTo(t)
            compose.onNodeWithText(t).performClick()
        }
        assertEquals(listOf(HuangerLinks.APP_PRIVACY, HuangerLinks.APP_TERMS), calls.urls)
        scrollTo("帮助与支持")
        compose.onNodeWithText("帮助与支持").assertIsDisplayed()
    }

    @Test
    fun licenseRowOpensLicensesScreen() {
        val calls = about()
        compose.onNodeWithText(AboutCopy.AUTHOR).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("开源许可").performScrollTo().performClick()
        assertEquals(1, calls.licenses)
    }

    @Test
    fun feedbackSheetHasGitHubAndDiagnostics() {
        val calls = about()
        compose.onNodeWithText("反馈问题").performClick()
        compose.awaitOne(AboutCopy.FEEDBACK_SHEET_SUB)
        compose.onAllNodesWithTag("feedback-option").assertCountEquals(2)
        compose.onNodeWithText("复制诊断信息").assertIsDisplayed()
        compose.onNodeWithText(AboutCopy.FEEDBACK_GITHUB).performClick()
        compose.waitForIdle()
        assertEquals(listOf("issue://prefilled"), calls.urls)
    }

    /** 「复制诊断信息」先打开预览:整段文字看得见,点「复制」才进剪贴板。 */
    @Test
    fun feedbackDiagnosticsPreviewsThenCopies() {
        about()
        compose.onNodeWithText("反馈问题").performClick()
        compose.awaitOne("复制诊断信息").performClick()
        compose.awaitOne("不包含 API Key、聊天内容和屏幕内容")
        compose.waitUntil(5_000) { compose.onAllNodesWithText(sampleDiagnostics).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("diagnostics-text").assertIsDisplayed()
        compose.onNodeWithTag("diagnostics-share").assertExists()
        compose.onNodeWithTag("diagnostics-copy").performClick()
        compose.waitForIdle()
        var clip: String? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val cm = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(ClipboardManager::class.java)
            clip = cm.primaryClip?.getItemAt(0)?.text?.toString()
        }
        assertEquals(sampleDiagnostics, clip)
    }

    @Test
    fun checkRowStartsCheckWhenNoUpdate() {
        val calls = about(UpdateState(latest = r020.copy(version = "0.1.0")))
        compose.onNodeWithText(AboutCopy.UP_TO_DATE).assertIsDisplayed()
        compose.onNodeWithText("检查更新").performClick()
        assertEquals(1, calls.checks)
        compose.onAllNodesWithTag("update-dot", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun checkingShowsSpinner() {
        about(UpdateState(status = CheckStatus.Checking))
        compose.onNodeWithTag("update-spinner").assertExists()
    }

    @Test
    fun offlineShowsReason() {
        about(UpdateState(status = CheckStatus.Failed))
        compose.onNodeWithText(AboutCopy.OFFLINE).assertIsDisplayed()
    }

    @Test
    fun updateRowOpensUpdateSheet() {
        val calls = about(UpdateState(latest = r020, update = r020, status = CheckStatus.Done))
        compose.onNodeWithText("0.2.0 可更新").assertIsDisplayed()
        compose.onNodeWithTag("update-dot", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("检查更新").performClick()
        compose.awaitOne("发现新版本 0.2.0")
        compose.onNodeWithText("当前 0.1.0 Beta · 2026-11-05 发布").assertExists()
        compose.onNodeWithText("以后再说").assertExists()
        compose.onNodeWithText("下载更新").assertExists()
        compose.waitForIdle()
        assertEquals(0, calls.checks)
        assertTrue(calls.urls.isEmpty())
    }

    @Test
    fun updateWithoutApkStillOpensReleasePage() {
        val r = r020.copy(apkUrl = null)
        val calls = about(UpdateState(latest = r, update = r))
        compose.onNodeWithText("检查更新").performClick()
        compose.awaitOne("从 GitHub 下载").performClick()
        assertEquals(listOf(r.pageUrl), calls.urls)
    }

    @Test
    fun downloadedUpdateOffersInstallAndDelete() {
        var installs = 0
        var deletes = 0
        compose.setContent {
            HuangerTheme {
                androidx.compose.foundation.layout.Column {
                    UpdateDownloadActions(ai.xianhuang.agent.about.ApkDownloadState(ai.xianhuang.agent.about.DownloadPhase.Ready),
                        false, null, {}, { installs++ }, { deletes++ })
                }
            }
        }
        compose.onNodeWithText("安装更新").performClick()
        compose.onNodeWithText("删除下载").performClick()
        assertEquals(1, installs)
        assertEquals(1, deletes)
    }

    @Test
    fun downloadingShowsProgressAndCanBeCancelled() {
        var deletes = 0
        compose.setContent {
            HuangerTheme {
                androidx.compose.foundation.layout.Column {
                    UpdateDownloadActions(ai.xianhuang.agent.about.ApkDownloadState(ai.xianhuang.agent.about.DownloadPhase.Downloading, 50, 100),
                        false, null, {}, {}, { deletes++ })
                }
            }
        }
        compose.onNodeWithText("正在下载 50%").assertIsNotEnabled()
        compose.onNodeWithText("删除下载").performClick()
        assertEquals(1, deletes)
    }

    @Test
    fun pausedDownloadCanBeRetriedOrDeleted() {
        var retries = 0
        var deletes = 0
        compose.setContent {
            HuangerTheme {
                androidx.compose.foundation.layout.Column {
                    UpdateDownloadActions(ai.xianhuang.agent.about.ApkDownloadState(ai.xianhuang.agent.about.DownloadPhase.Paused, 50, 100),
                        false, null, { retries++ }, {}, { deletes++ })
                }
            }
        }
        compose.onNodeWithText("重新下载").assertIsEnabled().performClick()
        compose.onNodeWithText("删除下载").performClick()
        assertEquals(1, retries)
        assertEquals(1, deletes)
    }

    @Test
    fun failedDownloadCanBeRetried() {
        var retries = 0
        compose.setContent {
            HuangerTheme {
                androidx.compose.foundation.layout.Column {
                    UpdateDownloadActions(ai.xianhuang.agent.about.ApkDownloadState(ai.xianhuang.agent.about.DownloadPhase.Failed),
                        false, null, { retries++ }, {}, {})
                }
            }
        }
        compose.onNodeWithText("重新下载").performClick()
        assertEquals(1, retries)
    }

    /** 0.6.18:关于页不再有「更新记录」入口和面板;检查更新照旧。 */
    @Test
    fun noChangelogEntry() {
        about(UpdateState(latest = r020))
        compose.onNodeWithText("更新记录").assertDoesNotExist()
        compose.onNodeWithText(AboutCopy.CHECK).assertExists()
    }

    /** 侧栏最底下只有「设置」;有新版时设置旁带小红点。 */
    @Test
    fun drawerFooterHasSettingsWithDot() {
        val calls = mutableListOf<String>()
        compose.setContent {
            HuangerTheme {
                ChatDrawer(
                    Prerequisites.Check(emptyList()), DrawerSections(emptyList(), emptyList()), canSwitch = true,
                    onNew = {}, onMemory = {}, onBrowser = {},
                    onSettings = { calls += "settings" }, onOpen = {},
                    aboutDot = true,
                )
            }
        }
        compose.onNodeWithText("设置").assertIsDisplayed()
        compose.onAllNodesWithText("关于 Huanger").assertCountEquals(0)
        compose.onNodeWithTag("update-dot", useUnmergedTree = true).assertExists()
        val footer = compose.onNodeWithTag("drawer-footer").getUnclippedBoundsInRoot()
        val dot = compose.onNodeWithTag("update-dot", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(dot.top >= footer.top && dot.bottom <= footer.bottom)
        compose.onNodeWithText("设置").performClick()
        assertEquals(listOf("settings"), calls)
    }

    /** 侧栏(0.6.14.2 定稿):「路书」「记忆」两张插画大卡并排,下面功能卡第一行是「技能」,再是浏览器、后台屏、晃友群;没有「定时任务」「记忆与技能」。 */
    @Test
    fun drawerHasLushuMemoryCardsThenSkills() {
        val calls = mutableListOf<String>()
        compose.setContent {
            HuangerTheme {
                ChatDrawer(
                    Prerequisites.Check(emptyList()), DrawerSections(emptyList(), emptyList()), canSwitch = true,
                    onNew = {}, onMemory = { calls += "memory" }, onBrowser = {}, onSettings = {}, onOpen = {},
                    onSkills = { calls += "skills" }, onLushu = { calls += "lushu" },
                )
            }
        }
        compose.onAllNodesWithText("定时任务").assertCountEquals(0)
        compose.onAllNodesWithText("记忆与技能").assertCountEquals(0)
        compose.onNodeWithText("下一站，去哪儿").assertIsDisplayed()
        compose.onNodeWithText("越了解，越合拍").assertIsDisplayed()
        val skills = compose.onNodeWithTag("drawer-skills").getUnclippedBoundsInRoot()
        val lushu = compose.onNodeWithTag("drawer-lushu").getUnclippedBoundsInRoot()
        val memory = compose.onNodeWithTag("drawer-memory").getUnclippedBoundsInRoot()
        val browser = compose.onNodeWithText("浏览器").getUnclippedBoundsInRoot()
        assertEquals(lushu.top, memory.top)
        assertEquals(lushu.bottom, memory.bottom)
        assertTrue(lushu.left < memory.left && skills.top >= memory.bottom && browser.top >= skills.bottom)
        compose.onAllNodesWithTag("drawer-banner").assertCountEquals(0)
        compose.onNodeWithTag("drawer-lushu").performClick()
        compose.onNodeWithTag("drawer-skills").performClick()
        compose.onNodeWithTag("drawer-memory").performClick()
        assertEquals(listOf("lushu", "skills", "memory"), calls)
    }

    @Test
    fun drawerFooterNoDotWithoutUpdate() {
        compose.setContent {
            HuangerTheme {
                ChatDrawer(
                    Prerequisites.Check(emptyList()), DrawerSections(emptyList(), emptyList()), canSwitch = true,
                    onNew = {}, onMemory = {}, onBrowser = {}, onSettings = {}, onOpen = {},
                )
            }
        }
        compose.onNodeWithText("设置").assertIsDisplayed()
        compose.onAllNodesWithTag("update-dot", useUnmergedTree = true).assertCountEquals(0)
    }

    /** 设置首页「关于 Huanger」一行:有新版写「x 可更新」带红点。 */
    @Test
    fun settingsAboutRowShowsUpdate() {
        compose.setContent {
            HuangerTheme {
                SettingsContent(
                    status = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true),
                    androidRelease = "14", mainModel = "DeepSeek", onBack = {}, onProblem = {},
                    versionName = "0.1.0", updateVersion = "0.2.0",
                )
            }
        }
        scrollTo("0.2.0 可更新")
        compose.onNodeWithText("0.2.0 可更新").assertIsDisplayed()
        compose.onNodeWithTag("update-dot", useUnmergedTree = true).assertExists()
    }
}
