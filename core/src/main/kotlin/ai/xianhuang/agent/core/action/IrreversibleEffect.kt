package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.ToolStatus
import ai.xianhuang.agent.core.tool.STATUS_RECORD
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ElementContext
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 不可逆点按进写操作账本(F3/E B2,施工图 3.1 第 2 条):复用 [ai.xianhuang.agent.core.gate.IrreversibleDetector] 已有的判定
 * (由 [ConfirmDecision.irreversible] 交来),不改分类、不拦截、不改写,只记一笔「已派发」和它期望的效果:
 * - send:期望会话里出现最近打进普通输入框的那段字(没打过字为 none);
 * - delete:期望点按前目标所在那一行的文字(工具栏、确认框里的删除键旁边没有东西时,是多选页上勾着的那一样)从这个 App 里消失;
 * - order / submit / pay:期望这个 App 里出现订单状态词之一([STATUS_WORDS],只用于核实)。
 * other(认不出种类)不记;只换页的进入结算、选付款方式、「立即购买」入口([PurchaseCommitGuard.entryOnly])也不记。执行入口不依赖主循环一侧的账本类型:期望用线上 JSON 写法,经 [ToolDispatcher.noteIrreversible] 进账。
 *
 * 工具自己给得出更具体的期望时(F3/E B3:web_interact 回车提交时输入框里的字),结果里带上 expect 并标 no_ledger,
 * 这里按它记;不可逆的那一笔只经 [ToolDispatcher.noteIrreversible] 记一次,同一个 callId 不记两条。
 * [classify] 是给工具用的只为记账的判定(拦不拦仍只由执行入口决定),判定只在 core.action 里调用,由 SingleEntryTest 守着。
 */
internal object IrreversibleEffect {
    /** 下单、提交、付款之后屏上会出现的状态词:只用来核实账本里的那一笔,不拦截、不改写回答。 */
    val STATUS_WORDS = listOf("已提交", "提交成功", "下单成功", "订单已提交", "待付款", "待发货", "待收货", "支付成功", "付款成功", "预订成功", "出票成功")

    /** 行里这些字是确认框、按钮本身的说法,不是被删的那一条。 */
    private val PROMPT = Regex("删除|确定|确认|取消|吗|[?？]")
    private const val TEXT_MAX = 60
    /** 列表里的一样东西不会比这更高(0–999);更高的是整页、整块面板的合并描述。 */
    private const val ITEM_MAX_HEIGHT = 250
    /** 比这宽(0–999)的才算列表的一行。 */
    private const val ROW_MIN_WIDTH = 600
    /** 多选页写的勾了几项。 */
    private val PICKED = Regex("""(?:已选[中择]?|选中了?)\s*(\d+)\s*[项个条张]|(\d+)\s+(?:items?\s+)?selected""", RegexOption.IGNORE_CASE)
    /** 「全选」那个勾、多选状态的说法:不是被勾的那一样自己的字。 */
    private val ALL_KEY = Regex("全选|select all", RegexOption.IGNORE_CASE)
    private val PICKING = Regex("选中|选择|多选|全部|全选|selected", RegexOption.IGNORE_CASE)

    /** 算「下过单」的账本条目种类(U-12)。 */
    private val ORDER_KINDS = setOf("order", "submit", "pay")

    /** 账本里的种类(EffectKind 的线上写法);other、没认出为 null。 */
    fun kindOf(hit: Irreversible?): String? = when (hit?.action) {
        IrrevAction.send, IrrevAction.delete, IrrevAction.order, IrrevAction.pay, IrrevAction.submit -> hit.action.name
        IrrevAction.other, null -> null
    }

    /** U-12:这一下算下过单——账本里记下了下单/提交/付款那一笔([kind]),而且页面变了(没变化多半没点上)。 */
    fun placesOrder(kind: String?, exec: ToolExecution): Boolean = kind in ORDER_KINDS && exec.changed != false

    /**
     * 下单标记 `orderPlacedOrHandedOff` 的取值(施工图 3.7,挂 `e.retire_scene_guards`):on 档按账本([placed]);
     * shadow / off 档照旧置 true(执行入口另记 order_flag_shadow 差异)。
     */
    fun orderFlag(tools: ToolDispatcher, placed: Boolean): Boolean = !tools.sceneGuardsRetired() || placed

