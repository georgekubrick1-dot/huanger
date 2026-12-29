package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import ai.xianhuang.agent.core.tool.Verb

/**
 * 一个动作的风险。[hit] 是不可逆判定的结果(不用判或没命中为 null);[screen] 是判定所依据的那一屏,用到时才读。
 * 工具自己声明风险之后换掉实现即可,判定和审批不用改。
 */
fun interface RiskJudge {
    fun assess(verb: Verb?, hit: Irreversible?, screen: () -> ScreenSnapshot?): Risk
}

/** 按现有的不可逆判定和读屏信号分级;花不花钱按动作类别和屏上的金额认,不按 App。 */
object ClassifiedRisk : RiskJudge {
    /** 改界面上东西的动作;其余写操作(返回、滑动、打开 App、打开网址)只是在界面间移动。 */
    private val CHANGE_VERBS = setOf(Verb.Tap, Verb.TypeText, Verb.ClearText, Verb.PressKey, Verb.Upload, Verb.Interact, Verb.PhoneGesture, Verb.PhoneDrag)

    /** 这个动作会改界面上的东西(不只是在界面间移动);不可逆、对外的动作也都是这几种动作做出来的。 */
    fun changesState(verb: Verb?): Boolean = verb in CHANGE_VERBS

    override fun assess(verb: Verb?, hit: Irreversible?, screen: () -> ScreenSnapshot?): Risk {
        val level = when (hit?.action) {
            null -> if (verb in CHANGE_VERBS) ActionRisk.Change else ActionRisk.Read
            IrrevAction.send, IrrevAction.submit -> ActionRisk.External
            IrrevAction.pay, IrrevAction.order, IrrevAction.delete -> ActionRisk.Irreversible
            IrrevAction.other -> ActionRisk.Unknown
        }
        if (hit == null) return Risk(level)
        // 金额是页面内容,不等于这一步要花钱。明确付款/下单始终拦;其余动作要有合计或付款面板等应付上下文。
        val payment = when (hit.action) {
            IrrevAction.pay, IrrevAction.order -> true
            IrrevAction.delete -> IrreversibleDetector.isCancelHit(hit) || IrreversibleDetector.isRevokeServiceHit(hit) || screen()?.let(IrreversibleDetector::hasPayableAmount) == true
            IrrevAction.send -> false
            else -> screen()?.let(IrreversibleDetector::hasPayableAmount) == true
        }
        return Risk(level, payment)
    }

    /** 动作落在哪个元素上:带编号的按编号找,打字落在有焦点的输入框,坐标点击取包含该点的最小元素。 */
    fun target(verb: Verb?, args: JsonObject, s: ScreenSnapshot): UiElement? {
        fun str(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull
        str("ref")?.let { ref -> return s.elements.firstOrNull { it.ref == ref } }
        if (verb == Verb.TypeText || verb == Verb.ClearText) return s.elements.firstOrNull { it.focused && it.editable }
        if (verb == Verb.PhoneGesture || verb == Verb.PhoneDrag) {
            val (gx, gy) = IrreversibleDetector.gestureTapPoint(args) ?: return null
            return hitAt(gx.toDouble(), gy.toDouble(), s)
        }
        val x = str("x")?.toDoubleOrNull() ?: return null
        val y = str("y")?.toDoubleOrNull() ?: return null
        return hitAt(x, y, s)
    }

    /** 坐标落点选包含该点的最小元素;命中固定底栏槽位时过滤掉排在底栏前面、被底栏压住的底层列表项(GD-3)。 */
    private fun hitAt(x: Double, y: Double, s: ScreenSnapshot): UiElement? {
        val indexed = s.elements.withIndex().filter { (_, e) ->
            e.bounds.size == 4 && x >= e.bounds[0] && x <= e.bounds[2] && y >= e.bounds[1] && y <= e.bounds[3]
        }
        if (indexed.isEmpty()) return null
        val navIdx = indexed.filter { UserAsked.isBottomNavSlot(it.value, s) }.maxOfOrNull { it.index }
        val pool = if (navIdx != null) indexed.filter { it.index >= navIdx } else indexed
        return pool.minByOrNull { (_, e) -> (e.bounds[2] - e.bounds[0]).toLong() * (e.bounds[3] - e.bounds[1]) }?.value
    }
}
