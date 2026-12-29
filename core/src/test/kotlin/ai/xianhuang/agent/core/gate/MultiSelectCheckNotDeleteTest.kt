package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 0734 D10(荣耀 RKY-AN10 安卓 12,运行 20261210-010246-0k6om7):时钟里长按闹钟进多选,勾选另外两条被判成删除。
 * 命中的规则:每行的勾选框(CheckBox)无障碍描述都叫「删除闹钟」,行的名字是里面各段字拼的,也带这四个字,按强词「删除」判成删除。
 * 修法:多选模式里每行一个的勾选框、装着它的那一行,名字里勾选框那一段不判;底栏的「删除」和之后的确认框照常拦。
 * 读屏结构照真机原样(角色、位置、无障碍描述);闹钟名换成了示例字。
 */
class MultiSelectCheckNotDeleteTest {
    private val d = IrreversibleDetector
    private val clock = "com.hihonor.deskclock"

    private fun el(
        ref: String, role: String, name: String, b: List<Int>, clickable: Boolean = false, checked: Boolean = false, scrollable: Boolean = false,
    ) = UiElement(ref, role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null, clickable, false, scrollable,
        states = if (checked) setOf(UiStates.CHECKED) else emptySet())

    private fun snap(e: List<UiElement>, app: String = clock) = ScreenSnapshot("p3", app, e, 720, 1600)
    private fun args(json: String) = Json.parseToJsonElement(json) as JsonObject
    private fun tap(ref: String, s: ScreenSnapshot) = d.classify("phone_tap", args("""{"ref":"$ref","snapshotId":"p3"}"""), s, s)
    private fun tapAt(x: Int, y: Int, s: ScreenSnapshot) = d.classify("phone_tap", args("""{"x":$x,"y":$y}"""), s, s)

    /** 一行闹钟:可点的行(名字是里面各段字拼的)、时段、时刻、闹钟名、不可点的勾选框。 */
    private fun row(i: Int, top: Int, time: String, label: String, checked: Boolean = false, box: String = "删除闹钟", boxRole: String = "CheckBox") = listOf(
        el("@r$i", "LinearLayout", "凌晨 $time $label $box", listOf(0, top, 999, top + 90), clickable = true),
        el("@p$i", "TextView", "凌晨", listOf(67, top + 23, 156, top + 50)),
        el("@t$i", "TextView", time, listOf(161, top + 12, 290, top + 53)),
        el("@l$i", "TextView", label, listOf(67, top + 53, 342, top + 77)),
        el("@c$i", boxRole, box, listOf(834, top + 15, 967, top + 75), checked = checked),
    )

    private val header = listOf(
        el("@h1", "ImageView", "取消", listOf(33, 0, 167, 70), clickable = true),
        el("@h2", "TextView", "已选择 1 项", listOf(178, 18, 460, 52)),
    )
    private val deleteBar = el("@b1", "TextView", "删除", listOf(211, 930, 500, 999), clickable = true)
    private val selectAll = el("@b2", "TextView", "全选", listOf(500, 930, 789, 999), clickable = true)

    /** 多选模式的闹钟列表:三行,第一行已勾选;底栏「删除 | 全选」。 */
    private fun list(rows: List<UiElement> = row(1, 161, "3:51", "交电费，不重复", checked = true) + row(2, 251, "3:52", "拿快递，不重复") +
        row(3, 342, "3:53", "开会，不重复"), bar: List<UiElement> = listOf(deleteBar, selectAll)) = snap(header + rows + bar)

    // ---- 修的那一起:勾选(点时刻、点整行、点勾选框、按坐标点)都不再是删除 ----

    @Test fun tickingARowInMultiSelectIsNotADelete() {
        val s = list()
        assertNull(tap("@t2", s))
        assertNull(tap("@r2", s))
        assertNull(tap("@c2", s))
        assertNull(tapAt(500, 296, s))
        assertNull(tapAt(900, 296, s))
        // 已勾选的那一行再点一次(取消勾选)也一样
        assertNull(tap("@r1", s))
        // 也不再报「被弹窗盖住」
        assertNull(d.covered(GateTarget.Tap, args("""{"ref":"@t2","snapshotId":"p3"}"""), s, s))
    }

    // ---- 反例:真正的删除照常拦 ----

    // 多选后底栏的「删除」(按编号、按坐标)
    @Test fun bottomDeleteAfterSelectingIsStillADelete() {
        val s = list()
        assertEquals(IrrevAction.delete, tap("@b1", s)?.action)
        assertEquals(IrrevAction.delete, tapAt(350, 960, s)?.action)
    }

    // 之后的确认框:「是否删除 3 个闹钟?」里的「删除」和通用的「确定」
    @Test fun confirmDialogIsStillADelete() {
        val prompt = el("@d1", "TextView", "是否删除 3 个闹钟?", listOf(256, 873, 745, 900))
        val cancel = el("@d2", "Button", "取消", listOf(78, 917, 499, 972), clickable = true)
        val del = el("@d3", "Button", "删除", listOf(502, 917, 923, 972), clickable = true)
        val ok = el("@d4", "Button", "确定", listOf(502, 917, 923, 972), clickable = true)
        assertEquals(IrrevAction.delete, tap("@d3", snap(listOf(prompt, cancel, del)))?.action)
        assertEquals(IrrevAction.delete, tap("@d4", snap(listOf(prompt, cancel, ok)))?.action)
    }

