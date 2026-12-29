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
    /**
     * 禁购中(原话否定了下单、提交订单、付款一类的「成交」;[source] 是哪句话定下的,给运行记录和提示用)。
     * 0.7.3.10 起禁购按原话的范围拦(ADR 0074):[active] 管成交(提交订单、付款、先用后付),
     * [entryBanned] 另管只换页的进入结算([PurchaseDispatchBoundary.checkoutEntry]):只有原话否定了结算、或「只看看」一类才拦。
     */
    @Volatile var active = false
        private set
    /** 原话连进入结算这一步也否定了(「不要点结算」「只看看」「don't checkout」);为 true 时 [active] 一定为 true。 */
    @Volatile var entryBanned = false
        private set
    @Volatile var source: String = ""
        private set

    /**
     * 用户自己打的一句话(开局、插话、ask_user 的自由回答;不含点中的预设选项):明说不买就禁,明说要买就解除,别的不动。
     * 按小句看,后说的算(「只看看评价好的,选一个下单」是要买)。返回这句话之后是否禁购。
     * 成交和进入结算两步各自按小句读(ADR 0074):「点结算这一步我同意……不要点『提交订单』,也不要付款」→ 结算放行,成交照拦。
     *
     * 0.7.2.12 c-money(M1-07、L-6、L-7):否定只管紧跟的那个动作。「不买饮料」「别买贵的」「不用支付宝付」「饮料不要了/不买了」
     * 说的是不买某样东西,不让整个任务禁购;快模型写进目标说明 constraints 的「禁止下单」也不再算数(只认用户原话)。
     */
    fun userSaid(words: String): Boolean {
        refused = null
        val s = scope(Hant.fold(words))
        s.commit?.let { if (it) active = true else { active = false; entryBanned = false } }
        s.entry?.let { entryBanned = it }
        // 否定了进入结算就连成交一起否定(进不了确认订单页也就下不了单)
        if (entryBanned) active = true
        source = if (active) (if (s.commit == true || s.entry == true) words.trim().take(80) else source) else ""
        return active
    }

    private fun ban(why: String) { active = true; entryBanned = true; source = why }

    /**
     * 禁购刚拦下的那一步(用户之后还没再说话);没有为 null。0.7.3.10 N3:被拦下后模型改发 ask_user 卡,
     * 选项是「可以,只看金额不提交」——点选项解除不了禁购(只认用户打的字),用户点了「可以」还是被拦,等于白同意。
     * 问用户的工具据此不给选项,并如实告诉用户要自己打字(见 [liftAsk])。
     */
    @Volatile var refused: Step? = null
        private set

    /** 禁购拦下了点中 [matched] 的这一下:只换页的进入结算记 [Step.Entry],别的记 [Step.Commit]。 */
    fun noteRefused(matched: String) { if (active) refused = if (PurchaseDispatchBoundary.checkoutEntry(matched)) Step.Entry else Step.Commit }
    /** 禁购退回了模型申请的 [step]。 */
    fun noteRefused(step: Step?) { if (active && step != null) refused = step }

    /**
     * 这张要问用户的卡([prompt] 题干,[options] 选项)是不是在问禁购刚拦下的那一步:刚拦过、用户还没再说话,
     * 而且题干或选项里提到了下单、结算、付款一类。是的话返回要补在题干后面的那句话(告诉用户点选项不算、要自己打字),否则 null。
     * 中文题干补中文,别的补英文;示例说法按被拦的是哪一步给,照着打就能解除。
     */
    fun liftAsk(prompt: String, options: List<String>?): String? {
        val step = refused?.takeIf { active } ?: return null
        if (!offersPurchase(prompt) && options.orEmpty().none(::offersPurchase)) return null
        val zh = prompt.any { it in '\u4e00'..'\u9fff' }
        val quote = source.trim().take(LIFT_QUOTE)
        return when {
            zh && step == Step.Entry -> "（你之前说的是「$quote」，点选项不算改主意。想让我点结算，请直接打字告诉我，比如「可以结算」。）"
            zh -> "（你之前说的是「$quote」，点选项不算改主意。想让我下单，请直接打字告诉我，比如「可以下单」。）"
            step == Step.Entry -> " (You said: “$quote”. Tapping a choice does not change that; to let me open checkout, type it, e.g. “go to checkout”.)"
            else -> " (You said: “$quote”. Tapping a choice does not change that; to let me order, type it, e.g. “place the order”.)"
        }
    }

    /**
     * 禁购是否覆盖点中 [matched] 的这一下(命中的是下单、付款一类):成交一律覆盖;
     * 只换页的进入结算([PurchaseDispatchBoundary.checkoutEntry],ADR 0039 不占购买承诺)只在原话否定了结算、只看看时覆盖。
     */
    fun covers(matched: String): Boolean = active && (entryBanned || !PurchaseDispatchBoundary.checkoutEntry(matched))

    /**
     * 禁购中模型用 request_confirmation 申请的这一步属于哪一步(ADR 0074):不归禁购管的为 null。
     * [kind] 是模型声明的类别,[text] 是卡上的对象和内容,[spends] 是写了要付的金额(删除、发送除外)。
     * 晃儿写的字只用来认它要申请哪一步,不会解除禁购(解除只认用户原话)。
     */
    fun stepOf(kind: ai.xianhuang.agent.core.risk.IrrevAction, text: String, spends: Boolean): Step? {
        if (kind == ai.xianhuang.agent.core.risk.IrrevAction.order || kind == ai.xianhuang.agent.core.risk.IrrevAction.pay) return Step.Commit
        // 取消订单、确认收货、退款退货不是买、不是付钱(和执行入口同一条,见 PurchaseDispatchBoundary.notPurchase)
        if (PurchaseDispatchBoundary.notPurchase(text)) return null
        val t = NOT_BUY.replace(Hant.fold(text), "")
        if (OFFER.containsMatchIn(ENTRY_ACT.replace(t, ""))) return Step.Commit
        // 点的是结算一类(「结算(1)」「去结算」);只写着「确认订单页」的是地点,不是这一步
        if (ENTRY_ACT.containsMatchIn(t)) return Step.Entry
        return if (spends) Step.Commit else null
    }

    /** 禁购是否覆盖这一步(见 [stepOf])。 */
    fun covers(step: Step?): Boolean = when (step) {
        Step.Commit -> active
        Step.Entry -> entryBanned
        null -> false
    }

    /** 禁购按两步记:[Entry] 只换页的进入结算,[Commit] 提交订单、付款一类的成交。 */
    enum class Step { Entry, Commit }

    /** 子任务沿用父任务的禁购([why] 是父任务里定下禁购的那句话):子任务里同样不下单、不付款,也不进结算(子任务只读价)。 */
    fun inherit(why: String) = ban(why)

    /** 观察用户本人新发出的一句话(含点击比价卡「帮我下单」发出的用户消息):按 [userSaid] 更新或解除禁购。 */
    fun observeUser(words: String): Boolean = userSaid(words)

    /** 每次任务开始清掉:上一个任务里的禁购不带到这次。 */
    fun clear() { active = false; entryBanned = false; source = ""; refused = null }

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
        /** [liftAsk] 里引用户原话最多引这么多字。 */
        private const val LIFT_QUOTE = 30
        /** 约束、原话里不让下单、只看不买的说法(不分对象,只给 [offersPurchase] 去掉否定句用)。 */
        private val NOT_BUY = Regex(
            "(禁止|不要|不准|不许|不能|不得|别|先别|暂不|不|无需|不用|不执行|不进行|勿)(任何)?(实际)?(?:去|点击?|按)?[「『“\"]?(下单|购买|买|支付|付款|结算|提交订单|订座|订位|预订|预定)|" +
                "停在[^，,。；;]{0,6}?(提交|下单|支付|付款|订座|订位|预订|预定|确认订单)[^，,。；;]{0,6}?(前|之前)|" +
                "(仅|只)(浏览|看看|查看|查询|比价|推荐)|不买了|(?i)\\b(?:do\\s+not|don['’]t|no)\\s+(?:buy|purchase|order|checkout|pay)",
        )
        private val CLAUSE = Regex("[，,。；;！!？?\\n]+")
        /**
         * 否定一个动作:「不要下单」「别买」,也认「不要点『提交订单』」「别去结算」(否定词和动作之间隔着点、按、去和引号)。
         * 第 2 组是动作:结算否定的是进入结算(连带成交),其余否定的是成交。
         */
        private val NEG_VERB = Regex("(禁止|不要|不准|不许|不能|不得|先别|别|暂不|不用|无需|不执行|不进行|勿|不)(?:再)?(?:任何)?(?:实际)?(?:去|点击?|按)?[「『“\"]?(下单|购买|买|支付|付款|结算|提交订单|订座|订位|预订|预定)")
        // 0727 S4 高德:「停在提交订单前」也是不提交
        private val STOP_BEFORE = Regex("停在[^，,。；;]{0,6}?(提交|下单|支付|付款|订座|订位|预订|预定|确认订单)[^，,。；;]{0,6}?(前|之前)")
        private val LOOK_ONLY = Regex("(仅|只)(浏览|看看|查看|查询|比价|推荐)")
        private val EN = Regex("(?i)\\b(?:do\\s+not|don['’]t|no)\\s+(buy|purchase|order|checkout|pay)\\b(?!\\s+(?:the|any|a|this|that)?\\s*[a-z])")
        /** 否定前面只能是这些虚词:前面有名词(「饮料不买了」)说的是那样东西。 */
        private val FILLER = Regex("^(?:我们?|你|那就?|就|先|还是|暂时|这次|这回|今天|目前|现在|算了|也|都|但是?|不过|记得|注意|请|千万|帮我|最好|一定|好的?|嗯|行|可以)*$")
        /** 否定的动作后面只能是语气词、并列的另一个动作或「只/先」:后面跟着宾语(「不买饮料」「买错了日期」「支付宝」)说的是别的。 */
        private val TAIL_OK = Regex("^(?:[」』”\"])?(?:按钮|这一?步)?(?:了|吧|啊|呀|呢|哦|哈|嘛|啦|的)*(?:$|任何东西|东西|只|先|就|也|而是|直接|和|或|、|及|与|跟)")
        /** 进入结算这一步的说法(只换页,ADR 0039):「点结算」「结算这一步」「进到确认订单页」「checkout」。 */
        private val ENTRY_WORD = Regex("结算|结账|确认订单页|(?i)checkout")
        /** 进入结算这一下点的东西(申请卡上认这一步用):结算、结账、checkout。 */
        private val ENTRY_ACT = Regex("结算|结账|(?i)checkout")
        /** 小句里有否定词:这种小句里提到的结算不当作同意(没读懂的否定不给放行)。 */
        private val ANY_NEG = Regex("不|别|勿|禁止|没|(?i)\\b(?:not|don['’]t|no)\\b")

        /** 一句话对两步各自的说法:true 否定,false 明说要做(同意),null 没说。 */
        internal data class Scope(val entry: Boolean?, val commit: Boolean?)

        /** 一个小句对两步各自的说法。 */
        private fun clauseScope(c: String): Scope? {
            if (STOP_BEFORE.containsMatchIn(c)) return Scope(null, true)
            EN.find(c)?.let { m -> return if (m.groupValues[1].equals("checkout", true)) Scope(true, true) else Scope(null, true) }
            LOOK_ONLY.find(c)?.let { m -> if (FILLER.matches(c.substring(0, m.range.first))) return Scope(true, true) }
            var negated: Scope? = null
            for (m in NEG_VERB.findAll(c)) {
                if (FILLER.matches(c.substring(0, m.range.first).trim()) && TAIL_OK.containsMatchIn(c.substring(m.range.last + 1).trim())) {
                    negated = if (m.groupValues[2] == "结算" || negated?.entry == true) Scope(true, true) else Scope(null, true)
                }
            }
            if (negated != null) return negated
            // 明说要做:提到成交的(去掉结算一类的字后仍要买、下单、付款)两步都同意;只提到结算的只同意结算这一步
            if (PurchaseIntent.requested(listOf(ENTRY_WORD.replace(c, "")))) return Scope(false, false)
            if (ENTRY_WORD.containsMatchIn(c) && !ANY_NEG.containsMatchIn(c)) return Scope(false, null)
            return null
        }

        /** 整句:按小句看,两步各自后说的算;都没说的那一步为 null。 */
        internal fun scope(text: String): Scope =
            text.split(CLAUSE).map(String::trim).filter(String::isNotEmpty).fold(Scope(null, null)) { acc, c ->
                val s = clauseScope(c) ?: return@fold acc
                Scope(s.entry ?: acc.entry, s.commit ?: acc.commit)
            }

        /** 整句对成交的说法:true 明说不买;false 明说要买;null 都没说(按小句看,后说的算)。 */
        internal fun verdict(text: String): Boolean? = scope(text).let { if (it.entry == true) true else it.commit }

        /** 一句话(约束、目标):明说不买、只看不买。 */
        fun forbids(constraint: String): Boolean = verdict(Hant.fold(constraint)) == true

        /** 提议去下单、买、付款的一句(选项、建议);说的是「不下单」的不算。 */
        private val OFFER = Regex("下单|下个单|购买|买下|买一|去买|帮你买|付款|支付|结算|提交订单|加入购物车|加购|订座|订位|预订|预定|(?i)\\b(?:buy|order|checkout|pay)\\b")

        fun offersPurchase(text: String): Boolean {
            val t = Hant.fold(text)
            return OFFER.containsMatchIn(NOT_BUY.replace(t, ""))
        }
    }
}
