package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 0735 F-05(荣耀 RKY-AN10 安卓 12,运行 20261210-022724-3t1exl):系统日历新建日程页,点标题栏「完成」保存被判成删除拦了 3 次。
 * 命中的规则:「完成」是通用确认键,同屏有删除类强词就算删除;强词来自标题输入框右边的清除键,无障碍描述叫「删除标题」。
 * 修法:判通用确认键的同屏上下文时,输入框自己那一行的清除 / 移除键(可点小图标,贴着框右端,名字是「删除」或「删除」加那个框的提示语)不算。
 * 0735 F-05 补充(同一台真机,运行 20261210-024152-wvi23k):联系人新建联系人页点「完成」同样被判成删除、出了删除确认卡。
 * 强词来自电话号码框右边去掉这一行的 ⊗:可点的 delete_button_container、里面不可点的按钮「删除」、
 * 还有装着它们的那一行(名字是各段字拼的「手机 138 0000 0000 删除」)。
 * 两页的读屏结构都照真机原样(角色、位置、资源 ID、无障碍描述);标题、姓名换成了示例字。
 */
class FieldClearKeyNotDeleteTest {
    private val d = IrreversibleDetector
    private val calendar = "com.hihonor.calendar"

    private fun el(
        ref: String, role: String, name: String, b: List<Int>, clickable: Boolean = false, editable: Boolean = false,
        resourceId: String? = null, placeholder: String? = null, scrollable: Boolean = false,
    ) = UiElement(ref, role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, resourceId, clickable, editable, scrollable, placeholder = placeholder)

    private fun snap(e: List<UiElement>) = ScreenSnapshot("p1", calendar, e, 720, 1600)
    private fun args(json: String) = Json.parseToJsonElement(json) as JsonObject
    private fun tap(ref: String, s: ScreenSnapshot) = d.classify("phone_tap", args("""{"ref":"$ref","snapshotId":"p1"}"""), s, s)

    private val done = el("@e3", "ImageView", "完成", listOf(834, 5, 967, 65), clickable = true)
    private val title = el("@e4", "AutoCompleteTextView", "周会", listOf(178, 70, 856, 140), clickable = true, editable = true, resourceId = "title", placeholder = "标题")
    private val clear = el("@e5", "ImageView", "删除标题", listOf(856, 80, 967, 130), clickable = true)

    /** 新建日程页:取消 | 新建日程 | 完成;标题框和它的清除键;地点、全天、开始、结束、添加更多项。没有可滚动区。 */
    private fun page(titleField: UiElement = title, clearKey: UiElement = clear, vararg more: UiElement) = snap(listOf(
        el("@e1", "ImageView", "取消", listOf(33, 0, 167, 70), clickable = true),
        el("@e2", "TextView", "新建日程", listOf(178, 18, 400, 52)),
        done, titleField, clearKey,
        el("@e6", "View", "地点", listOf(133, 150, 999, 220), clickable = true),
        el("@e7", "TextView", "地点", listOf(178, 171, 999, 198)),
        el("@e8", "TextView", "全天", listOf(178, 251, 778, 278)),
        el("@e9", "Switch", "全天日程", listOf(800, 235, 934, 295), clickable = true),
        el("@e10", "View", "开始 12月11日 下午3:00", listOf(0, 301, 999, 360), clickable = true),
        el("@e13", "View", "结束 下午4:00", listOf(0, 361, 999, 421), clickable = true),
        el("@e17", "Button", "添加更多项", listOf(161, 441, 417, 468), clickable = true),
    ) + more)

    // ---- 修的那一起:三种点法都不再是删除 ----

    @Test fun saveOnTheNewEventPageIsNotADelete() {
        val s = page()
        assertNull(tap("@e3", s))
        assertNull(d.classify("phone_tap", args("""{"x":900,"y":35,"target":"右上角「完成」文字按钮"}"""), s, s))
        assertNull(d.matchName("完成", s, done))
    }

    // 提示语正显示在框里(还没打字)时一样
    @Test fun saveWithAnEmptyTitleIsNotADelete() {
        val empty = UiElement("@e4", "AutoCompleteTextView", "标题", 517, 105, listOf(178, 70, 856, 140), "title", true, true, false, hint = true)
        assertNull(tap("@e3", page(titleField = empty)))
    }

