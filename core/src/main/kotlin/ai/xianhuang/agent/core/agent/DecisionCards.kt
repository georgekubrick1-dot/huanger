package ai.xianhuang.agent.core.agent

import java.text.Normalizer

/**
 * 决策卡(ask_user 弹出的提问卡)的生命周期(0.6.17)。一张卡只有四种去向:
 * - [CardState.Pending] 悬置:还没有结论(用户没选、聊了别的、忘了);
 * - [CardState.Chosen] 生效:用户选了某个选项(或话里明确等于某个选项),选择作为输入继续跑;
 * - [CardState.Voided] 作废:用户新说的需求和所有选项都对不上,或补了新条件;
 * - [CardState.Superseded] 被替换:用户对选项有疑问,解释后新建一张卡替换它(含模型在卡悬置时又问了一张)。
 *
 * 只要有悬置的卡,用户每发一句话,这张卡(问题、选项、发出时间)作为一段结构化上下文送进模型([render]),
 * 模型在这一轮回复里先用 `<decision_card …/>` 给出处置([DecisionCardBlock]),再接着办用户的新需求。
 * 这里全是纯函数和一个小账本,不碰协程、不碰界面;规则见 docs/dev/decision-card-life.md。
 */
enum class CardState(val wire: String) {
    Pending("pending"), Chosen("chosen"), Voided("voided"), Superseded("superseded");

    val closed: Boolean get() = this != Pending

    companion object {
        fun of(wire: String?): CardState? = entries.firstOrNull { it.wire == wire }
    }
}

/** 模型(或兜底规则)对一张悬置卡的处置。 */
enum class CardAction(val wire: String) {
    /** 第 1 条:新需求和选项都不一致 / 补了条件 → 作废。 */
    Void("void"),
    /** 第 2 条:用户选了 → 生效。 */
    Choose("choose"),
    /** 第 3 条:用户对选项有疑问 → 解释后作废原卡、新建一张(新卡由紧接着的 ask_user 发出)。 */
    Update("update"),
    /** 第 4 条:用户聊别的、忘了 → 保持悬置,按节奏提醒。 */
    Keep("keep");

    companion object {
        fun of(wire: String?): CardAction? = entries.firstOrNull { it.wire == wire?.trim()?.lowercase() }
    }
}

data class DecisionCard(
    val id: String,
    val question: String,
    val options: List<String>,
    val at: Long,
    val state: CardState = CardState.Pending,
    val choice: String? = null,
    /** 卡悬置以来用户发过几句话(每句算一轮)。 */
    val turnsPending: Int = 0,
    /** 上一次在回复里提醒用户选这张卡时的 [turnsPending];从没提醒过为 -1。 */
    val remindedAt: Int = -1,
)

/** 一次处置:哪张卡、怎么处置、选了哪个(只在 Choose 时有)。 */
data class CardDisposition(val cardId: String, val action: CardAction, val choice: String? = null)

object DecisionRules {
    /** 同一张卡隔几轮提醒一次(第 4 条:按 2 轮提醒一次)。 */
    const val REMIND_EVERY = 2

    private fun n(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).trim()
        .replace(Regex("[\\s,，。.!！?？、；;：:「」\"'（）()]"), "")

    /** 用户这句话等于(或几乎完整包含)某个选项:返回那个选项。 */
    fun matchedOption(card: DecisionCard, message: String): String? {
        val m = n(message)
        if (m.isEmpty()) return null
        card.options.firstOrNull { n(it) == m }?.let { return it }
        // 0.7.2.12 c-money(M1-18):话里带否定(「不要送到公司」),或提到两个以上序数(「第二个不行,用第一个」):不算选中,交模型
        if (NEGATED.containsMatchIn(m) || ORDINAL.findAll(m).count() > 1) return null
        // 「就用当前定位吧」「选第一个」「第2个」这一类
        ORDINAL.find(m)?.let { hit ->
            val i = ordinal(hit.groupValues[1]) ?: return@let
            card.options.getOrNull(i - 1)?.let { return it }
        }
        val contained = card.options.filter { o -> n(o).length >= 3 && m.contains(n(o)) }
        return contained.singleOrNull()
    }

    /** 用户在问选项本身(什么意思、有什么区别、哪个更好、为什么)。 */
    fun asksAboutOptions(message: String): Boolean = QUESTION_ABOUT.containsMatchIn(message)

    /**
     * 不调模型时的建议处置(纯函数):卡片块里作为提示给模型,模型这一轮没给处置时也按它兜底。
     * 规则顺序:选了 → Choose;对选项有疑问 → Update;说了新的可执行需求(和选项都对不上) → Void;其余(闲聊、嗯) → Keep。
     */
    fun suggest(card: DecisionCard, message: String, aside: Boolean = false): CardDisposition {
        matchedOption(card, message)?.let { return CardDisposition(card.id, CardAction.Choose, it) }
        if (asksAboutOptions(message)) return CardDisposition(card.id, CardAction.Update)
        // 界面的分流判成另一件事(0.7.3.7 D1):这句话不是给这张卡补条件,卡还要用,建议保持
        if (!aside && isRequest(message)) return CardDisposition(card.id, CardAction.Void)
        return CardDisposition(card.id, CardAction.Keep)
    }

    /** 这句话是不是一个新的、可执行的需求(要看/查/找/帮我/换成…,或补了条件)。 */
    fun isRequest(message: String): Boolean = n(message).length >= 4 && REQUEST.containsMatchIn(message)

