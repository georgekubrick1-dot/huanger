package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource

/**
 * 「卡片规则」的共用一层(0.6.14.2):对话流里所有可交互卡都按同一套规矩画——
 * 1. 卡自己不滚动、按内容高(见 [DecisionCard]、[DecisionOption]);
 * 2. 有了结局后还是同一个组件,只读:已选项高亮、不能重选、按钮不能按([DecisionItem.readOnly]、[PausedCard] 的 enabled);
 * 3. 是否还有效看执行层/宿主对挂起请求的实际处置(提问看 [ChatTimeline.pendingIndex],密码箱看 Vault 正在等的那张,
 *    换任务看排队里那件还在不在),不在界面上猜;
 * 4. 位置由第一次出现的时刻定([CardRecord.at] / Interaction.at),之后不置底、不重排。
 */
internal object CardRules {
    /** 这张卡此刻能不能点:还开着([record] 没关上)且宿主仍在等它([stillWaiting])。 */
    fun live(record: CardRecord?, stillWaiting: Boolean): Boolean = stillWaiting && record?.closed != true
}

/**
 * 换任务卡(「做完当前再做 / 停掉当前去做这个」)按 [CardLedger] 画:排队里那件还在且没选过时能点,否则同一张卡只读,
 * 选过的那项高亮。
 */
@Composable
internal fun SwitchCardRow(record: CardRecord, live: Boolean, onPick: (Boolean) -> Unit, taskName: String? = null) {
    if (live) { SwitchCard(RelationAsk(record.id.removePrefix("switch-"), record.question), onPick, taskName); return }
    val options = SwitchChoice.options(
        stringResource(R.string.chat_option_recommended, stringResource(R.string.route_switch_later)),
        stringResource(R.string.route_switch_stop),
    )
    ReadOnlyDecision(
        DecisionItem(
            kind = DecisionCardCopy.kind(stringResource(R.string.decision_kind), taskName, stringResource(R.string.decision_choose)),
            question = stringResource(R.string.route_switch_title),
            detail = "「${ChatCopy.plainTitle(record.question).ifEmpty { record.question }}」",
            options = options, onPick = {}, onFree = {}, freeForm = false, readOnly = true,
        ),
        record.picked, Modifier.testTag("switch-ask-decided"),
    )
}

/** 断点继续卡已经点过(或已经有了后续):同一张卡只读,点过的那项高亮。 */
@Composable
internal fun RecoveryDecided(picked: Int?, taskName: String?, pausedDetail: String? = null) {
    val options = RecoveryChoice.options(
        stringResource(R.string.chat_option_recommended, stringResource(R.string.chat_resume_checkpoint)),
        stringResource(R.string.chat_restart_task),
    )
    ReadOnlyDecision(
        DecisionItem(
            kind = DecisionCardCopy.kind(stringResource(R.string.decision_kind), taskName, stringResource(R.string.decision_choose)),
            question = stringResource(if (pausedDetail != null) R.string.chat_paused_question else R.string.chat_recover_question),
            detail = pausedDetail,
            options = options, onPick = {}, onFree = {}, readOnly = true,
        ),
        picked, Modifier.testTag("recover-decided"),
    )
}

/** 一张只读的决策卡:[picked] 那项高亮(null 为没作答)。 */
@Composable
internal fun ReadOnlyDecision(item: DecisionItem, picked: Int?, modifier: Modifier = Modifier) {
    val state = remember(picked, item.options) { DecisionCardState(setOfNotNull(picked), "", "", false) }
    DecisionCard(listOf(item), modifier, states = listOf(state))
}