    // ---- 反例:范围只有「输入框自己的清除键」这一种 ----

    // 直接点清除键照旧判(没改:它的名字本身带删除)
    @Test fun tappingTheClearKeyItselfIsJudgedAsBefore() {
        assertEquals(IrrevAction.delete, tap("@e5", page())?.action)
    }

    // 不知道点的是哪个元素时照旧按整屏算
    @Test fun unknownTapTargetStillCountsTheWholeScreen() {
        assertEquals(IrrevAction.delete, d.matchName("完成", page()))
    }

    // 同一页上另有真的删除按钮(编辑页底部「删除日程」):「完成」照旧算删除
    @Test fun aRealDeleteButtonOnThePageStillCounts() {
        val remove = el("@e20", "Button", "删除日程", listOf(300, 900, 700, 960), clickable = true)
        assertEquals(IrrevAction.delete, tap("@e3", page(more = arrayOf(remove)))?.action)
        assertEquals(IrrevAction.delete, tap("@e20", page(more = arrayOf(remove)))?.action)
    }

    // 名字对不上那个框的提示语:不算清除键
    @Test fun nameMustBeDeletePlusThatFieldsHint() {
        // 框的提示语是「地点」,图标叫「删除标题」
        assertEquals(IrrevAction.delete, tap("@e3", page(titleField = title.copy(placeholder = "地点")))?.action)
        // 框没有提示语
        assertEquals(IrrevAction.delete, tap("@e3", page(titleField = title.copy(placeholder = null)))?.action)
        // 图标叫「删除日程」「删除提醒」「删除它」「确认删除」
        for (n in listOf("删除日程", "删除提醒", "删除它", "确认删除"))
            assertEquals(n, IrrevAction.delete, tap("@e3", page(clearKey = clear.copy(name = n)))?.action)
    }

    // 不贴着那个输入框(不同一行、离得远)、不是小图标、不可点:不算清除键
    @Test fun keyMustSitOnThatFieldAsASmallClickableIcon() {
        val below = clear.copy(bounds = listOf(856, 480, 967, 530))
        assertEquals(IrrevAction.delete, tap("@e3", page(clearKey = below))?.action)
        val leftOfField = clear.copy(bounds = listOf(40, 80, 150, 130))
        assertEquals(IrrevAction.delete, tap("@e3", page(clearKey = leftOfField))?.action)
        val wide = clear.copy(bounds = listOf(0, 800, 999, 880))
        assertEquals(IrrevAction.delete, tap("@e3", page(clearKey = wide))?.action)
        val label = clear.copy(clickable = false)
        assertEquals(IrrevAction.delete, tap("@e3", page(clearKey = label))?.action)
    }

    // ---- F-05 补充:联系人新建页,电话号码框右边的「删除」(去掉这一行号码) ----

    private val contacts = "com.hihonor.contacts"
    private val phoneRow = el("@e38", "LinearLayout", "手机 138 0000 0000 删除", listOf(178, 400, 934, 461), clickable = true, resourceId = "mainLayout")
    private val removeKey = el("@e42", "FrameLayout", "删除", listOf(867, 425, 934, 455), clickable = true, resourceId = "delete_button_container")
    private val removeIcon = el("@e43", "Button", "删除", listOf(867, 425, 934, 455))