    /** 处置之后的卡;已经关上的卡不再变。 */
    fun apply(card: DecisionCard, d: CardDisposition): DecisionCard {
        if (card.state.closed || d.cardId != card.id) return card
        return when (d.action) {
            CardAction.Void -> card.copy(state = CardState.Voided)
            CardAction.Update -> card.copy(state = CardState.Superseded)
            CardAction.Choose -> d.choice?.takeIf { it.isNotBlank() }?.let { card.copy(state = CardState.Chosen, choice = it) } ?: card
            CardAction.Keep -> card
        }
    }

    /** 用户又说了一句话:悬置轮数加一。 */
    fun userSpoke(card: DecisionCard): DecisionCard = if (card.state.closed) card else card.copy(turnsPending = card.turnsPending + 1)

    /** 这一轮要不要在回复里提醒用户选(同一张卡每 [REMIND_EVERY] 轮提醒一次,第一轮就提醒)。 */
    fun shouldRemind(card: DecisionCard): Boolean =
        !card.state.closed && card.turnsPending > 0 && (card.remindedAt < 0 || card.turnsPending - card.remindedAt >= REMIND_EVERY)

    private val NEGATED = Regex("不要|不用|不是|不行|不对|不选|别|换个|换一|除了|而不是|(?i)\\bnot\\b|\\bno\\b")
    private val ORDINAL = Regex("第([一二三四五六七八1-8])(个|项|种|条)?")
    private fun ordinal(s: String) = "一二三四五六七八".indexOf(s).takeIf { it >= 0 }?.plus(1) ?: s.toIntOrNull()
    private val QUESTION_ABOUT = Regex("什么意思|啥意思|有什么区别|有啥区别|区别是|哪个(更|比较)?(好|近|划算|快|便宜)|为什么(要|是)?|能解释|不太懂|没看懂|是指|是什么|怎么选")
    private val REQUEST = Regex("看一?下|看看|查|找|帮我|给我|要看|我要|我想|想要|换成|改成|改为|算一下|距离|多远|多久|导航|打开|搜|订|预约|还有|另外|再加|顺便|不要|别用|用.{1,6}(地图|App|app)")
}

/** 一次运行里的决策卡账本。 */
class DecisionLedger {
    private val cards = LinkedHashMap<String, DecisionCard>()
    private val listeners = mutableListOf<(DecisionCard) -> Unit>()

    fun onChange(l: (DecisionCard) -> Unit) { listeners += l }
    private fun put(c: DecisionCard) { val old = cards[c.id]; cards[c.id] = c; if (old?.state != c.state) listeners.forEach { it(c) } }

    val all: List<DecisionCard> get() = cards.values.toList()
    val pending: DecisionCard? get() = cards.values.lastOrNull { it.state == CardState.Pending }

    /** 新弹一张卡;还悬置着的旧卡算被它替换(第 3 条)。 */
    fun open(id: String, question: String, options: List<String>, at: Long): DecisionCard {
        cards.values.filter { it.state == CardState.Pending && it.id != id }.forEach { put(it.copy(state = CardState.Superseded)) }
        return DecisionCard(id, question, options, at).also(::put)
    }

    fun chosen(id: String, choice: String) { cards[id]?.let { put(DecisionRules.apply(it, CardDisposition(id, CardAction.Choose, choice))) } }

    fun apply(d: CardDisposition): DecisionCard? = cards[d.cardId]?.let { DecisionRules.apply(it, d) }?.also(::put)

    fun userSpoke() { pending?.let { put(DecisionRules.userSpoke(it)) } }

    fun reminded(id: String) { cards[id]?.let { put(it.copy(remindedAt = it.turnsPending)) } }

    fun clear() { cards.clear() }
}

/** 模型回复里对卡的处置标记:`<decision_card id="…" action="void|choose|update|keep" choice="…"/>`。 */
object DecisionCardBlock {
    private val TAG = Regex("<decision_card\\b([^>]*)/?>(?:\\s*</decision_card>)?", RegexOption.IGNORE_CASE)
    private val ATTR = Regex("(\\w+)\\s*=\\s*\"([^\"]*)\"")

    data class Parsed(val text: String, val dispositions: List<CardDisposition>)

    fun extract(raw: String): Parsed {
        val found = TAG.findAll(raw).mapNotNull { m ->
            val attrs = ATTR.findAll(m.groupValues[1]).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
            val id = attrs["id"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val action = CardAction.of(attrs["action"]) ?: return@mapNotNull null
            CardDisposition(id, action, attrs["choice"]?.trim()?.takeIf { it.isNotEmpty() })
        }.toList()
        return Parsed(if (found.isEmpty()) raw else TAG.replace(raw, "").trim(), found)
    }

    /**
     * 卡悬置时随用户新的一句话送进模型的结构化上下文:卡的编号、问题、选项、发出时间、悬置了几轮、规则建议,
     * 以及这一轮要不要提醒用户选。
     */
    fun render(
        card: DecisionCard, message: String, at: (Long) -> String, remind: Boolean,
        hint: CardDisposition = DecisionRules.suggest(card, message),
    ): String = buildString {
        appendLine("<pending_decision_card>")
        appendLine("id: ${card.id}")
        appendLine("asked_at: ${at(card.at)}")
        appendLine("question: ${card.question.take(300)}")
        appendLine("options:")
        card.options.forEachIndexed { i, o -> appendLine("  ${i + 1}. ${o.take(60)}") }
        appendLine("user_messages_since: ${card.turnsPending}")
        appendLine("rule_hint: ${hint.action.wire}${hint.choice?.let { " ($it)" }.orEmpty()}")
        appendLine("remind_this_turn: ${if (remind) "yes" else "no"}")
        append("</pending_decision_card>")
    }
}
