package ai.xianhuang.agent.cap.phone.a11y

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 打开 App 后认最上面的任务是不是它的(0.6.13 OPPO 回归 P2):设置任务最上面一页常是另一个包的页面,
 * 挪回来接着做时也算打开了;别的 App 的任务不算。
 */
class OpenedTaskTest {
    private val settings = "com.android.settings"
    private val agentDisplay = 7

    /** 最上面的任务 [top](最上面一页属于 [topPage]);[settingsTasks] 是设置的任务 → 屏。 */
    private fun opened(target: String, top: Int, topPage: String?, settingsTasks: Map<Int, Int>): Boolean {
        var asked = false
        val r = OpenedTask.ownedBy(target, top, topPage) { asked = true; settingsTasks }
        if (topPage == target) assertFalse("tasksOfPackage queried needlessly", asked)
        return r
    }

    @Test fun colorOsBatteryPageInsideTheSettingsTaskCountsAsSettingsOpened() {
        // OPPO A3x / ColorOS 15:设置任务 #8(affinity com.android.settings.root)最上面是 com.oplus.battery 的 PowerConsumptionActivity
        assertTrue(opened(settings, 8, "com.oplus.battery", mapOf(8 to agentDisplay)))
    }

    @Test fun xiaomiSecurityCenterInsideTheSettingsTaskCountsAsSettingsOpened() {
        // 小米 / 红米:设置 › 电池 是 com.miui.securitycenter 的页面
        assertTrue(opened(settings, 21, "com.miui.securitycenter", mapOf(21 to agentDisplay)))
    }

    @Test fun vivoIManagerInsideTheSettingsTaskCountsAsSettingsOpened() {
        // vivo:设置 › 电池 是 i管家 com.iqoo.secure 的页面
        assertTrue(opened(settings, 33, "com.iqoo.secure", mapOf(33 to agentDisplay)))
    }

    @Test fun theTargetsOwnTopPageNeedsNoExtraQuery() {
        assertTrue(opened(settings, 8, settings, emptyMap()))
    }

    @Test fun anotherAppsOwnTaskOnTopIsNotTheTarget() {
        // 最上面是 i管家自己开的任务(不是设置的):设置没打开
        assertFalse(opened(settings, 40, "com.iqoo.secure", mapOf(8 to 0)))
    }

    @Test fun settingsTaskElsewhereDoesNotMakeAnotherTopTaskCount() {
        // 设置有任务,但不是这块屏最上面的那一个
        assertFalse(opened(settings, 41, "com.oplus.battery", mapOf(8 to agentDisplay)))
    }

    @Test fun noTaskOrUnknownTopPageIsNotOpened() {
        assertFalse(opened(settings, -1, "com.oplus.battery", mapOf(8 to agentDisplay)))
        assertFalse(opened(settings, 8, null, mapOf(8 to agentDisplay)))
    }

    @Test fun oldHelperThatCannotListTasksFallsBackToTopPage() {
        // 旧助手 tasksOfPackage 返回 null → TaskMoves.parse 给空表:照旧只看最上面一页
        assertFalse(opened(settings, 8, "com.oplus.battery", ai.xianhuang.agent.cap.phone.display.TaskMoves.parse(null)))
    }
}