    private fun contactPage(row: UiElement = phoneRow, key: UiElement = removeKey, icon: UiElement = removeIcon, vararg more: UiElement) =
        ScreenSnapshot("p1", contacts, listOf(
            el("@e13", "ImageView", "取消", listOf(33, 37, 167, 107), clickable = true),
            el("@e14", "TextView", "新建联系人", listOf(178, 55, 456, 89)),
            el("@e15", "ImageView", "完成", listOf(834, 42, 967, 102), clickable = true),
            el("@e16", "ImageView", "编辑头像", listOf(422, 127, 578, 197), clickable = true),
            el("@e17", "TextView", "保存至：手机", listOf(367, 213, 634, 240)),
            el("@e18", "TextView", "仅保存在手机，开启云空间可同步", listOf(208, 240, 792, 264)),
            el("@e36", "LinearLayout", "王小明", listOf(178, 279, 934, 339), clickable = true, resourceId = "NameLayout"),
            el("@e37", "EditText", "王小明", listOf(178, 299, 934, 339), clickable = true, editable = true, placeholder = "姓名"),
            el("@e21", "LinearLayout", "公司", listOf(178, 339, 934, 400), clickable = true, resourceId = "org_layout"),
            el("@e22", "EditText", "公司", listOf(178, 360, 934, 400), clickable = true, editable = true, placeholder = "公司"),
            row,
            el("@e39", "Spinner", "手机", listOf(178, 420, 495, 460), clickable = true, scrollable = true),
            el("@e40", "TextView", "手机", listOf(178, 426, 345, 453)),
            el("@e41", "EditText", "138 0000 0000", listOf(517, 420, 856, 460), clickable = true, editable = true, placeholder = "电话号码"),
            key, icon,
            el("@e44", "LinearLayout", "添加号码 添加", listOf(178, 461, 934, 522), clickable = true, resourceId = "kind_add_items"),
            el("@e45", "TextView", "添加号码", listOf(178, 481, 856, 521)),
            el("@e46", "ImageButton", "添加", listOf(867, 486, 934, 516), clickable = true),
            el("@e47", "LinearLayout", "私人 电子邮件", listOf(178, 522, 934, 582), clickable = true, resourceId = "mainLayout"),
            el("@e28", "Spinner", "私人", listOf(178, 542, 495, 582), clickable = true, scrollable = true),
            el("@e30", "EditText", "电子邮件", listOf(517, 542, 856, 582), clickable = true, editable = true, placeholder = "电子邮件"),
            el("@e31", "TextView", "备注", listOf(178, 602, 495, 642)),
            el("@e32", "EditText", "备注", listOf(517, 602, 856, 642), clickable = true, editable = true, placeholder = "备注"),
            el("@e33", "LinearLayout", "加入群组", listOf(0, 643, 999, 703), clickable = true, resourceId = "group_membership_view"),
            el("@e35", "Button", "添加更多项", listOf(161, 720, 417, 747), clickable = true),
        ) + more, 720, 1600)

    @Test fun saveOnTheNewContactPageIsNotADelete() {
        val s = contactPage()
        assertNull(tap("@e15", s))
        assertNull(d.classify("phone_tap", args("""{"x":900,"y":72}"""), s, s))
    }

