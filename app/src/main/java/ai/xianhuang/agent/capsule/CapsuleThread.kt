package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.core.agent.Conversation
import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.task.TaskService.Companion.isActive
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.PACKAGE_NAME_RE
import ai.xianhuang.agent.ui.StatusCopy
import ai.xianhuang.agent.ui.answerParts
import ai.xianhuang.agent.task.SteerNote
import ai.xianhuang.agent.ui.steerLabel
import ai.xianhuang.agent.ui.steersAroundDraft

/**
 * 对话卡片里的一条。[key] 在同一个对话里不变(有运行记录编号时按它,没有时按这一轮在对话里的位置):
 * 往上加载更早的几轮、正在进行的那一轮记进对话后,列表都据此停在原处。
 */
sealed interface ThreadItem {
    val key: String

    /** 你说的话(原话和任务进行中插的话):右边的小气泡;[note] 是插的话下面那行去向(「已收到，下一步处理」),没有为 null。 */
    data class User(override val key: String, val text: String, val note: String? = null) : ThreadItem

    /** 一行小字:操作过 App 或网页的那一轮收成的一行(「✓ 微信 · 办好了」),或纯聊天没办成、停了、还在想时那一行。 */
    data class Note(override val key: String, val text: String, val kind: CapsuleKind) : ThreadItem

    /**
     * Huanger 的回答全文(原样的 Markdown,卡片里排版);[streaming] 时还在往下写。
     * [cut] 时是被插话打断的那段(和对话页一样淡色,下面一行「被你的新消息打断」)。
     */
    data class Answer(override val key: String, val text: String, val streaming: Boolean = false, val cut: Boolean = false) : ThreadItem

    /**
     * 一张要你点的卡(提问的选项、花钱确认、接管),就是来回里的一条:排在它被提出的地方,之后的话排在它下面,位置不变。
     * [live] 不为 null 时还在等你(能点,[runKey]、[stage] 是点了交给哪个任务、接管走到哪);有了结果后还是这一条、同一个 [key],
     * 只读([q] 里记着选了什么)。
     */
    data class Card(
        override val key: String, val q: Interaction, val runKey: String = "",
        val live: CardContent? = null, val stage: Takeover.Stage = Takeover.Stage.None,
    ) : ThreadItem
}

/** 对话卡片的来回,旧的在上、新的在下;[hasEarlier] 时往上还有更早的几轮没加载;[title] 是对话的标题(第一句话)。 */
data class ChatThread(val items: List<ThreadItem>, val hasEarlier: Boolean = false, val title: String? = null) {
    /** 打开时停在哪一条:最新的那句你说的话放在可见区域顶上,从这一问一答读起;没有你说的话时从头。 */
    val anchor: Int get() = items.indexOfLast { it is ThreadItem.User }.coerceAtLeast(0)
}

/** 已经记进对话的一轮,连同它操作过的 App 和网站([places],从运行记录里读;纯聊天、记录已清掉时为空)。 */
data class PastTurn(val turn: Turn, val places: List<String> = emptyList())

/**
 * 对话卡片的来回怎么排(纯逻辑):已经记进对话的几轮(和对话页同一份 [ai.xianhuang.agent.chat.ConversationStore])在前,
 * 还没记进去的、这个对话里此刻的任务接在后面。操作过 App 的那一轮只留一行和回答,不放步骤、画面和来源。
 * 先只排最近 [PAGE] 轮,滚到顶再往前多排 [PAGE] 轮。
 */
object CapsuleThreads {
    const val PAGE = 10

    /**
     * [past] 是这个对话记下的全部轮次,排最后 [shown] 轮;[live] 是还没记进去的任务(见 [liveTail]),
     * [livePlaces] 给出它们操作过的 App 和网站;[summarizing] 是停止后交代还在写的那几次运行(运行编号)。
     */
    fun build(
        past: List<PastTurn>, shown: Int, live: List<CardRun>, summarizing: Set<String> = emptySet(),
        livePlaces: (CardRun) -> List<String> = { emptyList() },
    ): ChatThread {
        val from = (past.size - shown).coerceAtLeast(0)
        val items = (from until past.size).flatMap { i -> pastItems(i, past[i], summarizing) } +
            live.flatMap { liveItems(it, livePlaces(it), summarizing) }
        val title = past.firstOrNull()?.turn?.userText ?: live.firstOrNull()?.run?.goal
        return ChatThread(items, hasEarlier = from > 0, title = title?.takeIf(String::isNotBlank))
    }

