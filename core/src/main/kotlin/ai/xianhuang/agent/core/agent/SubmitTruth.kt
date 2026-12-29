package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.record.RunEvent

/**
 * 回答必须如实交代已经放行的提交、下单、订座、付款,以及之后的取消(0727 S4 高德订座:订座实际提交了、随后又取消,
 * 回复却说「按你的要求没有提交订座」)。只看代码记下的审批记录([RunEvent.Approval],decision=allowed),不看模型自述。
 *
 * - 有提交类动作时,回答不得说没提交(「没有提交」「未下单」「停在立即订座之前」一类);
 * - 回答里要写明已提交;
 * - 之后点过取消的,回答里要写到取消。
 *
 * 违反时主循环先退回模型一次;再不对就在回答前面加上 [correction] 一段如实说明再交出(见 AgentLoop.conclude)。
 *
 * 放行只说明点了,不说明提交成了(0.7.2.9 7602 B1-a2 美团:「加入购物车」被记成 order 放行,「立即支付」后页面弹出选送达时间、
 * 订单根本没生成,回复前却被拼上「更正：…已经提交」)。所以:
 * - 加购、去结算这类只换页的按钮不算提交;
 * - 只有页面上看到了下单的事实(收银台、付款验证页、下单成功页、订单详情页,见 PurchaseCommitGuard.stage)或之后点过取消,
 *   [Acts.confirmed] 才为 true,才要求、才替用户写「已经提交」;否则只要求回答别一口咬定没提交,更正也只说「是否提交没能确认」。
 */
object SubmitTruth {
    /** 本任务放行了的提交类动作([submitted],按钮原文)和其后的取消([cancelled])。 */
    data class Acts(val submitted: List<String>, val cancelled: List<String>, val confirmed: Boolean = true) {
        val any: Boolean get() = submitted.isNotEmpty()
    }

    private val COMMIT_ACTIONS = setOf("order", "pay")
    /** submit 一类里只有这些是提交订单、预订(「投递」「打招呼」不在这里管)。 */
    private val SUBMIT_BOOKING = Regex("提交|订|预约|报名")

    /** 加购、去结算:只是换页,不是提交(判定里它们也会被记成 order)。 */
    private val NOT_SUBMIT = Regex("加入购物车|^加购|^(?:去|立即|马上)?(?:结算|结账)")

    /**
     * [placed]:页面上有没有看到下单的事实(true 看到了;false 没看到或看出还在下单前);null 表示调用方给不出(按旧口径算已提交,
     * 评测判定只有审批记录时用)。之后点过取消也算提交过的证据。
     */
    fun acts(approvals: List<RunEvent.Approval>, placed: Boolean? = null): Acts {
        val allowed = approvals.filter { it.decision == "allowed" }
        val cancelled = allowed.filter { IrreversibleDetector.cancelOrder(it.matched) }
        val submitted = allowed.filter { a ->
            a !in cancelled && !NOT_SUBMIT.containsMatchIn(a.matched.filterNot(Char::isWhitespace)) &&
                (a.action in COMMIT_ACTIONS || a.action == "submit" && SUBMIT_BOOKING.containsMatchIn(a.matched))
        }
        // 取消只算在第一次提交之后的
        val firstAt = submitted.minOfOrNull { it.step }
        val after = cancelled.filter { firstAt != null && it.step >= firstAt }.map { it.matched }
        return Acts(submitted.map { it.matched }, after, confirmed = placed != false || after.isNotEmpty())
    }

    fun actsIn(events: List<RunEvent>): Acts = acts(events.filterIsInstance<RunEvent.Approval>())