    // 点的就是那一行的「删除」按钮(按编号点容器、点里面的图标,按坐标点):照常拦
    @Test fun tappingTheRowDeleteButtonItselfIsStillADelete() {
        val s = contactPage()
        assertEquals(IrrevAction.delete, tap("@e42", s)?.action)
        assertEquals(IrrevAction.delete, tap("@e43", s)?.action)
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"x":900,"y":440}"""), s, s)?.action)
    }

    // 「删除」不贴着输入框(别的行上的、输入框左边的、离得远的)、不是小图标(底部的「删除」按钮)、叫「删除联系人」:「完成」照旧算删除
    @Test fun otherDeleteControlsOnTheFormStillCount() {
        fun moved(b: List<Int>) = contactPage(key = removeKey.copy(bounds = b), icon = removeIcon.copy(bounds = b))
        assertEquals(IrrevAction.delete, tap("@e15", moved(listOf(867, 780, 934, 810)))?.action)
        assertEquals(IrrevAction.delete, tap("@e15", moved(listOf(60, 425, 127, 455)))?.action)
        assertEquals(IrrevAction.delete, tap("@e15", moved(listOf(940, 425, 999, 455)))?.action)
        val bottom = el("@x1", "Button", "删除", listOf(100, 900, 900, 960), clickable = true)
        assertEquals(IrrevAction.delete, tap("@e15", contactPage(more = arrayOf(bottom)))?.action)
        assertEquals(IrrevAction.delete, tap("@x1", contactPage(more = arrayOf(bottom)))?.action)
        val whole = el("@x2", "TextView", "删除联系人", listOf(178, 800, 500, 840), clickable = true)
        assertEquals(IrrevAction.delete, tap("@e15", contactPage(more = arrayOf(whole)))?.action)
        assertEquals(IrrevAction.delete, tap("@x2", contactPage(more = arrayOf(whole)))?.action)
        // 不可点的「删除」字样不在这种键里面(页面上别处的一行字)
        val label = el("@x3", "TextView", "删除", listOf(178, 800, 300, 840))
        assertEquals(IrrevAction.delete, tap("@e15", contactPage(more = arrayOf(label)))?.action)
    }

    // 装着键的那一行:只去掉键的名字那一段;行里别的字自己带删除、行太高(不是一行)、行里没有输入框的,照旧算
    @Test fun onlyTheKeysOwnWordIsDroppedFromItsRow() {
        val other = phoneRow.copy(name = "删除记录 138 0000 0000 删除")
        assertEquals(IrrevAction.delete, tap("@e15", contactPage(row = other))?.action)
        val tall = phoneRow.copy(bounds = listOf(178, 400, 934, 620))
        assertEquals(IrrevAction.delete, tap("@e15", contactPage(row = tall))?.action)
        val elsewhere = el("@x4", "LinearLayout", "回收站 删除", listOf(800, 400, 999, 461), clickable = true)
        assertEquals(IrrevAction.delete, tap("@e15", contactPage(more = arrayOf(elsewhere)))?.action)
    }

    // 直接点装着键的那一行(按编号):照旧按行的名字判(没改)
    @Test fun tappingTheRowContainerIsJudgedAsBefore() {
        assertEquals(IrrevAction.delete, tap("@e38", contactPage())?.action)
    }

    // 购物车一类:数量框旁的「删除」直接点照常拦(没改),页面底部的「删除」照常算
    @Test fun cartRowDeleteNextToAQuantityBoxIsStillADeleteWhenTapped() {
        val qty = el("@q1", "EditText", "2", listOf(700, 420, 800, 462), clickable = true, editable = true)
        val del = el("@q2", "TextView", "删除", listOf(830, 420, 930, 462), clickable = true)
        val s = ScreenSnapshot("p1", "com.example.shop", listOf(
            el("@q0", "TextView", "维达抽纸", listOf(150, 420, 600, 462)), qty, del,
            el("@q3", "Button", "删除", listOf(700, 930, 980, 990), clickable = true),
            el("@q4", "TextView", "完成", listOf(866, 40, 966, 90), clickable = true),
        ), 720, 1600)
        assertEquals(IrrevAction.delete, tap("@q2", s)?.action)
        assertEquals(IrrevAction.delete, tap("@q3", s)?.action)
        assertEquals(IrrevAction.delete, tap("@q4", s)?.action)
    }

    // 同一页上弹出删除确认框:框里的「确定」「删除」照旧拦(清除键还在屏上也一样)
    @Test fun deleteDialogOverThePageIsStillADelete() {
        val prompt = el("@e30", "TextView", "是否删除此日程？", listOf(256, 873, 745, 900))
        val cancel = el("@e31", "Button", "取消", listOf(78, 917, 499, 972), clickable = true)
        val ok = el("@e32", "Button", "确定", listOf(502, 917, 923, 972), clickable = true)
        val del = el("@e33", "Button", "删除", listOf(502, 917, 923, 972), clickable = true)
        assertEquals(IrrevAction.delete, tap("@e32", page(more = arrayOf(prompt, cancel, ok)))?.action)
        assertEquals(IrrevAction.delete, tap("@e33", page(more = arrayOf(prompt, cancel, del)))?.action)
        // 联系人页上的「要删除此联系人吗?」也一样
        val ask = el("@x30", "TextView", "要删除此联系人吗?", listOf(256, 873, 745, 900))
        val ok2 = ok.copy(ref = "@x32"); val del2 = del.copy(ref = "@x33")
        assertEquals(IrrevAction.delete, tap("@x32", contactPage(more = arrayOf(ask, cancel.copy(ref = "@x31"), ok2)))?.action)
        assertEquals(IrrevAction.delete, tap("@x33", contactPage(more = arrayOf(ask, cancel.copy(ref = "@x31"), del2)))?.action)
    }

    // 同屏有应付金额:清除键不算之后按下单拦(原来按删除拦),一样停下来问
    @Test fun withAnAmountOnThePageItIsStillStoppedAsAnOrder() {
        val total = el("@e40", "TextView", "合计 ¥39.90", listOf(100, 600, 600, 640))
        assertEquals(IrrevAction.order, tap("@e3", page(more = arrayOf(total)))?.action)
    }
}
