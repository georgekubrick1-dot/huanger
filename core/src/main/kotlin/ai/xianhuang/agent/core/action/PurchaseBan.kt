package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant

/**
 * 用户说了「别下单」「先别买」(或目标说明的 constraints 里写了「禁止下单」)之后的禁购状态。
 *
 * 只有用户自己打的字明确要买、下单、付款([PurchaseIntent.requested])才解除;晃儿自己写的选项被点中、
 * 目标说明被快模型改写、技能或路书里的字都不算(0.6.14 K12s S6:用户说「别下单」,ask_user 第一个选项却是
 * 「先登录点评,然后选一家下单」,点了以后就去登录准备下单)。禁购期间下单、付款一类的点击在执行入口拦下(见 ConfirmDecision),
 * 问用户的选项里去掉要下单的那几项(见 [filterOptions])。
 */
class PurchaseBan {
    /** 禁购中;[source] 是哪句话定下的(给运行记录和提示用)。 */
    @Volatile var active = false
        private set
    @Volatile var source: String = ""
        private set

    /** 开局按目标说明的约束定一次:约束里有禁止下单、只看不买一类的就禁。 */
    fun fromConstraints(constraints: List<String>) {
        constraints.firstOrNull(::forbids)?.let { ban(it) }
    }

    /**
     * 用户自己打的一句话(开局、插话、ask_user 的自由回答;不含点中的预设选项):明说不买就禁,明说要买就解除,别的不动。
     * 返回这句话之后是否禁购。
     */
    fun userSaid(words: String): Boolean {
        val w = Hant.fold(words)
        when {
            NOT_BUY.containsMatchIn(w) -> ban(words.trim().take(80))
            PurchaseIntent.requested(listOf(w)) -> { active = false; source = "" }
        }
        return active
    }

    private fun ban(why: String) { active = true; source = why }

    /** 子任务沿用父任务的禁购([why] 是父任务里定下禁购的那句话):子任务里同样不下单、不付款。 */
    fun inherit(why: String) = ban(why)

    /** 观察用户本人新发出的一句话(含点击比价卡「帮我下单」发出的用户消息):按 [userSaid] 更新或解除禁购。 */
    fun observeUser(words: String): Boolean = userSaid(words)

    /** 每次任务开始清掉:上一个任务里的禁购不带到这次。 */
    fun clear() { active = false; source = "" }

    /**
     * 禁购时问用户的选项:去掉提议下单、购买、付款的(含「登录后下单」「我会在支付前确认」这类);剩下不到两项时整组不给(变成开放提问)。
     * 不禁购时原样返回。返回 (要给的选项, 去掉的选项)。
     */
    fun filterOptions(options: List<String>?): Pair<List<String>?, List<String>> {
        if (!active || options.isNullOrEmpty()) return options to emptyList()
        val (dropped, kept) = options.partition(::offersPurchase)
        if (dropped.isEmpty()) return options to emptyList()
        return kept.takeIf { it.size >= 2 } to dropped
    }

    companion object {
        /** 约束、原话里不让下单、只看不买的说法。 */
        private val NOT_BUY = Regex(
            "(禁止|不要|不准|不许|不能|不得|别|先别|暂不|不|无需|不用|不执行|不进行|勿)(任何)?(实际)?(下单|购买|买|支付|付款|结算|提交订单|订座|订位|预订|预定)|" +
                // 0727 S4 高德:「停在提交订单前」也是不提交
                "停在[^，,。；;]{0,6}?(提交|下单|支付|付款|订座|订位|预订|预定|确认订单)[^，,。；;]{0,6}?(前|之前)|" +
                "(仅|只)(浏览|看看|查看|查询|比价|推荐)|不买了|(?i)\\b(?:do\\s+not|don['’]t|no)\\s+(?:buy|purchase|order|checkout|pay)",
        )

        /** 约束一条:禁止下单一类。 */
        fun forbids(constraint: String): Boolean = NOT_BUY.containsMatchIn(Hant.fold(constraint))

        /** 提议去下单、买、付款的一句(选项、建议);说的是「不下单」的不算。 */
        private val OFFER = Regex("下单|下个单|购买|买下|买一|去买|帮你买|付款|支付|结算|提交订单|加入购物车|加购|订座|订位|预订|预定|(?i)\\b(?:buy|order|checkout|pay)\\b")

        fun offersPurchase(text: String): Boolean {
            val t = Hant.fold(text)
            return OFFER.containsMatchIn(NOT_BUY.replace(t, ""))
        }
    }
}
