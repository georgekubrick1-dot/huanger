package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.confirm.ConfirmationCopy
import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.core.privacy.Pii
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource

/**
 * 已经过去的一问(提问 / 花钱确认)在只读决策卡上怎么摆:选中了哪一项、「其他」和备注里写过什么。纯逻辑,单测见 DecidedAnswerTest。
 * 数据只来自记下的 [Interaction](刚提交、滚出再滚回、重进页面、杀进程重开、云同步回来的历史都是同一份),所以各条路径画出来一样。
 */
object DecidedAnswer {
    /** [picked] 选中的选项下标(没选、自由回答、没作答为 null);[other] 自由回答;[note] 备注。 */
    data class Shown(val picked: Int? = null, val other: String = "", val note: String = "") {
        val answered: Boolean get() = picked != null || other.isNotEmpty()
    }

    /** 花钱确认记下的两种回答(TaskRun.noteAnswer 写死的字,和界面语言无关)。 */
    const val CONFIRM_APPROVED = "同意这一次"
    const val CONFIRM_DECLINED = "不同意"
    /** 卡上选了「本次任务内都允许」(只有不花钱的删除给这一项,见 ConfirmationGate.taskWide)。 */
    const val CONFIRM_APPROVED_TASK = "本次任务内都允许"

    /**
     * 提问的回答:正好是某个选项就是选了它;是「选项 + 备注」([withNote] 拼出来的那种)就拆回选项和备注;
     * 其余是自由回答,原样放进「其他」。没回答(超时、任务被取消)什么都不选。
     */
    fun ask(options: List<String>, answer: String?, withNote: (String, String) -> String): Shown {
        val a = answer?.trim().orEmpty()
        if (a.isEmpty()) return Shown()
        options.indexOfFirst { it.trim() == a }.takeIf { it >= 0 }?.let { return Shown(picked = it) }
        options.forEachIndexed { i, o ->
            val parts = withNote(o.trim(), MARK).split(MARK)
            if (parts.size == 2 && parts[0].isNotEmpty() && a.startsWith(parts[0]) && a.endsWith(parts[1]) && a.length > parts[0].length + parts[1].length) {
                return Shown(picked = i, note = a.substring(parts[0].length, a.length - parts[1].length).trim())
            }
        }
        return Shown(other = a)
    }

    /** 花钱确认:同意是第一项「允许这一次」,不同意是第二项「拒绝」;没点(超时、被新的一次申报顶掉)都不选。 */
    fun confirm(answer: String?): Shown = when (answer?.trim()) {
        CONFIRM_APPROVED -> Shown(picked = 0)
        CONFIRM_DECLINED -> Shown(picked = 1)
        // 三项的卡(允许这一次 / 本次任务内都允许 / 拒绝)里的中间那项;已决定的卡按三项画(见 [confirmForTask])
        CONFIRM_APPROVED_TASK -> Shown(picked = 1)
        else -> Shown()
    }

    /** 已决定的确认卡要按三项画:回答是「本次任务内都允许」。 */
    fun confirmForTask(answer: String?): Boolean = answer?.trim() == CONFIRM_APPROVED_TASK

    /** 花钱确认记下的问题是「动作 · 对象 · 内容 · 金额 · App」:第一段是动作名,其余一行一个作说明。 */
    fun confirmParts(question: String): Pair<String, String?> {
        val parts = question.split(" · ").map(String::trim).filter(String::isNotEmpty)
        return parts.firstOrNull().orEmpty() to parts.drop(1).joinToString("\n").takeIf { it.isNotEmpty() }
    }

    /**
     * 决策卡的去向。只读卡只有两种样式(0.6.18):已决定(显示所选,返回 null)和作废(整张变灰、不能点,返回提示行的字)。
     * - `voided` 写「已作废」、`superseded` 写「已更新」;
     * - 运行已结束仍没作答的(新记录 `pending`、旧记录 state 为空且没有回答)并入作废,提示行写「已作废」,
     *   不再有「没有作答 · 已结束」的中间态;
     * - `chosen`,以及旧记录里有回答的,是已决定。
     * 按钮一律保留原来的文案(提交决定 / 稍后),见 [DecisionCardCopy.submitLabel]。只在这一问已经不在等你时调用([InteractionCard])。
     */
    fun closedLabel(q: Interaction, answered: Boolean = !q.answer.isNullOrBlank()): Int? = when (q.state) {
        "voided" -> R.string.decision_card_voided
        "superseded" -> R.string.decision_card_superseded
        "chosen" -> null
        else -> if (answered) null else R.string.decision_card_voided
    }

    private const val MARK = "\u0000"
}

/**
 * 对话流里一张要你点的卡(提问、花钱确认、接管)那一行画什么——所有这类卡共用的一层:
 * - [waiting](执行层还在等这一问,见 [ChatTimeline.pendingIndex])时画能点的那张([live]);
 * - 否则这一问已经有了结果(在卡上点了、在输入框里答了、任务停了 / 换了 / 超时 / 做完了):同一种卡的只读态——
 *   提问和花钱确认是 [DecidedCard],接管是 [AgentTakeoverCard] 的已处理态([takeoverPhase];还在接手中时仍可交回)。
 * 只读的卡不带任何回调,再点不会向任务交任何东西。行的位置和 key 由 bodyRows 定,不随状态变。
 */
