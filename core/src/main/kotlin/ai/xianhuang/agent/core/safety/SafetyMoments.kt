package ai.xianhuang.agent.core.safety

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.uistate.Hant

/**
 * 「更放心」(0.7.0.1):任务里真的被代码拦下的那几下,按运行事件认出来,不靠模型自述。
 *
 * - [Kind.Payment]:到了付款身份验证页 / 免密、先用后付这一下,执行入口没派发(工具结果 `payment_auth_required`,见 `ActionExecutor.paymentAuth`)。
 * - [Kind.Irreversible]:不可逆操作(删除、发送、下单……)没有用户这一次的同意,执行入口没派发([RunEvent.Confirmation] 的 required / mismatch)。
 * - [Kind.Claim]:副屏加速拒点「领取、开通」类按钮。那一边(feat/0700-page-rules)接上时发一条 [RunEvent.State],名字是 [CLAIM_REFUSED];
 *   这里只留接口,不依赖它。
 *
 * [Tally] 一边收事件一边数:对话里的轻提示每个任务最多 [MAX_NOTES] 条,结束时的小结只汇总数到了的。
 * 确认卡那一路(删除、花钱、取消订单、发送、提交)的提示「…晃儿先停下，等你同意」和小结「N 次…前先问你」,
 * 都只认确认卡真的给用户看了([askedOf]),N 是卡的张数;执行入口拦下而没出卡的不留提示、不计数。
 * 0.7.3.4 真机:hn-D10 / D12 只出过 2 张卡,小结写「6 次删除前先问你」(同一张卡前后常拦好几下);
 * F-05 日历里点「完成」被误判拦了 3 下、一张卡没出、也没有任何删除,结果页却留着「删除后找不回来…等你同意」和「3 次删除前先问你」。
 * 安全中心「最近 30 天」数的仍是拦下的次数([count])。
 *
 * 0.7.1:[Kind.Irreversible] 再按动作类型细分([Act]:付款下单 / 取消订单 / 删除 / 发送 / 提交),
 * 取消、删除的提示和小结不再说「花钱」。对话记录里存 [Moment.wire](如 `irreversible_cancel`);
 * 旧记录里只有 `irreversible` 的按不分类型的说法显示。
 */
object SafetyMoments {
    enum class Kind {
        Payment, Irreversible, Claim;

        /** 存进对话记录([ai.xianhuang.agent.core.agent.Turn.safetyNotes] / [ai.xianhuang.agent.core.agent.Turn.safetyCounts])用的名字。 */
        val wire: String get() = name.lowercase()

        companion object {
            fun of(wire: String?): Kind? = entries.firstOrNull { it.wire == wire }
        }
    }

    /** 不可逆操作先停下时这一步是哪类动作;文案按它说(取消、删除不说「花钱」)。 */
    enum class Act {
        Pay, Cancel, Delete, Send, Submit,
        /** 电话先问卡(0.7.2.12 电话选 A):用户没明说要打电话时点拨出键,先停下问。 */
        Call;

        val wire: String get() = name.lowercase()

        companion object {
            fun of(wire: String?): Act? = entries.firstOrNull { it.wire == wire }
        }
    }

    /**
     * 一件安全时刻:种类 + (不可逆时)动作类型。[act] 为 null:付款交给你、领券,或认不出类型的不可逆操作(和旧记录一样)。
     */
    data class Moment(val kind: Kind, val act: Act? = null) {
        /** 存进对话记录的名字:`payment`、`claim`、`irreversible`、`irreversible_cancel`……。 */
        val wire: String get() = if (act == null) kind.wire else "${kind.wire}_${act.wire}"

        companion object {
            fun of(wire: String?): Moment? {
                wire ?: return null
                Kind.of(wire)?.let { return Moment(it) }
                val kind = Kind.of(wire.substringBefore('_')) ?: return null
                if (kind != Kind.Irreversible) return null
                val act = Act.of(wire.substringAfter('_')) ?: return null
                return Moment(kind, act)
            }
        }
    }

    /** 取消一类的说法(确认卡、申报内容里);和付款连在一个按钮上的(「取消订单并支付」)仍算付款。 */
    private val CANCEL = Regex("取消|撤销|退单|(?i)cancel")
    private val COMBINED_PAY = Regex("[并再后](重新)?(支付|付款|下单|购买)|(?i)and\\s*(pay|re-?order)")

    /**
     * 这次先停下的是哪类动作:[action] 是不可逆判定的种类名(pay / order / delete / send / submit / other),
     * [texts] 是命中的按钮名和申报的对象、内容。认不出为 null(按不分类型的说法显示)。
     */
    fun actOf(action: String?, vararg texts: String?): Act? {
        val words = texts.filterNotNull().map { Hant.fold(it) }
        // 「取消订单并支付 / 并重新下单」仍是花钱的那一步,不算取消
        val cancel = words.none { COMBINED_PAY.containsMatchIn(it) } &&
            words.any { IrreversibleDetector.cancelOrder(it) || CANCEL.containsMatchIn(it) }
        return when (action) {
            "pay" -> Act.Pay
            "order" -> if (cancel) Act.Cancel else Act.Pay
            "delete" -> if (cancel) Act.Cancel else Act.Delete
            "send" -> Act.Send
            "submit" -> if (cancel) Act.Cancel else Act.Submit
            "other" -> if (cancel) Act.Cancel else null
            else -> null
        }
    }

    /** 副屏加速拒点领取 / 开通类按钮时发的 [RunEvent.State] 名字(detail 随意,写按钮名即可)。 */
    const val CLAIM_REFUSED = "safety_claim_refused"