    /**
     * 一次执行完的动作:打进普通输入框的字先记下(之后点「发送」期望它出现);[hit] 认出了不可逆种类、动作真的派发了,就记一笔。
     * [aimed] / [aimArgs] 是执行前判定用的那一屏和参数;[mark] 是执行前证据账本的位置。返回记下那一笔的种类,没记为 null。
     */
    fun note(
        tools: ToolDispatcher, step: Int, callId: String, tool: String, verb: Verb?, args: JsonObject, hit: Irreversible?,
        aimed: ScreenSnapshot?, aimArgs: JsonObject?, mark: Int, exec: ToolExecution, subject: String?,
        /** 桌面上刚长按的那一样(这一下是桌面上的删除时):对象写它,不取按钮所在那一行的字;核实按位置,见 [ActionExecutor] 里的 launcherGone。 */
        held: ai.xianhuang.agent.core.uistate.LauncherItem.Held? = null,
    ): String? {
        val c = exec.content
        if (verb == Verb.TypeText && c["ok"] == JsonPrimitive(true) && c["secret"] == JsonPrimitive(false))
            (args["text"] as? JsonPrimitive)?.contentOrNull?.let(tools::noteTyped)
        val kind = kindOf(hit) ?: return null
        if (c["ok"] != JsonPrimitive(true) || exec.notDispatched) return null
        // 进入结算、选付款方式、「立即购买」入口只是换页,不会出现「已提交 / 下单成功」:不按下单记(0.7.3.10 N2:
        // 「结算(1)」记成「下单」,事情办对了,结尾仍显示「未确认,建议看一眼」)
        if (kind in ORDER_KINDS && PurchaseCommitGuard.entryOnly(hit!!.matched)) return null
        val place = aimed?.takeIf { it.web == null }?.packageName
        val button = subject ?: hit!!.matched.ifBlank { tool }
        val declared = declaredExpect(exec)?.takeIf { (it["type"] as? JsonPrimitive)?.contentOrNull.let { t -> t != null && t != "none" } }
        // GD-2:搜索框/地址栏/焦点不明回车不记入 send 账本(拦截照旧,仅明确会话输入框回车记 send)
        if (kind == "send" && (verb == Verb.TypeText || verb == Verb.PressKey) && declared == null &&
            !IrreversibleDetector.isExplicitChatEnter(aimArgs ?: args, aimed, hit!!)) return null
        val (expect, target) = when {
            declared != null -> declared to ((declared["text"] as? JsonPrimitive)?.contentOrNull?.let { "「$it」" } ?: button)
            kind == "send" -> tools.takeTyped()?.take(TEXT_MAX)?.let { present(it, place) to "「$it」" } ?: (NONE to button)
            kind == "delete" && held?.label != null -> NONE to held.label!!
            // 桌面上的删除、却不知道刚长按的是哪一样:按钮那一行的字不是被删的东西(菜单、确认框后面是整页图标,
            // 复验4 honor_c4b_1 取到整页的合并描述,还按「这串字不见了」记成了已确认),不取,这一笔留作没能确认
            kind == "delete" && aimed?.launcher == true -> NONE to button
            kind == "delete" -> rowText(verb, aimArgs, aimed)?.let { absent(it, place) to it }
                ?: picked(aimed)?.let { (text, n) -> absent(text, place) to if (n > 1) "$text 等 $n 项" else text } ?: (NONE to button)
            else -> anyOf(STATUS_WORDS, place) to button
        }
        return tools.noteIrreversible(step, callId, tool, kind, target, expect, mark, exec)
    }

    /** 工具在结果里写的账本期望:on 档在给模型的结果里,影子档被分发器挪进运行记录的 f3 段。 */
    private fun declaredExpect(exec: ToolExecution): JsonObject? =
        exec.content[ToolStatus.EXPECT] as? JsonObject
            ?: ((exec.record[STATUS_RECORD] as? JsonObject)?.get(ToolStatus.EXPECT) as? JsonObject)