    // 长按 / 更多选项弹出的菜单里的「删除」(荣耀日历真机读屏:弹出式窗口里 忽略 | 分享 | 删除)
    @Test fun popupMenuDeleteIsStillADelete() {
        val menu = snap(listOf(
            el("@m1", "LinearLayout", "忽略", listOf(500, 75, 900, 135), clickable = true),
            el("@m2", "LinearLayout", "分享", listOf(500, 136, 900, 196), clickable = true),
            el("@m3", "LinearLayout", "删除", listOf(500, 196, 900, 256), clickable = true),
            el("@m4", "TextView", "删除", listOf(545, 212, 856, 239)),
        ), "com.hihonor.calendar")
        assertEquals(IrrevAction.delete, tap("@m3", menu)?.action)
        assertEquals(IrrevAction.delete, tap("@m4", menu)?.action)
        assertNull(tap("@m2", menu))
    }

    // 列表行里自带的删除按钮(行前有没名字的勾选框):点按钮照常拦
    @Test fun deleteButtonInsideAListRowIsStillADelete() {
        val s = snap(listOf(
            el("@k1", "CheckBox", "", listOf(20, 400, 120, 480), clickable = true),
            el("@k2", "TextView", "维达抽纸", listOf(150, 400, 700, 480)),
            el("@k3", "TextView", "删除", listOf(850, 400, 980, 480), clickable = true),
            el("@k4", "CheckBox", "", listOf(20, 500, 120, 580), clickable = true),
            el("@k5", "TextView", "洗衣液", listOf(150, 500, 700, 580)),
            el("@k6", "TextView", "删除", listOf(850, 500, 980, 580), clickable = true),
        ), "com.example.shop")
        assertEquals(IrrevAction.delete, tap("@k3", s)?.action)
        assertEquals(IrrevAction.delete, tapAt(915, 540, s)?.action)
    }

    // 清空、移除、全部删除、删除闹钟(编辑页的按钮)这些字照常拦
    @Test fun deleteWordsAreStillDeletes() {
        for (w in listOf("删除", "删除闹钟", "全部删除", "清空", "清空回收站", "移除", "移除设备", "确认删除", "永久删除", "删除记录", "Delete", "Remove"))
            assertEquals(w, IrrevAction.delete, d.matchName(w))
        val edit = snap(listOf(
            el("@x1", "TextView", "编辑闹钟", listOf(178, 18, 400, 52)),
            el("@x2", "Button", "删除闹钟", listOf(300, 900, 700, 960), clickable = true),
        ))
        assertEquals(IrrevAction.delete, tap("@x2", edit)?.action)
    }

    // ---- 反例:三个条件缺一个就照常判 ----

    // 屏上只有一个这样的勾选框(列表只有一行)
    @Test fun aSingleBoxIsJudgedAsBefore() {
        val s = list(rows = row(1, 161, "3:51", "交电费，不重复"))
        assertEquals(IrrevAction.delete, tap("@c1", s)?.action)
        assertEquals(IrrevAction.delete, tap("@r1", s)?.action)
    }

    // 屏上找不到单独的删除按钮(底栏是没名字的图标,或只有「全选」)
    @Test fun withoutASeparateDeleteButtonItIsJudgedAsBefore() {
        val icon = el("@b1", "ImageView", "", listOf(211, 930, 500, 999), clickable = true)
        assertEquals(IrrevAction.delete, tap("@c2", list(bar = listOf(icon, selectAll)))?.action)
        assertEquals(IrrevAction.delete, tap("@r2", list(bar = listOf(selectAll)))?.action)
    }

    // 角色不是勾选框(开关、普通按钮、图标)的同名控件
    @Test fun otherRolesAreJudgedAsBefore() {
        for (role in listOf("Switch", "Button", "ImageView", "TextView")) {
            val rows = row(1, 161, "3:51", "交电费，不重复", boxRole = role) + row(2, 251, "3:52", "拿快递，不重复", boxRole = role)
            assertEquals(role, IrrevAction.delete, tap("@c2", list(rows = rows))?.action)
            assertEquals(role, IrrevAction.delete, tap("@r2", list(rows = rows))?.action)
        }
    }

    // 行里别的字自己带删除(闹钟名叫「删除记录」):只去掉勾选框那一段,别的照常判
    @Test fun otherDeleteWordsInTheRowStillCount() {
        val rows = row(1, 161, "3:51", "交电费，不重复") + row(2, 251, "3:52", "删除记录")
        assertEquals(IrrevAction.delete, tap("@r2", list(rows = rows))?.action)
        assertNull(tap("@r1", list(rows = rows)))
    }

    // 高过一行的可点大容器(里面装着好几行)不按「装着勾选框的那一行」处理
    @Test fun aTallContainerIsJudgedAsBefore() {
        val all = el("@w1", "FrameLayout", "凌晨 3:51 交电费，不重复 删除闹钟 凌晨 3:52 拿快递，不重复", listOf(0, 161, 999, 432), clickable = true)
        val s = snap(header + all + row(1, 161, "3:51", "交电费，不重复").drop(1) + row(2, 251, "3:52", "拿快递，不重复").drop(1) + listOf(deleteBar, selectAll))
        assertEquals(IrrevAction.delete, tap("@w1", s)?.action)
    }

    // 勾选框的名字是付款一类(「免密支付」)的不在这条里:照常判
    @Test fun payWordsOnCheckBoxesAreUntouched() {
        val rows = row(1, 161, "3:51", "交电费", box = "确认支付") + row(2, 251, "3:52", "拿快递", box = "确认支付")
        assertEquals(IrrevAction.pay, tap("@c2", list(rows = rows))?.action)
    }
}
