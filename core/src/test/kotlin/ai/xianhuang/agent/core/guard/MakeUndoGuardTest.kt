package ai.xianhuang.agent.core.guard

import ai.xianhuang.agent.core.agent.StopRules
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 建了又删、删了又建(make_undo)。默认生效,不看开关。
 * 场景取自 0.7.2.1 正式服荣耀 AGI-AN00 系统时钟(com.hihonor.deskclock):「改成闹钟吧」定不到明天,模型建一个闹钟、不对、删掉、
 * 换个名字和重复方式再建,23 步、6 分 45 秒里删了 4 次自己建的调试闹钟。正式包的运行记录拉不出来,
 * 界面树按截图 hn_12–hn_18(闹钟列表、编辑闹钟页、「是否删除此闹钟？」弹窗)构造。
 */
class MakeUndoGuardTest {
    private var n = 0
    private val pkg = "com.hihonor.deskclock"

    private fun els(vararg names: Pair<String, String>): JsonArray = buildJsonArray {
        for ((role, name) in names) add(buildJsonObject { put("ref", "@e${++n}"); put("role", role); put("name", name) })
    }
    /** 闹钟列表:原有两个关着的闹钟,加上 [mine] 这几个自己建的。 */
    private fun list(vararg mine: String, next: String = "1 天 51 分钟后响铃") = els("TextView" to "闹钟", "TextView" to next,
        "TextView" to "07:30", "TextView" to "09:00", *mine.map { "TextView" to it }.toTypedArray(),
        "Button" to "添加闹钟", "TextView" to "世界时钟", "TextView" to "秒表", "TextView" to "计时器")
    private fun edit(name: String, repeat: String = "只响一次") = els("Button" to "取消", "TextView" to "编辑闹钟", "Button" to "确定",
        "TextView" to "09", "TextView" to "00", "TextView" to "重复", "TextView" to repeat, "TextView" to "闹钟名", "TextView" to name,
        "Switch" to "响铃后删除此闹钟", "Button" to "删除闹钟")
    private fun dialog() = els("TextView" to "是否删除此闹钟？", "Button" to "取消", "Button" to "删除")

    /** 点 [name] 这个控件(或用 [tool] 打字),做成与否是 [ok],之后界面是 [after]。顺序同执行入口:落点 → 结果 → 效果 → 界面。 */
    private fun OperationGuards.act(name: String, after: JsonArray, tool: String = "phone_tap", ok: Boolean = true, role: String = "Button"): List<GuardVerdict> {
        noteAction("$pkg|$role|$name|[100, ${n++}, 900, 60]", null)
        val content = JsonObject(mapOf("ok" to JsonPrimitive(ok)) + if (ok) emptyMap() else mapOf("error" to JsonPrimitive("confirmation_required"),
            "counts_as_failure" to JsonPrimitive(false)))
        val r = result(tool, content)
        return r + (if (ok) effect("changed") else emptyList()) + frame("f${++n}", elementsHash(after)!!, shapeHash(after))
    }
    private fun OperationGuards.show(e: JsonArray) = frame("f${++n}", elementsHash(e)!!, shapeHash(e))
    private fun undo(v: List<GuardVerdict>) = v.filter { it.code == "make_undo" }

    /** 一遍:建一个叫 [name] 的闹钟,再进去删掉。返回每一步的结论。 */
    private fun OperationGuards.round(name: String, repeat: String = "只响一次"): List<List<GuardVerdict>> = listOf(
        act("添加闹钟", edit("闹钟")),
        act("闹钟名", edit(name, repeat), tool = "phone_type_text", role = "EditText"),
        act("确定", list("09:00 $name")),
        act("09:00 $name", edit(name, repeat), role = "TextView"),
        act("删除闹钟", dialog()),
        act("删除", list()),
    )

    @Test fun namesAreSortedIntoRemoveMakeConfirm() {
        for (s in listOf("删除", "删除闹钟", "确认删除", "移除", "Delete", "remove alarm")) assertEquals(s, UndoKind.Remove, UndoKind.of(s))
        for (s in listOf("添加闹钟", "新建", "保存", "完成", "+", "Add", "Save")) assertEquals(s, UndoKind.Make, UndoKind.of(s))
        for (s in listOf("确定", "确认", "好", "OK")) assertEquals(s, UndoKind.Confirm, UndoKind.of(s))
        // 带「删除」的开关、说明文字、列表里的一行都不是删除按钮
        for (s in listOf("响铃后删除此闹钟", "是否删除此闹钟？", "09:00 交电费 | 周一", "取消", "", "删除后找不回来,所以先问你这一次")) assertNull(s, UndoKind.of(s))
    }

    /** 建了又删:第 2、3 遍提醒,第 5 遍叫停;结论出在删完之后的下一个动作上。每次名字、重复方式都不同,别的守卫数不到。 */
    @Test fun makingAndDeletingAgainWarnsOnTheSecondAndThirdRoundAndStopsOnTheFifth() {
        val g = OperationGuards(Int.MAX_VALUE)
        g.show(list())
        val names = listOf("交电费", "交电费（明天同一时间重复设置）", "交电费 周一", "交电费（一次）", "交电费（试）")
        val repeats = listOf("只响一次", "只响一次", "每周一", "法定工作日", "每天")
        val all = mutableListOf<List<GuardVerdict>>()
        for (i in names.indices) all += g.round(names[i], repeats[i])
        // 第 5 遍删完,再要动手时叫停
        all += listOf(g.act("添加闹钟", edit("闹钟")))
        val at = all.indices.filter { undo(all[it]).isNotEmpty() }
        // 一遍 6 步:第 2 遍删完后的下一步是第 13 步(下标 12),第 3 遍之后是下标 18,第 5 遍之后是下标 30
        assertEquals(listOf(12, 18, 30), at)
        val warn = undo(all[12]).single()
        assertEquals(Severity.Warn, warn.severity)
        assertEquals(JsonPrimitive(2), warn.evidence["count"])
        assertTrue(warn.nudge!!, "2 times" in warn.nudge!! && "ask_user" in warn.nudge!! && "comes out the same" in warn.nudge!! && "Do not build" !in warn.nudge!!)
        // G-1:每遍名字、重复方式都不同,一直走到新界面:第 5 遍只提醒,不叫停
        assertEquals(Severity.Warn, undo(all[30]).single().severity)
        assertEquals(null, g.stop?.code)
        assertTrue(all.flatten().none { it.code in setOf("no_progress", "same_spot", "fine_adjust", "repeating_action") })
    }

