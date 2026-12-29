package ai.xianhuang.agent.core.prompt

import ai.xianhuang.agent.core.agent.BatchRunner
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.12 p-midlow:提示词审查「中/低」条目在 7808c3feb 上复核后仍存在、本线程修掉的几处。
 * 每条都断言改前的原句不在了(反例)、改后的句子在(原句的修法)。
 */
class MidLowReviewTest {
    private fun tool(name: String) = Prompts.read("tools/$name.md")

    /** P-M18:读脚本连同源 GET 也拦(ReadScriptProtocolTest),站点命令说明不能再说它可以。 */
    @Test fun siteCommandHasNoNetwork() {
        val t = tool("web_run_site_command")
        assertFalse(t, "may make same-origin GET" in t)
        assertTrue(t, "no network requests" in t)
    }

    /** P-M6:handle_obstacle(login) 的提示与系统提示的登录墙顺序一致:手机上先密码箱。 */
    @Test fun loginHintTriesVaultFirst() {
        val h = Feedback["barrier.login"]
        assertTrue(h, h.startsWith("This step needs sign-in. On the phone screen try phone_vault_fill first"))
        assertTrue(h, "hand_to_user with reason login" in h)
    }

    /** P-M12(2)(13):网页 type_text/clear_text 的 schema 有 x/y,正文也说明按点输入/清空。 */
    @Test fun webTextToolsExplainPoint() {
        for (n in listOf("type_text", "clear_text")) {
            val t = tool(n)
            assertTrue(n, "x+y, or the @vN ref from {{find_visually}}" in t)
        }
    }

    /** P-L14、P-M3:schedule_task 第一段分成几段,去掉重复的「phone_set_alarm for alarms.」。 */
    @Test fun scheduleTaskSplitAndNoDuplicateAlarmLine() {
        val t = tool("schedule_task")
        assertFalse(t, "phone_set_alarm for alarms." in t)
        // F5 B10:段落仍在 op=list 前分开;句末的禁令「never say scheduled tasks are impossible」挪进 scheduled-task 技能
        assertTrue(t, "(每天8点查天气发我 is one task).\nop=list" in t)
        assertFalse(t, "never say scheduled tasks are impossible" in t)
        assertTrue(t, t.lines().all { it.length <= 1200 })
    }

    /** P-M16:do_steps 的 steps、steps[].tool 补上 description。 */
    @Test fun doStepsFieldsHaveDescriptions() {
        val s = BatchRunner.spec(listOf("phone_tap")).parametersJsonSchema
        assertTrue(s, "\"description\":\"The actions in order, at most 20; all on the same screen.\"" in s)
        assertTrue(s, "\"description\":\"Tool for this step: one of the listed tools, called as on its own.\"" in s)
    }

    /** P-M4:phone_observe 说明 screenshotId 只是屏幕编号,不能当 snapshotId。 */
    @Test fun observeNamesScreenshotId() {
        val t = tool("phone_observe")
        assertTrue(t, "screenshotId (an integer): it only names this screen for view_past_screens and ride_result_card, never an element" in t)
    }

    /** P-M19(4)(5):task_memory_search 指回 history_read;web_interact 的 key 不和 web_press_key 抢方向键。 */
    @Test fun overlappingToolsPointToEachOther() {
        assertTrue("For earlier turns of this conversation use history_read." in tool("task_memory_search"))
        val w = tool("web_interact")
        assertFalse(w, "Control+A, ArrowDown" in w)
        assertTrue(w, "that web_press_key does not offer" in w)
    }
}