    /**
     * 卡片里这个对话([conversationId])还没记进对话的任务:记进去的一轮带着同一个运行记录编号([recorded] 里有),就用记下的那份;
     * 没开起记录就结束的(排队中被取消)只看记下的那份。结束了的在前(先结束的在上),进行中的在后。
     */
    fun liveTail(runs: List<CardRun>, conversationId: String, recorded: Set<String>): List<CardRun> {
        val mine = runs.filter { r ->
            r.run.conversationId == conversationId && (r.run.runId?.let { it !in recorded } ?: r.kind.active)
        }
        val (active, ended) = mine.partition { it.kind.active }
        return ended.reversed() + active
    }

    /** 记下的一轮:你说的话(和插的话)、操作过 App 时那一行、回答或没办成的原因;停了的是停止后补上的交代。 */
    fun pastItems(index: Int, t: PastTurn, summarizing: Set<String> = emptySet()): List<ThreadItem> {
        val turn = t.turn
        val base = turn.runId?.let { "r$it" } ?: "p$index"
        val kind = when (turn.status) {
            "succeeded", "unverified" -> CapsuleKind.Done
            // 决策卡上点了暂停(0.7.1.2):和停止同一种样子,字写「已暂停」,不算没办成
            "cancelled", Conversation.PAUSED -> CapsuleKind.Cancelled
            else -> CapsuleKind.Failed
        }
        // 0732 修法 E1(U-5):交出了回答的一轮按判定写那一行,不一律「办好了」
        val verdictLine = if (kind == CapsuleKind.Done) verdictLine(ai.xianhuang.agent.ui.VerdictView.of(turn.result, turn.resultSeen, turn.endedAt), turn.result) else null
        val answer = when (kind) {
            CapsuleKind.Done -> answerParts(turn.outcome).first
            CapsuleKind.Failed -> turn.outcome
            else -> Conversation.stopSummary(turn).orEmpty()
        }
        // 原话,再是插的话;插话之前已经说完的、被它打断的那段回复排在它前面(和对话页一样)
        fun steer(i: Int, text: String) = if (text.isBlank()) emptyList() else listOfNotNull(
            turn.finishedReplies.getOrNull(i)?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-f${i + 1}", it) },
            turn.interruptedReplies.getOrNull(i)?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-c${i + 1}", it, cut = true) },
            ThreadItem.User("$base-u${i + 1}", text),
        )
        // 要你点过的卡(已经有结果,只读)按当时的先后夹在插的话中间:记下的来回本身就是按时间排的;
        // 旧记录里插的话没逐条记进来回时对不上先后,卡片排在插的话后面
        val asked = turn.interactions.filter { it.kind != "steer" }
        val inOrder = turn.interactions.count { it.kind == "steer" } == turn.steers.size
        var s = 0
        var n = 0
        val middle = if (inOrder) turn.interactions.flatMap { q -> if (q.kind == "steer") steer(s, turn.steers[s]).also { s++ } else cardItems(base, n++, q) }
        else turn.steers.withIndex().flatMap { (i, text) -> steer(i, text) } + asked.flatMapIndexed { i, q -> cardItems(base, i, q) }
        val users = listOfNotNull(turn.userText.takeIf(String::isNotBlank)?.let { ThreadItem.User("$base-u0", it) }) + middle
        // 同一账号别的设备上跑的、同步来时还没结局的一轮:本机没执行它,只说在哪台设备上,不算「没办成」
        if (turn.status == Conversation.ELSEWHERE) {
            val where = turn.elsewhere?.takeIf(String::isNotBlank)
            val line = where?.let { tr(R.string.chat_elsewhere_on, it) } ?: tr(R.string.chat_elsewhere)
            return users + ThreadItem.Answer("$base-e", line)
        }
        return users + ended(base, kind, t.places, answer, pending = kind == CapsuleKind.Cancelled && turn.runId in summarizing,
            paused = turn.status == Conversation.PAUSED, verdict = verdictLine)
    }

