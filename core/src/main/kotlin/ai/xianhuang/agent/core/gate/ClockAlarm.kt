package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.agent.ClockScreenSteps
import ai.xianhuang.agent.core.uistate.ScreenSnapshot

/**
 * 系统时钟 App 里「这一屏对着的是哪一个闹钟」(0.7.2.2 荣耀回归 P1-1:删一个闹钟,卡上对象写成「闹钟列表 / 编辑闹钟页面」,
 * 同意后点编辑页底部的「删除闹钟」对不上、又弹一张)。只认得出单个闹钟的页面:编辑页(闹钟名在输入框里),
 * 屏上同时列着几个闹钟时刻的(闹钟列表)认不出,返回空,照旧按卡上对象核对。
 */
internal object ClockAlarm {
    fun isClock(pkg: String?): Boolean = ClockScreenSteps.isClock(pkg)

    /** 屏上列出的闹钟时刻(「07:30」「09:00 交电费 | 只响一次」这类以时刻开头的不可编辑文字)。 */
    fun listedTimes(s: ScreenSnapshot): List<String> =
        s.elements.filter { !it.editable && !it.hint }.mapNotNull { TIME_ROW.find(it.name.trim())?.let { m -> norm(m.groupValues[1]) } }

    /**
     * 这一屏是单个闹钟的编辑页时它的名字(闹钟名输入框里的字,不含提示语);列表页(屏上列着闹钟时刻)、
     * 没起名的闹钟、不是时钟 App 都为 null。
     */
    fun editingLabel(s: ScreenSnapshot?): String? {
        if (s == null || !isClock(s.packageName) || listedTimes(s).isNotEmpty()) return null
        return s.elements.filter { it.editable && !it.hint && !it.secret }
            .map { it.name.trim() }.filter { it.length >= 2 && !TIME_ROW.containsMatchIn(it) }.distinct().singleOrNull()
    }

    /**
     * 编辑页时间轮盘上选中的时刻(荣耀 / 华为「已选中，09」「已选中，00」,按横向先时后分);读不出为 null。
     */
    fun editingTime(s: ScreenSnapshot?): String? {
        if (s == null) return null
        val picked = s.elements.mapNotNull { e -> PICKED.find(e.name.trim())?.let { e.centerX to it.groupValues[1].toInt() } }
            .sortedBy { it.first }.map { it.second }
        if (picked.size != 2 || picked[0] !in 0..23 || picked[1] !in 0..59) return null
        return "%02d:%02d".format(picked[0], picked[1])
    }

    /** 文字里写到的时刻(「09:00」「9:00」),规范成「09:00」。 */
    fun timesIn(text: String): Set<String> = ANY_TIME.findAll(text).mapNotNull { m ->
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
        if (h in 0..23 && mi in 0..59) "%02d:%02d".format(h, mi) else null
    }.toSet()

    /** 删除闹钟的按钮或时钟自己的确认按钮(「删除闹钟」「删除」「确定」)。 */
    fun deleteButton(matched: String): Boolean = CONFIRM_ONLY.matches(norm(matched))

    /** 屏上有「是否删除此闹钟?」一类的确认问句。 */
    fun confirmPrompt(s: ScreenSnapshot): Boolean = s.elements.any { CONFIRM_PROMPT.containsMatchIn(it.name) }

    fun norm(t: String) = t.filterNot { it.isWhitespace() }.replace('：', ':').lowercase()

    /** 确认弹窗上只写动作、不带对象的按钮。 */
    val CONFIRM_ONLY = Regex("(?:确认|确定)?删除|确定|确认|删除闹钟|是")
    /** 确认弹窗的问句:「是否删除此闹钟?」「确定要删除吗」。 */
    val CONFIRM_PROMPT = Regex("是否|确定要|确认要|删除此|删除该|删除这|吗[？?]")
    private val TIME_ROW = Regex("^(\\d{1,2}[:：]\\d{2})(?!\\d)")
    private val ANY_TIME = Regex("(?<!\\d)(\\d{1,2})[:：](\\d{2})(?!\\d)")
    private val PICKED = Regex("^已选中[，,]\\s*(\\d{1,2})$")
}
