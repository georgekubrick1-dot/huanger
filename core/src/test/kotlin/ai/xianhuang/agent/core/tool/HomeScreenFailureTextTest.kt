package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.HOME_HELPER_OUTDATED
import ai.xianhuang.agent.core.uistate.HOME_NEEDS_OWN_TASK
import ai.xianhuang.agent.core.uistate.action
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 复验 s23_c8a2:已开过后台屏再要桌面,phone_home_screen 只回 "The action failed: home_screen_needs_own_task",
 * 模型接着试了 HOME 键、系统命令、三个桌面包名,白走 26 步。两个失败码随结果都要说清现在是什么情况、什么行得通
 * (端口失败按码取说明,见 ScreenContext.action)。
 */
class HomeScreenFailureTextTest {
    private fun message(code: String): String {
        val r = toolDispatcher(FakeScreen()).ctx.action(ActionResult.Failed(code))
        assertEquals(JsonPrimitive(code), r.content["error"])
        return (r.content["message"] as JsonPrimitive).content
    }

    @Test fun bothFailuresSayWhatWorks() {
        val own = message(HOME_NEEDS_OWN_TASK)
        assertTrue(own, "separate message" in own && "not to send the same words again" in own && "cannot work later in this task" in own && "The action failed" !in own)
        val helper = message(HOME_HELPER_OUTDATED)
        assertTrue(helper, "phone helper" in helper && "retrying gives the same result" in helper && "The action failed" !in helper)
    }

    /** 复验3 13r_occB、s23_occB:主屏被另一个任务占着时,说明只讲这件事,不带「助手 / 无障碍没开、已开启继续 / 改用网页」那段。 */
    @Test fun mainScreenBusySaysOnlyThat() {
        val busy = message(HomeScreenFailures.MAIN_SCREEN_BUSY)
        assertTrue(busy, "another 闲晃 task is using the user's main screen" in busy && "once that task ends" in busy)
        assertTrue(busy, "accessibility" !in busy && "已开启" !in busy && "改用网页" !in busy && "The action failed" !in busy)
    }
}