    /** 还没记进对话的一件:在进行时回答跟着写出来,等你回答、同意时是那一问,结束了和记下的一样。 */
    fun liveItems(r: CardRun, places: List<String>, summarizing: Set<String> = emptySet()): List<ThreadItem> {
        val run = r.run
        val base = run.runId?.let { "r$it" } ?: "l${run.key}"
        // 原话,再是进行中插的话(带着去向,和对话页同一套说法);插话之前已经说完的、被它打断的那段回复排在它前面。
        // 还没交给模型的插话排在正在写的回答后面(和对话页一样,见 steersAroundDraft)
        fun steer(n: SteerNote) = listOfNotNull(
            n.finished?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-f${n.id}", it) },
            n.interrupted?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-c${n.id}", it, cut = true) },
            ThreadItem.User("$base-s${n.id}", n.text, steerLabel(n.state)),
        )
        val (joined, waiting) = steersAroundDraft(run.steers)
        // 要你点的卡(提问的选项、花钱确认、接管)是来回里的一条:按提出的时刻夹在插的话中间,之后发的话排在它下面;
        // 还在等你的那张能点,有了结果的只读。位置和 key 前后不变。
        val content = if (run.state.isActive()) CapsuleCards.content(r) else null
        val cards = cards(base, run.exchange?.interactions.orEmpty(), content, run.key, run.stage)
        val user = listOfNotNull(run.goal.takeIf(String::isNotBlank)?.let { ThreadItem.User("$base-u0", it) }) + byTime(joined, cards, ::steer)
        val rest = when (val s = run.state) {
            is TaskState.Succeeded -> ended(base, CapsuleKind.Done, places, s.answer)
            is TaskState.Failed -> ended(base, CapsuleKind.Failed, places, s.reason)
            TaskState.Cancelled -> ended(base, CapsuleKind.Cancelled, places, "", pending = run.runId in summarizing, paused = run.paused)
            else -> {
                val note = if (places.isNotEmpty()) ThreadItem.Note("$base-n", appLine(places, r.kind), r.kind) else null
                val answer = when (val c = content) {
                    // 问的话和那张卡已经在上面(见 cards)
                    is CardContent.Question, is CardContent.Confirm, is CardContent.Takeover -> null
                    is CardContent.Held -> ThreadItem.Note("$base-a", c.why, r.kind)
                    else -> run.exchange?.draft?.takeIf(String::isNotBlank)
                        ?.let { ThreadItem.Answer("$base-a", it, streaming = true) }
                        // 还没写出字:说此刻在做什么(在 App 里时那一行已经说了)
                        ?: ThreadItem.Note("$base-a", r.line, r.kind).takeIf { note == null && r.line.isNotBlank() }
                }
                listOfNotNull(note, answer)
            }
        }
        return user + rest + waiting.flatMap(::steer)
    }

    /** 提问、花钱确认、接管这三种来回有卡。 */
    private val CARD_KINDS = setOf("ask", "confirm", "takeover")

    /** 一张卡在来回里占的几条:问的话一个气泡,再是卡本身;提问没给选项时没有卡(在输入框里回答)。[n] 是这一轮里第几张卡,key 据此不变。 */
    private fun cardItems(base: String, n: Int, q: Interaction, live: CardContent? = null, runKey: String = "", stage: Takeover.Stage = Takeover.Stage.None): List<ThreadItem> {
        // 自己抢屏记的那一行:一行小字,不是卡
        if (ai.xianhuang.agent.task.TakeoverNotes.isSelf(q)) return listOf(ThreadItem.Note("$base-q$n", ai.xianhuang.agent.task.TakeoverNotes.selfLine(q), CapsuleKind.HandedOver))
        if (q.kind !in CARD_KINDS) return emptyList()
        val text = when (live) {
            is CardContent.Question -> live.prompt
            is CardContent.Confirm -> live.title + "\n" + live.body
            is CardContent.Takeover -> listOf(live.need, live.body).filter(String::isNotBlank).joinToString("\n")
            else -> if (q.kind == "confirm") confirmText(q.question) else q.question
        }
        val hasCard = q.kind != "ask" || q.options.isNotEmpty()
        return listOfNotNull(
            text.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-qt$n", it) },
            if (hasCard) ThreadItem.Card("$base-q$n", q, runKey, live, stage) else null,
        )
    }

    /** 记下的花钱确认是「动作 · 对象 · …」:写回「要你同意：<动作>」和一行一个字段(和等你时那句同一种写法)。 */
    private fun confirmText(question: String): String {
        val (action, detail) = ai.xianhuang.agent.ui.DecidedAnswer.confirmParts(question)
        val known = ai.xianhuang.agent.core.risk.IrrevAction.entries.firstOrNull { it.name == action } ?: return question
        return listOfNotNull(tr(R.string.confirm_title, ai.xianhuang.agent.confirm.ConfirmationCopy.actionLabel(known)), detail).joinToString("\n")
    }

    /**
     * 进行中这一件的卡:记下的来回([asked])各一张,最后一张和此刻等你的事([live])同类、还开着时它就是能点的那张;
     * 来回还没记上(刚问出来)时补一张能点的,序号接在后面,记上后还是同一个 key。
     */
    internal fun cards(base: String, asked: List<Interaction>, live: CardContent?, runKey: String, stage: Takeover.Stage): List<Pair<Long, List<ThreadItem>>> {
        val list = asked.filter { it.kind in CARD_KINDS || ai.xianhuang.agent.task.TakeoverNotes.isSelf(it) }
        val kind = when (live) {
            is CardContent.Question -> "ask"
            is CardContent.Confirm -> "confirm"
            is CardContent.Takeover -> "takeover"
            else -> null
        }
        val last = list.lastOrNull()
        // 接管点了「我来操作」时已记下回答,但任务还停在接管上:还是能点的那张
        val open = kind != null && last != null && last.kind == kind && (last.answer == null || kind == "takeover")
        val out = list.mapIndexed { i, q -> q.at to cardItems(base, i, q, live.takeIf { open && i == list.lastIndex }, runKey, stage) }
        if (kind == null || open) return out
        val q = Interaction(kind, options = (live as? CardContent.Question)?.options.orEmpty())
        return out + (Long.MAX_VALUE to cardItems(base, list.size, q, live, runKey, stage))
    }