    // G-1 原句:「把这 5 条草稿逐条改:删掉旧的、按新标题保存」每条内容不同,第 5 遍被判成建了又删叫停;现在只提醒
    // 反例:5 遍建的、删的一模一样(界面全是见过的),第 5 遍仍叫停
    @Test fun identicalRoundsWithoutNewScreensStillStop() {
        val g = OperationGuards(Int.MAX_VALUE)
        g.show(list())
        val all = mutableListOf<List<GuardVerdict>>()
        repeat(5) { all += g.round("交电费") }
        all += listOf(g.act("添加闹钟", edit("闹钟")))
        assertEquals(Severity.Stop, undo(all.last()).single().severity)
        assertEquals("make_undo", g.stop?.code)
        assertTrue(StopRules.guard(g.stop!!).reason, "建了又删" in StopRules.guard(g.stop!!).reason)
    }

    /** 不打字、加号没有名字也认得出「建」:拨好时间点右上角的「确定」存下来;删除弹窗上的按钮叫「确定」也算同一次删。 */
    @Test fun savingWithTheTickCountsAsMakingEvenWithoutTyping() {
        val g = OperationGuards()
        g.show(list())
        val v = (1..3).flatMap { i ->
            g.act("", edit("闹钟"), role = "ImageButton") + g.act("确定", list("0$i:00 闹钟")) + g.act("0$i:00 闹钟", edit("闹钟"), role = "TextView") +
                g.act("删除闹钟", els("TextView" to "是否删除此闹钟？", "Button" to "取消", "Button" to "确定")) + g.act("确定", list())
        } + g.act("", edit("闹钟"), role = "ImageButton")
        assertEquals(listOf(2, 3), undo(v).map { (it.evidence["count"] as JsonPrimitive).content.toInt() })
    }

    /** 只删不建(逐条清理列表)不数:两次删之间没有「建」。 */
    @Test fun deletingSeveralItemsInARowIsNotFlagged() {
        val g = OperationGuards()
        val items = (1..6).map { "0$it:00 闹钟 $it" }
        g.show(list(*items.toTypedArray()))
        val v = items.indices.flatMap { i ->
            val left = items.drop(i + 1).toTypedArray()
            g.act(items[i], edit("闹钟 ${i + 1}"), role = "TextView") + g.act("删除闹钟", dialog()) + g.act("删除", list(*left))
        } + g.act("世界时钟", els("TextView" to "世界时钟"), role = "TextView")
        assertTrue(undo(v).isEmpty())
    }

    /** 只建不删(连着建几个)不数;建了一个、删了一个(一遍)也不提醒。 */
    @Test fun makingSeveralOrOneMistakeIsNotFlagged() {
        val g = OperationGuards()
        g.show(list())
        val made = (1..5).flatMap { i ->
            val mine = (1..i).map { "0$it:00 提醒 $it" }.toTypedArray()
            g.act("添加闹钟", edit("闹钟")) + g.act("闹钟名", edit("提醒 $i"), tool = "phone_type_text", role = "EditText") + g.act("确定", list(*mine))
        }
        assertTrue(undo(made).isEmpty())
        val g2 = OperationGuards()
        g2.show(list())
        val once = g2.round("交电费").flatten() + g2.act("添加闹钟", edit("闹钟")) + g2.act("闹钟名", edit("交电费"), tool = "phone_type_text", role = "EditText") +
            g2.act("确定", list("09:00 交电费"))
        assertTrue(undo(once).isEmpty())
    }

    /** 删的那一下没做成(被确认关卡拦下、没发出去)不算删:建了以后删除一直被拦,由别的规则管。 */
    @Test fun aRemovalThatWasNotCarriedOutDoesNotCount() {
        val g = OperationGuards()
        g.show(list())
        val v = (1..4).flatMap { i ->
            g.act("添加闹钟", edit("闹钟")) + g.act("闹钟名", edit("交电费 $i"), tool = "phone_type_text", role = "EditText") + g.act("确定", list("09:00 交电费 $i")) +
                g.act("09:00 交电费 $i", edit("交电费 $i"), role = "TextView") + g.act("删除闹钟", edit("交电费 $i"), ok = false) + g.act("取消", list("09:00 交电费 $i"))
        }
        assertTrue(undo(v).isEmpty())
    }

    /** 删完回到的界面不是同一屏(每遍在不同的页上删不同的东西)不数到一起。 */
    @Test fun roundsEndingOnDifferentScreensAreCountedApart() {
        val g = OperationGuards()
        g.show(list())
        val v = (1..4).flatMap { i ->
            g.act("新建", els("TextView" to "新建第 $i 类")) + g.act("保存", els("TextView" to "已保存")) +
                g.act("删除", els("TextView" to "这是第 $i 类的列表页,各不相同 ${"x".repeat(i)}", *Array(i) { "TextView" to "项" }))
        } + g.act("返回", list(), role = "ImageButton")
        assertTrue(undo(v).isEmpty())
    }
}
