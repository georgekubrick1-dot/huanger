package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.rules.EffectRules
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.uistate.ActionTarget
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 电话先问(0.7.2.12 电话选 A):点拨出键(拨打、呼叫、语音 / 视频通话、拨号盘拨出键),而用户这次没明说要打电话,先弹卡问。
 * - 拨出键按 [IrreversibleDetector.isCall] 认(和不可逆判定里电话那一支同一套口径);电话 / 联系人 App 里点一下就拨的那一行
 *   (搜索联想、通话记录、联系人详情的号码行,见 [DialRow])也算(0.7.3.5 N-1);
 * - 「明说」按 [UserAsked.explicitlyAsked] 的 [UserAsked.Kind.call](「给妈妈打个电话」);否定说法(「别打电话」)不算;
 * - 「发送」不在此列,照旧不问;
 * - 开关 [EffectRules.CALL_UNASKED],默认 on;shadow 只计数不问,off 不问。
 * 纯判定,不碰屏幕。
 */
object CallAsk {
    const val CATEGORY = "call:"

    fun hit(
        aim: ActionTarget, aimed: ScreenSnapshot?, fresh: ScreenSnapshot?,
        targets: List<Pair<ScreenSnapshot, UiElement>>, said: List<String>?,
    ): AskFirst.Hit? {
        val (subject, screen) = pressed(aim, aimed, fresh, targets)
            ?: DialRow.pressed(aim, aimed, fresh, targets)?.let { it.subject to it.screen } ?: return null
        val unasked = !UserAsked.explicitlyAsked(UserAsked.Kind.call, said)
        if (!Rules.fires(EffectRules.CALL_UNASKED, unasked)) return null
        val pkg = screen?.packageName
        return AskFirst.Hit(AskFirst.Kind.Call, CATEGORY + pkg.orEmpty(), subject, app = pkg)
    }

    /**
     * 点的是拨出键:返回 (按钮上的字, 那一屏);不是为 null。落点有元素时只看元素,认不出时看落点 OCR 和模型给的字。
     * 电话 / 联系人 App 里点的是一块不带字的容器、一行里的字时,也看真正接住这一下的那块([DialRow.receiver]):
     * 「收起拨号盘 拨打 退格」那一条的正中就是「拨打」。
     */
    internal fun pressed(
        aim: ActionTarget, aimed: ScreenSnapshot?, fresh: ScreenSnapshot?, targets: List<Pair<ScreenSnapshot, UiElement>>,
    ): Pair<String, ScreenSnapshot?>? {
        if (targets.isNotEmpty()) return targets.firstNotNullOfOrNull { (s, e) ->
            if (e.editable) return@firstNotNullOfOrNull null
            val under = if (DialRow.inDialer(s)) DialRow.receiver(s, e) else e
            listOf(e, under).firstOrNull { !it.editable && IrreversibleDetector.isCall(it.name, it.resourceId) }?.let { k -> k.name.trim().ifEmpty { CALL_LABEL } to s }
        }
        fun num(k: String) = (aim.args[k] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()
        val x = num("x"); val y = num("y")
        val under = if (x != null && y != null) AskFirst.ocrAt(aim.visibleText, x, y)?.text else null
        val said = listOf(aim.seen, under) + listOf("target", "text", "seen").map { (aim.args[it] as? JsonPrimitive)?.contentOrNull }
        val name = said.filterNotNull().firstOrNull { IrreversibleDetector.isCall(it) } ?: return null
        return name.trim() to (fresh ?: aimed)
    }

    /** 在拨号一类页面上按会拨出的键(回车、通话键):用户没明说要打电话时先问;不是拨号页面为 null。 */
    fun key(screen: ScreenSnapshot?, said: List<String>?): AskFirst.Hit? {
        if (!CallNumbers.dialerLike(screen)) return null
        val unasked = !UserAsked.explicitlyAsked(UserAsked.Kind.call, said)
        if (!Rules.fires(EffectRules.CALL_UNASKED, unasked)) return null
        val pkg = screen?.packageName
        return AskFirst.Hit(AskFirst.Kind.Call, CATEGORY + pkg.orEmpty(), CALL_LABEL, app = pkg)
    }

    /**
     * 系统命令直接拨号(tel:、CALL 意图、注入通话键):不论用户说没说,都先问(命令绕开了屏幕,号码、卡的检查都看不到)。
     * 不是拨号命令为 null。
     */
    fun command(command: String): AskFirst.Hit? {
        if (!CallNumbers.dialCommand(command)) return null
        val number = CallNumbers.commandNumber(command)
        return AskFirst.Hit(AskFirst.Kind.Call, CATEGORY + "command:" + (number ?: "?"), number?.let { "拨打 $it" } ?: CALL_LABEL)
    }

    private const val CALL_LABEL = "拨打电话"
}