    /** 插的话和卡按时刻合成一列(同一时刻插的话在前);不知道时刻(0)的卡留在原来的先后上。 */
    private fun byTime(steers: List<SteerNote>, cards: List<Pair<Long, List<ThreadItem>>>, steer: (SteerNote) -> List<ThreadItem>): List<ThreadItem> {
        val out = ArrayList<ThreadItem>()
        var c = 0
        for (s in steers) {
            while (c < cards.size && cards[c].first < s.at) out += cards[c++].second
            out += steer(s)
        }
        while (c < cards.size) out += cards[c++].second
        return out
    }

    /**
     * 结束的一轮:操作过 App 时那一行(纯聊天只在没办成、停了时有一行),再是回答全文。
     * [pending] 时停止后的交代还在写:那一行下面一行「正在整理已做的事…」。
     */
    /** 判定给胶囊那一行的说法;办成、旧记录、紧急回退时为 null(照旧「办好了」)。 */
    internal fun verdictLine(v: ai.xianhuang.agent.ui.Verdict?, rawResult: String? = null): String? = when (v) {
        ai.xianhuang.agent.ui.Verdict.Checking -> tr(R.string.chat_verdict_checking)
        ai.xianhuang.agent.ui.Verdict.Unconfirmed -> tr(R.string.chat_verdict_unconfirmed)
        ai.xianhuang.agent.ui.Verdict.NotDone -> tr(R.string.chat_not_done)
        ai.xianhuang.agent.ui.Verdict.ExternalSource -> ai.xianhuang.agent.ui.VerdictView.externalSourceLine(rawResult)
        ai.xianhuang.agent.ui.Verdict.UserStopped -> tr(R.string.chat_verdict_user_stopped)
        else -> null
    }

    private fun ended(base: String, kind: CapsuleKind, places: List<String>, answer: String, pending: Boolean = false, paused: Boolean = false, verdict: String? = null): List<ThreadItem> {
        val line = when {
            paused -> tr(R.string.chat_paused)
            verdict != null -> if (places.isEmpty()) verdict
                else places.take(2).joinToString(tr(R.string.list_sep)) + (if (places.size > 2) tr(R.string.and_more) else "") + " · " + verdict
            places.isNotEmpty() -> appLine(places, kind)
            kind == CapsuleKind.Failed -> CapsuleCards.status(kind)
            kind == CapsuleKind.Cancelled -> CapsuleCards.status(kind)
            else -> null
        }
        val text = answer.trim()
        return listOfNotNull(
            line?.let { ThreadItem.Note("$base-n", it, kind) },
            if (pending && text.isEmpty()) ThreadItem.Note("$base-s", StatusCopy.STOP_SUMMARIZING, kind) else null,
            text.takeIf(String::isNotEmpty)?.let { ThreadItem.Answer("$base-a", it) },
        )
    }

    /** 操作过 App 的那一轮收成的一行:「✓ 微信、淘宝 · 办好了」「12306 · 没办成」;最多列两处。 */
    fun appLine(places: List<String>, kind: CapsuleKind): String {
        val where = places.take(2).joinToString(tr(R.string.list_sep)) + if (places.size > 2) tr(R.string.and_more) else ""
        val mark = if (kind == CapsuleKind.Done) "✓ " else ""
        return "$mark$where · ${CapsuleCards.status(kind)}"
    }

    /** 这一轮实际操作过的 App 和网站(活动的对象是包名或「网站 域名」的),按先后去重;包名换成 App 名。 */
    fun places(acts: List<RunEvent.Activity>, appLabel: (String) -> String): List<String> =
        acts.mapNotNull { a ->
            val t = a.target?.trim().orEmpty()
            when {
                t.startsWith(SITE_PREFIX) -> t.removePrefix(SITE_PREFIX).trim().ifEmpty { null }
                PACKAGE_NAME_RE.matches(t) -> appLabel(t)
                else -> null
            }
        }.distinct()

    /** 运行记录里网页那一屏的对象写成「网站 <域名>」。 */
    private const val SITE_PREFIX = "网站 "
}