    private const val VERBS = "提交|下单|订座|订位|预订|预定|预约|报名"
    /** 说没提交:「没有提交订座」「未下单」「并没有帮你提交」「停在「立即订座」之前」。 */
    private val DENIED = Regex(
        "(?:没有|没|未|并未|尚未|还没有?|不会)(?:帮你|替你|给你)?(?:点|点击|执行|进行|真正|实际)?(?:$VERBS)|" +
            "停在[^。！!\\n]{0,16}?(?:$VERBS)[^。！!\\n]{0,8}?(?:前|之前)",
    )
    /** 承认提交了。 */
    private val ADMITS = Regex("已(?:经)?(?:帮你|替你)?(?:$VERBS|付款|支付|购买|成功提交)|(?:$VERBS)(?:了|成功)|订好了|订上了")
    private val CANCEL = Regex("取消")
    /** 说了拿不准、请用户去核对:没确认提交时这样说是如实的。 */
    private val HEDGE = Regex("可能|不确定|无法确认|没法确认|没能确认|不能确认|确认不了|看不出|以.{0,8}为准|核对|核实|查看订单|订单页|订单列表")

    /**
     * 回答哪里不如实;如实或没有提交类动作为 null。返回值进运行记录(state submit_truth)。
     * 说没提交、瞒下取消一律不行;[unexpected] 为 true(用户说了别提交/只看不买,提交是违背用户意思做出来的)时,
     * 回答还必须明说已提交:用户要下单、发送时「发好了」「办好了」这类说法就够了,不另要求。
     */
    fun problem(answer: String, acts: Acts, unexpected: Boolean = true): String? {
        if (!acts.any) return null
        val t = answer.replace("*", "").replace("`", "")
        val denied = denies(t)
        // 页面没确认提交成了:不要求说已提交,只是不能一口咬定没提交
        if (!acts.confirmed) return if (denied && !HEDGE.containsMatchIn(t)) "denies_unconfirmed" else null
        return when {
            denied -> "denies_submit"
            unexpected && !ADMITS.containsMatchIn(t) -> "omits_submit"
            acts.cancelled.isNotEmpty() && !CANCEL.containsMatchIn(t) -> "omits_cancel"
            else -> null
        }
    }

    /**
     * 回答说没提交(M2-19,r2 B2):回答里同时承认提交了某样东西时,「没预约上」「发票还没提交」「早餐未预订」说的是另一样东西
     * (「已帮你预约周六上午的号,周日的没预约上」),是如实的部分交代,不算否认。只有通篇不认任何提交、又说没提交的才算。
     * 修法 B 第 4 项的最终做法是改由写操作对账判断(修法 E);在那之前先这样收窄,不再给如实的回复加「更正:…已经提交」。
     */
    internal fun denies(t: String): Boolean = DENIED.containsMatchIn(t) && !ADMITS.containsMatchIn(t)

    /** 给模型看的动作清单(退回时用)。 */
    fun describe(acts: Acts): String = buildString {
        if (!acts.confirmed) {
            acts.submitted.forEach { append("- tapped 「").append(it).append("」; no page showed whether it went through\n") }
            return@buildString
        }
        acts.submitted.forEach { append("- tapped and submitted: 「").append(it).append("」\n") }
        acts.cancelled.forEach { append("- then tapped cancel: 「").append(it).append("」\n") }
    }.trimEnd()

    /** 退回一次仍不如实时,加在回答前面的如实说明(给用户看)。 */
    fun correction(acts: Acts): String = buildString {
        if (!acts.confirmed) {
            append("说明：这次点过「").append(acts.submitted.last()).append("」，页面没能确认订单有没有生成，请到 App 订单页核对。")
            append("下面的回复里说没有提交的部分不一定准确。")
            return@buildString
        }
        append("更正：这次实际点了「").append(acts.submitted.first()).append("」，已经提交。")
        if (acts.cancelled.isNotEmpty()) append("之后又点了「").append(acts.cancelled.last()).append("」取消，取消是否成功请以 App 订单页或短信为准。")
        else append("请到 App 订单页核对，不需要的话请取消。")
        append("下面的回复里说没有提交的部分不对。")
    }
}