    /** 执行入口付款身份验证保护的错误码(和 `Refusals.PAYMENT_AUTH` 同一个,单测核对)。 */
    const val PAYMENT_AUTH = "payment_auth_required"

    /** 一个任务里对话中最多留几条安全时刻提示。 */
    const val MAX_NOTES = 2

    /** 这条事件是不是一次真的拦下;不是为 null。 */
    fun of(e: RunEvent): Kind? = when (e) {
        is RunEvent.ToolResult -> if (e.resultJson.contains("\"error\":\"$PAYMENT_AUTH\"")) Kind.Payment else null
        is RunEvent.Confirmation -> if (e.decision == "required" || e.decision == "mismatch") Kind.Irreversible else null
        is RunEvent.State -> if (e.name == CLAIM_REFUSED) Kind.Claim else if (callAsked(e)) Kind.Irreversible else null
        else -> null
    }

    /** 电话先问卡问过一次(允许、不允许、没答、问不到人都算;本任务已同意过的不算):先问关卡的 `ask_first` 事件,类别以 `call:` 开头。 */
    private fun callAsked(e: RunEvent.State): Boolean =
        e.name == ASK_FIRST && e.detail.startsWith(CALL_CATEGORY) && !e.detail.endsWith(" agreed_this_run")

    private const val ASK_FIRST = "ask_first"
    private const val CALL_CATEGORY = "call:"

    /**
     * 这条事件是不是给用户看了一张确认卡:卡出现时发的那条还没有决定的 [RunEvent.Confirmation](`UserExchange.confirm`,
     * 每张卡正好一条;沿用上次同意、问不到人直接按不同意的那几种都带着决定,不算)。是的话返回它算哪一件(带动作类型)。
     */
    fun askedOf(e: RunEvent): Moment? =
        (e as? RunEvent.Confirmation)?.takeIf { it.decision == null }?.let { Moment(Kind.Irreversible, actOf(it.action, it.target, it.content)) }

    /** 这条事件是哪一件安全时刻(不可逆时带动作类型);不是拦下为 null。 */
    fun momentOf(e: RunEvent): Moment? {
        val kind = of(e) ?: return null
        val act = when {
            kind != Kind.Irreversible -> null
            e is RunEvent.Confirmation -> actOf(e.action, e.target, e.content)
            e is RunEvent.State -> Act.Call
            else -> null
        }
        return Moment(kind, act)
    }

    /** 小结和提示的先后:按 [Kind],同一种里不分类型的在前,再按 [Act]。 */
    private val ORDER: Comparator<Moment> = compareBy<Moment>({ it.kind.ordinal }, { it.act?.ordinal ?: -1 })

    /** 一个任务的计数。线程安全。 */
    class Tally {
        private val counts = LinkedHashMap<Moment, Int>()
        private var notes = 0

        /** 记下一件;返回这一件要不要在对话里留一行提示(每种第一次,且本任务一共不超过 [MAX_NOTES] 条)。 */
        fun add(kind: Kind): Boolean = add(Moment(kind))

        /** 同上,带动作类型:同一种里类型不同(先取消、后删除)各算第一次。 */
        @Synchronized fun add(moment: Moment): Boolean {
            val first = (counts[moment] ?: 0) == 0
            counts[moment] = (counts[moment] ?: 0) + 1
            if (!first || notes >= MAX_NOTES) return false
            notes++
            return true
        }

        /**
         * 按事件记;不算数的事件为 null,否则是(哪一件, 要不要留提示),同 [add]。
         * 确认卡那一路只认卡真的给用户看了(见 [askedOf]):一张卡数一次、这一类第一次出卡时留提示;
         * 执行入口拦下(required / mismatch)而没出卡的不留提示、不计数,用户没被问过就不说「先问你」。
         * 别的(付款交给你、没点领取、电话先问)照旧拦一下数一次。
         */
        fun see(e: RunEvent): Pair<Moment, Boolean>? =
            (if (e is RunEvent.Confirmation) askedOf(e) else momentOf(e))?.let { it to add(it) }

        /** 这一种一共几次(不分类型)。 */
        @Synchronized fun count(kind: Kind): Int = counts.entries.sumOf { (m, n) -> if (m.kind == kind) n else 0 }

        /** 本次数到的(只含大于 0 的,按 [Kind]、[Act] 顺序);一件没有为空,小结就不出现。 */
        @Synchronized fun summary(): List<Pair<Moment, Int>> = counts.entries.filter { it.value > 0 }.map { it.key to it.value }.sortedWith(compareBy(ORDER) { it.first })

        /** 存进对话记录的计数(名字 → 次数),只含大于 0 的。 */
        fun wireCounts(): Map<String, Int> = summary().associate { (m, n) -> m.wire to n }
    }

    /** 从存下的计数还原小结(按 [Kind]、[Act] 顺序,只含认得的、大于 0 的);空就不出现。 */
    fun summaryOf(counts: Map<String, Int>): List<Pair<Moment, Int>> =
        counts.mapNotNull { (w, n) -> Moment.of(w)?.takeIf { n > 0 }?.let { it to n } }
            .groupBy({ it.first }, { it.second }).map { (m, ns) -> m to ns.sum() }
            .sortedWith(compareBy(ORDER) { it.first })

    /** 从一次运行的全部事件里数(安全中心「最近 30 天」的证据用),只数 [sinceMs] 之后的。 */
    fun count(events: Sequence<RunEvent>, sinceMs: Long = 0L): Map<Kind, Int> {
        val out = HashMap<Kind, Int>()
        for (e in events) if (e.atMs >= sinceMs) of(e)?.let { out[it] = (out[it] ?: 0) + 1 }
        return out
    }
}