    /** 这一下([args] 打到 [target])命中的不可逆判定;不需要判或没命中为 null。[peek] 只在需要判时才调用(F3/E B3)。 */
    suspend fun classify(
        target: GateTarget?,
        args: JsonObject,
        snapshot: ScreenSnapshot?,
        peek: suspend () -> ScreenSnapshot?,
    ): Pair<Irreversible, ScreenSnapshot?>? {
        if (!IrreversibleDetector.needsCheck(target, args)) return null
        val fresh = runCatching { peek() }.getOrNull()
        val hit = runCatching { IrreversibleDetector.classify(target, args, snapshot, fresh) }.getOrNull() ?: return null
        return hit to (fresh ?: snapshot)
    }

    private val NONE = buildJsonObject { put("type", "none") }
    internal fun present(text: String, place: String?) = buildJsonObject { put("type", "present"); put("text", text); place?.let { put("place", it) } }
    internal fun absent(text: String, place: String?) = buildJsonObject { put("type", "absent"); put("text", text); place?.let { put("place", it) } }
    internal fun anyOf(texts: List<String>, place: String?) = buildJsonObject {
        put("type", "any_of"); put("texts", JsonArray(texts.map(::JsonPrimitive))); place?.let { put("place", it) }
    }

    /**
     * 点按前目标所在那一行里最长的一段字(不含按钮本身和确认框的说法);取不到为 null。
     * 并排的别的按键(工具栏、确认框底栏:能点、和按下的键差不多宽)不是被删的东西,包着它们的整块、高过 [ITEM_MAX_HEIGHT] 的整块也不是
     * (工具栏一收起就记成已确认)。
     */
    internal fun rowText(verb: Verb?, args: JsonObject?, s: ScreenSnapshot?): String? {
        if (s == null || args == null) return null
        val e = ClassifiedRisk.target(verb, args, s) ?: return null
        val row = ElementContext.row(e, s)
        // 按下的可能是键里的字:键有多宽看包着它的那个能点的
        val key = (row + e).filter { it.clickable && holds(it, e) }.minByOrNull(::width) ?: e
        val others = row.filter { it.clickable && !holds(it, e) && !holds(key, it) && width(it) <= width(key) * 2 }
        return longest(row.filter { o -> others.none { holds(it, o) || holds(o, it) } })
    }

    /**
     * 多选页上勾着的那一样和一共勾了几样:页上写着勾了几项(「已选择 1 项」「已选中 12 个」)、数目不少于屏上看得到的勾,才认;
     * 没写数目的勾可能是页上别的开关,不认。取勾那一行里只出现一次的字(每行都有的日期、拖动把手认不出是哪一样)。
     */
    internal fun picked(s: ScreenSnapshot?): Pair<String, Int>? {
        if (s == null) return null
        val n = s.elements.firstNotNullOfOrNull { e -> PICKED.find(e.name)?.let { m -> m.groupValues.drop(1).firstOrNull(String::isNotEmpty)?.toIntOrNull() } } ?: return null
        // 有勾选框的看勾选框;没有的(小米笔记)看选中着的那一整行
        val marks = s.elements.filter { UiStates.CHECKED in it.states && !ALL_KEY.containsMatchIn(it.name) }
            .ifEmpty { s.elements.filter { UiStates.SELECTED in it.states && it.clickable && width(it) >= ROW_MIN_WIDTH } }
        if (marks.isEmpty() || marks.size > n) return null
        val once = s.elements.groupingBy { it.name.trim() }.eachCount()
        return marks.firstNotNullOfOrNull { m ->
            longest((ElementContext.row(m, s) + m).filter { o ->
                once[o.name.trim()] == 1 && !o.role.equals("button", ignoreCase = true) && !PICKING.containsMatchIn(o.name)
            })
        }?.let { it to n }
    }

    private fun longest(row: List<UiElement>): String? = row
        .filter { it.bounds[3] - it.bounds[1] <= ITEM_MAX_HEIGHT }.map { it.name.trim() }
        .filter { it.length >= 2 && !PROMPT.containsMatchIn(it) }
        .maxByOrNull { it.length }?.take(TEXT_MAX)

    private fun width(e: UiElement) = if (e.bounds.size == 4) e.bounds[2] - e.bounds[0] else 0

    /** [a] 整个包着 [b]。 */
    private fun holds(a: UiElement, b: UiElement) = a.bounds.size == 4 && b.bounds.size == 4 &&
        a.bounds[0] <= b.bounds[0] && a.bounds[1] <= b.bounds[1] && a.bounds[2] >= b.bounds[2] && a.bounds[3] >= b.bounds[3]
}
