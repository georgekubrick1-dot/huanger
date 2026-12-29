package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.VisibleTextLine
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 点下去真正落在哪段字上(0.7.3.10 P1,ADR 0075)。付款、购买一类判定要认的是「点的到底是什么」,
 * 不能只看落点元素的名字:自绘界面(淘宝规格面板)没有无障碍文字,落点元素是整屏的 FrameLayout、名字是空串,
 * 按钮上的「免密支付 ¥6.8」只在屏上文字(OCR)里。以前判定拿空串当按钮名,认成普通下单,没出付款卡就点了。
 *
 * 落点元素自己有名字、又不是大块容器时为 null(照旧按它的名字判,行为不变)。否则按落点取:
 * 1. 树里盖住落点、有名字的最小元素(容器里的文字节点);
 * 2. 落点处的屏上文字(OCR 行,见 [AskFirst.ocrAt]);
 * 都没有为 null,调用方再退到不可逆判定命中的字、模型给的目标。
 *
 * 落点:按坐标点的用 x / y(多点手势取单指点按的点),按编号点的用元素中心;都是 0–999 网格,和 OCR 行同一单位。
 */
object Landing {
    /** 大块容器:面积超过整屏的四分之一(按钮、列表行都远小于它),名字多是页面标题、不是落点上的字。 */
    private const val CONTAINER_AREA = 999L * 999L / 4

    /** [e] 没名字,或是大块容器。 */
    fun blank(e: UiElement?): Boolean = e == null || e.name.isBlank() || container(e)

    private fun container(e: UiElement): Boolean = e.bounds.size == 4 && area(e) >= CONTAINER_AREA

    private fun area(e: UiElement): Long = (e.bounds[2] - e.bounds[0]).toLong() * (e.bounds[3] - e.bounds[1])

    /** 这一下的落点(0–999);看不出为 null。 */
    fun point(verb: Verb?, args: JsonObject, target: UiElement?): Pair<Int, Int>? {
        if (verb == Verb.PhoneGesture || verb == Verb.PhoneDrag) return ai.xianhuang.agent.core.gate.IrreversibleDetector.gestureTapPoint(args)
        fun num(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt()
        val x = num("x"); val y = num("y")
        if (x != null && y != null) return x to y
        val mx = target?.midX ?: return null
        val my = target.midY ?: return null
        return mx to my
    }

    /** 落点上的字(见类说明);[target] 自己的名字就能说明点的是什么时为 null。 */
    fun text(target: UiElement?, screen: ScreenSnapshot?, point: Pair<Int, Int>?, ocr: List<VisibleTextLine>): String? {
        if (!blank(target)) return null
        val (x, y) = point ?: return null
        val inTree = screen?.elements.orEmpty()
            .filter { it !== target && it.name.isNotBlank() && !it.editable && !container(it) && it.bounds.size == 4 &&
                x in it.bounds[0]..it.bounds[2] && y in it.bounds[1]..it.bounds[3] }
            .minByOrNull(::area)?.name?.trim()
        if (!inTree.isNullOrEmpty()) return inTree
        return AskFirst.ocrAt(ocr, x, y)?.text?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * 被点的这个按钮自己的那几段字(去掉空白、繁体折成简体;0.7.3.11 真机,ADR 0079):[label] 是判定用的按钮字([Landing.label]),
     * 再加上树里盖住落点、名字里含着这段字的节点(大块容器除外)。
     * 一个按钮在树里常常不止一个节点:淘宝确认订单页的「立即支付」是一个没名字的可点节点,旁边并排着不可点的
     * 「立即支付¥12.8按钮」(整条底栏的描述)、「立即支付」、「¥12.8」。只拿落点上那一段字去比,整条底栏的描述就漏了。
     * 名字里不含按钮字的(盖住落点的面板标题「收银台」之类)不算按钮自己的。
     */
    fun own(target: UiElement?, screen: ScreenSnapshot?, point: Pair<Int, Int>?, label: String): Set<String> {
        val own = norm(label)
        if (own.isEmpty()) return emptySet()
        val (x, y) = point ?: return setOf(own)
        return screen?.elements.orEmpty()
            .filter { !container(it) && it.bounds.size == 4 && x in it.bounds[0]..it.bounds[2] && y in it.bounds[1]..it.bounds[3] }
            .map { norm(it.name) }.filterTo(mutableSetOf(own)) { own in it }
    }

    private fun norm(text: String) = ai.xianhuang.agent.core.uistate.Hant.fold(text).filterNot(Char::isWhitespace)

    /** 判定用的按钮字:落点上的字([text] 的结果)优先,没有时用元素自己的名字(可能是空串)。 */
    fun label(target: UiElement?, landed: String?): String = landed ?: target?.name.orEmpty()
}