@Composable
internal fun InteractionCard(
    q: Interaction,
    waiting: Boolean,
    taskName: String?,
    takeoverPhase: TakeoverCardModel.Phase = TakeoverCardModel.Phase.Handled,
    onTakeover: (TakeoverCardModel.Act) -> Unit = {},
    live: @Composable () -> Unit,
) {
    when {
        // 晃儿没发接管卡、你自己抢的屏:一行系统灰字,不画决策卡
        ai.xianhuang.agent.task.TakeoverNotes.isSelf(q) -> SelfTakeoverLine(q)
        waiting -> live()
        q.kind == "takeover" -> AgentTakeoverCard(
            DecisionCardCopy.kind(stringResource(R.string.decision_kind), stringResource(R.string.takeover_card_title)), Pii.maskPhones(q.question), takeoverPhase,
            onAct = { act -> if (takeoverPhase != TakeoverCardModel.Phase.Handled && takeoverPhase != TakeoverCardModel.Phase.Ended) onTakeover(act) },
        )
        // 询问卡(0.7.2.7):同一张卡只读,卡头仍是「询问」
        q.inquiry != null -> InquiryDecided(Pii.maskPhones(q.question), q.inquiry!!, q.answer, taskName,
            DecidedAnswer.closedLabel(q, q.answer != null)?.let { stringResource(it) })
        else -> DecidedCard(q, taskName)
    }
}

/**
 * 决定之后(或没作答就过去了)留在对话正文里的那张卡:和决定前是同一个 [DecisionCard]——同样的底板、选项框、按钮位置,
 * 只是只读:选中的那项照样高亮,别的选项不能再选,「提交决定」变成不可按的「已提交」。不再换成旧的问答气泡。
 * 没作答就结束、作废、被替换的卡整张变灰(作废样式),按钮保留原文案。
 * [q] 是记下的那一问(ask / confirm);[taskName] 同决定前类型行里的任务名。
 */
@Composable
internal fun DecidedCard(q: Interaction, taskName: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val kind = DecisionCardCopy.kind(stringResource(R.string.decision_kind), taskName, stringResource(R.string.decision_choose))
    val confirm = q.kind == "confirm"
    // 单个任务询问的 App 那张卡(ADR 0063):同一种只读卡,两项都不标推荐
    val appAsk = !confirm && AskFirstChoiceCopy.isAppAsk(q.options, stringResource(R.string.askfirst_app_agree), stringResource(R.string.askfirst_app_decline))
    val blockedAppAsk = !confirm && AskFirstChoiceCopy.isBlockedAppAsk(
        q.options,
        stringResource(R.string.appaccess_ask_allow),
        stringResource(R.string.appaccess_ask_decline),
        stringResource(R.string.appaccess_ask_allow_one),
        stringResource(R.string.appaccess_ask_allow_all),
        stringResource(R.string.appaccess_ask_cancel),
    )
    val askFirst = appAsk || !confirm && AskFirstChoiceCopy.isAskFirst(q.options, stringResource(R.string.askfirst_once), stringResource(R.string.askfirst_deny))
    val shown = remember(q) {
        if (confirm) DecidedAnswer.confirm(q.answer)
        else DecidedAnswer.ask(q.options, q.answer) { a, n -> context.getString(R.string.decision_answer_with_note, a, n) }
    }
    // 三种样式之二:已决定 / 作废(含运行结束仍没作答的),见 DecidedAnswer.closedLabel
    val closed = DecidedAnswer.closedLabel(q, shown.answered)?.let { stringResource(it) }
    val maskedQuestion = Pii.maskPhones(q.question)
    val item = if (confirm) {
        val (action, detail) = DecidedAnswer.confirmParts(maskedQuestion)
        val known = ai.xianhuang.agent.core.risk.IrrevAction.entries.firstOrNull { it.name == action }
        DecisionItem(
            kind = kind,
            question = known?.let { stringResource(R.string.confirm_title, ConfirmationCopy.actionLabel(it)) } ?: maskedQuestion,
            detail = detail.takeIf { known != null },
            options = ConfirmChoice.options(stringResource(R.string.chat_allow_once), stringResource(R.string.chat_refuse),
                if (DecidedAnswer.confirmForTask(q.answer)) stringResource(R.string.confirm_allow_task) else null),
            onPick = {}, onFree = {}, freeForm = false, readOnly = true, closedLabel = closed,
        )
    } else if (askFirst) {
        // 先问用户卡:和决定前同一种(标题、说明分开,推荐标记也一样,没有「其他」「稍后」)
        val (title, detail) = AskFirstChoiceCopy.split(maskedQuestion)
        DecisionItem(
            kind = kind, question = title, detail = detail,
            options = q.options.map(Pii::maskPhones).let { o -> if (appAsk) o else AskFirstChoiceCopy.shown(o) { stringResource(R.string.chat_option_recommended, it) } },
            onPick = {}, onFree = {}, freeForm = false, readOnly = true, closedLabel = closed,
        )
    } else DecisionItem(kind = kind, question = maskedQuestion, options = q.options.map(Pii::maskPhones), onPick = {}, onFree = {}, freeForm = !blockedAppAsk, readOnly = true, closedLabel = closed)
    val state = remember(shown) { DecisionCardState(setOfNotNull(shown.picked), shown.other, shown.note, false) }
    DecisionCard(listOf(item), modifier.testTag(if (askFirst) "askfirst-decided" else "interaction-${q.kind}"), states = listOf(state))
}
