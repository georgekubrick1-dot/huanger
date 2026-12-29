package ai.xianhuang.agent.core.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 资源检查(0732 修法 F1、G3、G4、G5、G6):
 * - 个人数据类技能(闹钟、提醒、日程、定时任务、消息)要有删、改两节;
 * - 提示词和技能里不许把「没看到失败」写成「已完成」;
 * - 为设闹钟写的「不要拨滚轮」只管设新闹钟,不误伤删、改。
 */
class PersonalDataSkillCrudTest {
    private fun res(path: String) = javaClass.classLoader.getResource(path).also { assertNotNull(path, it) }!!.readText()

    private fun headings(text: String) = text.lines().filter { it.startsWith("## ") }.map { it.removePrefix("## ").trim() }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun personalDataSkillsHaveEditAndDeleteSections() {
        for (skill in listOf("alarm-clock", "todo-reminder", "scheduled-task")) {
            val h = headings(res("skills/$skill/SKILL.md"))
            assertTrue("$skill 缺「改」:$h", h.any { it == "改" })
            assertTrue("$skill 缺「删」:$h", h.any { it == "删" })
            assertTrue("$skill 缺「查」:$h", h.any { it == "查" })
        }
        // 消息:改、删、撤回写在一节里
        assertTrue(headings(res("skills/messaging/SKILL.md")).any { "删" in it && "撤回" in it })
        // 反例:只有「增」的旧写法会被抓到
        assertFalse(headings("## 步骤\n1. 设闹钟\n## 完成标准\n").any { it == "删" })
    }

    @Test fun genericEditDeleteSkillCoversEveryEntry() {
        val s = res("skills/edit-delete/SKILL.md")
        assertTrue("level: ability" in s)
        listOf("holdMs", "左滑", "更多", "确认", "回到列表").forEach { assertTrue(it, it in s) }
        // 被引用的场景技能能找到它(uses 只能指向 ability)
        listOf("alarm-clock", "todo-reminder").forEach { assertTrue(it, "edit-delete" in res("skills/$it/SKILL.md")) }
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun rideHailingCanCancel() {
        val s = res("skills/ride-hailing/SKILL.md")
        assertTrue(headings(s).any { it == "取消订单" })
        assertTrue("已取消" in s && "取消费" in s)
    }

    /** 把未核实定成完成的说法(r3 §1.3 第 3 条原句)。 */
    private val UNVERIFIED_AS_DONE = listOf(
        Regex("report it as set"),
        Regex("即算设好"),
        Regex("closes without an error\\), it is saved"),
        Regex("so this one is set but not visible"),
    )

    @Test fun noUnseenFailureCountsAsSuccess() {
        val files = listOf("prompts/tools/phone_set_alarm.md", "prompts/feedback/tools.md", "skills/alarm-clock/SKILL.md")
        for (f in files) {
            val t = res(f)
            UNVERIFIED_AS_DONE.forEach { r -> assertFalse("$f 仍有「${r.pattern}」", r.containsMatchIn(t)) }
        }
        // 反例:0.7.2.12 的原句会被抓到
        val old = "earlier_alarm_first means it is set but an earlier alarm comes first, so it cannot be seen from here: report it as set;"
        assertTrue(UNVERIFIED_AS_DONE.any { it.containsMatchIn(old) })
        val oldCal = "When the screen after saving shows the event (or the new-event screen closes without an error), it is saved: report it."
        assertTrue(UNVERIFIED_AS_DONE.any { it.containsMatchIn(oldCal) })
    }

    /** 把 ok 当成「做成了」的说法(F3/E B7:ok 只表示没失败,只有 done_verified 说明写操作做成了)。 */
    private val OK_AS_DONE = listOf(
        Regex("ok:? ?true\\b[^.;]{0,40}\\bmeans it is (saved|done|set|sent|deleted)", RegexOption.IGNORE_CASE),
        Regex("返回 ?ok[^。;；]{0,8}(就算|即算|即为|就是)(完成|成功|做成|设好|存好)"),
    )

    /** F3/E B7:提示词、技能、知识全资源扫描,未核实当完成、ok 当完成的句子清零。 */
    @Test fun noResourceTreatsOkOrUnseenAsDone() {
        val root = java.io.File("src/main/resources")
        val files = root.walkTopDown().filter { it.isFile && it.extension == "md" }.toList()
        assertTrue("资源扫描没找到文件", files.size > 100)
        val hits = files.flatMap { f ->
            val t = f.readText()
            (UNVERIFIED_AS_DONE + OK_AS_DONE).filter { it.containsMatchIn(t) }.map { "${f.relativeTo(root)}: ${it.pattern}" }
        }
        assertTrue("仍把未核实或 ok 当完成:\n" + hits.joinToString("\n"), hits.isEmpty())
        // 原句:0.7.2.12 vault_save 工具说明
        assertTrue(OK_AS_DONE.any { it.containsMatchIn("The result never contains the value: ok true with saved true means it is saved (it carries only the name).") })
        assertTrue(OK_AS_DONE.any { it.containsMatchIn("skill_save 返回 ok 就算完成") })
        // 反例:只说失败、或说 ok 只表示没失败的不算
        assertFalse(OK_AS_DONE.any { it.containsMatchIn("If the app does not reach the foreground, it returns ok:false with what is there instead.") })
        assertFalse(OK_AS_DONE.any { it.containsMatchIn("ok true = not failed.") })
        // status 说明:只有 done_verified 算写操作做成
        val legend = ai.xianhuang.agent.core.prompt.Feedback["status.legend"]
        listOf("done_verified", "dispatched", "partial", "failed", "refused", "ok true = not failed").forEach { assertTrue(it, it in legend) }
    }

    @Test fun setAlarmBansDoNotCoverEditOrDelete() {
        val tools = res("prompts/feedback/tools.md")
        val loop = res("prompts/feedback/loop.md")
        fun section(t: String, key: String) = t.substringAfter("## $key\n").substringBefore("\n## ")
        assertTrue("only for setting a new alarm" in section(tools, "alarm.screen_opened"))
        assertTrue("long-press" in section(tools, "alarms.opened"))
        assertTrue("changing or deleting an existing alarm" in section(loop, "clock_screen_steps"))
        assertTrue("changing or deleting an existing alarm" in section(loop, "clock_alarm_needs_date"))
        // 反例:原句只说「Stop turning wheels or picking dates there.」没有限定
        assertFalse("changing or deleting" in "You have spent 8 steps on the clock app's own screens. Stop turning wheels or picking dates there.")
    }

    @Test fun alarmToolNoLongerDeletesAgendaByItself() {
        val t = res("prompts/feedback/tools.md")
        assertFalse("## alarm.replaced_agenda" in t)
        assertEquals(true, "nothing was removed" in t.substringAfter("## alarm.same_agenda\n").substringBefore("\n## "))
    }
}
