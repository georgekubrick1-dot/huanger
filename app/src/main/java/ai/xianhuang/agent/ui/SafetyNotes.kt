package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.safety.SafetyMoments
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.task.SafetyState
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * 对话里的安全时刻和任务末尾的安全小结(0.7.0.1「更放心」)。
 *
 * - 安全时刻:付款页停下、不可逆操作被拦下、拒点领取类按钮时留一行轻提示(线条盾牌、灰字,不用红色、不用 emoji),
 *   每个任务最多两条(条数由 [SafetyMoments.Tally] 管)。不可逆操作那几行说的是「晃儿先停下，等你同意」,
 *   只在同意卡正挂着时显示:卡答过、到时作废或任务结束之后收掉(见 [SafetyCopy.shown])。
 * - 安全小结:这一轮结束、确实拦下过什么时,在结果末尾加一行「本次：…」;一件没有就不出现。
 *   只汇总已经数到的次数,不编造。
 */
object SafetyCopy {
    /** 一条安全时刻提示的文字;认不出的名字为 null(不显示)。不可逆操作按动作类型说(0.7.1:取消、删除不说「花钱」)。 */
    fun note(wire: String): String? {
        val m = SafetyMoments.Moment.of(wire) ?: return null
        return when (m.kind) {
            SafetyMoments.Kind.Payment -> tr(R.string.safety_moment_payment)
            SafetyMoments.Kind.Irreversible -> tr(noteRes(m.act))
            SafetyMoments.Kind.Claim -> tr(R.string.safety_moment_claim)
        }
    }

    /** 不可逆操作先停下那一行,按动作类型;认不出类型(旧记录)用不提花钱的通用说法。 */
    @androidx.annotation.StringRes
    fun noteRes(act: SafetyMoments.Act?): Int = when (act) {
        SafetyMoments.Act.Pay -> R.string.safety_moment_irreversible_pay
        SafetyMoments.Act.Cancel -> R.string.safety_moment_irreversible_cancel
        SafetyMoments.Act.Delete -> R.string.safety_moment_irreversible_delete
        SafetyMoments.Act.Send -> R.string.safety_moment_irreversible_send
        SafetyMoments.Act.Submit -> R.string.safety_moment_irreversible_submit
        SafetyMoments.Act.Call -> R.string.safety_moment_irreversible_call
        null -> R.string.safety_moment_irreversible
    }

    /** 一类的小结片段。 */
    fun part(kind: SafetyMoments.Kind, n: Int): String = part(SafetyMoments.Moment(kind), n)

    /** 一类的小结片段,不可逆操作按动作类型。 */
    fun part(m: SafetyMoments.Moment, n: Int): String = when (m.kind) {
        SafetyMoments.Kind.Payment -> tr(R.string.safety_summary_payment, n)
        SafetyMoments.Kind.Irreversible -> tr(summaryRes(m.act), n)
        SafetyMoments.Kind.Claim -> tr(R.string.safety_summary_claim, n)
    }

    @androidx.annotation.StringRes
    fun summaryRes(act: SafetyMoments.Act?): Int = when (act) {
        SafetyMoments.Act.Pay -> R.string.safety_summary_irreversible_pay
        SafetyMoments.Act.Cancel -> R.string.safety_summary_irreversible_cancel
        SafetyMoments.Act.Delete -> R.string.safety_summary_irreversible_delete
        SafetyMoments.Act.Send -> R.string.safety_summary_irreversible_send
        SafetyMoments.Act.Submit -> R.string.safety_summary_irreversible_submit
        SafetyMoments.Act.Call -> R.string.safety_summary_irreversible_call
        null -> R.string.safety_summary_irreversible
    }

    /** 「本次：1 次付款交给你｜1 次取消订单前先问你」;什么都没发生为 null。 */
    fun summary(counts: Map<String, Int>): String? {
        val parts = SafetyMoments.summaryOf(counts)
        if (parts.isEmpty()) return null
        return tr(R.string.safety_summary_head) + parts.joinToString(SEPARATOR) { (m, n) -> part(m, n) }
    }

    const val SEPARATOR = "｜"

    /**
     * 这一轮此刻该显示哪几条安全时刻提示(存下的名字,先后不变)。
     *
     * 不可逆操作那几行(「删除后找不回来，晃儿先停下，等你同意。」等)说的是此刻正停着等用户同意,
     * 只在这一轮还在进行([active])、同意卡正挂着时显示:确认卡那几类看 [confirmWaiting],电话先问卡看 [callWaiting]。
     * 卡答过、到时作废、任务结束之后这句话不成立,不再显示(0.7.3.4 真机 hn-D10:任务结束后回答下面还挂着这一行);
     * 之后又出卡等同意时照常再显示。付款交给你、没点领取那两行说的是已经发生的事,一直留着。
     */
    fun shown(notes: List<String>, active: Boolean, confirmWaiting: Boolean, callWaiting: Boolean): List<String> =
        notes.take(SafetyMoments.MAX_NOTES).filter { wire ->
            val m = SafetyMoments.Moment.of(wire)
            when {
                m?.kind != SafetyMoments.Kind.Irreversible -> true
                m.act == SafetyMoments.Act.Call -> active && callWaiting
                else -> active && confirmWaiting
            }
        }

    /** [shown] 的条件从这一轮的状态里读:确认卡挂着 = 状态是等同意;电话先问卡挂着 = 状态是先问卡在等回答。 */
    fun shown(ex: Exchange): List<String> {
        val status = ex.status
        return shown(ex.safety.notes, status.isActive(),
            confirmWaiting = status is ExchangeStatus.NeedsConfirmation,
            callWaiting = status is ExchangeStatus.NeedsInput && status.confirm)
    }
}

/** 这一轮的安全时刻提示(在跑时也显示;不可逆操作「等你同意」那几行只在还成立时显示,见 [SafetyCopy.shown])。 */
internal fun LazyListScope.safetyMomentRows(index: Int, ex: Exchange) {
    SafetyCopy.shown(ex).forEachIndexed { i, wire ->
        val text = SafetyCopy.note(wire) ?: return@forEachIndexed
        item("sm$index-$wire-$i") { SafetyLine(text, Modifier.testTag("safety-moment")) }
    }
}

/** 这一轮结束后结果末尾的安全小结;没发生过什么不出现。 */
internal fun LazyListScope.safetySummaryRow(index: Int, ex: Exchange) {
    if (ex.status.isActive()) return
    val text = SafetyCopy.summary(ex.safety.counts) ?: return
    item("ss$index") { SafetyLine(text, Modifier.testTag("safety-summary")) }
}

/** 一行轻提示:线条盾牌 + 灰色小字。 */
@Composable
fun SafetyLine(text: String, modifier: Modifier = Modifier) {
    val c = HuangerTheme.colors
    Row(
        modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 6.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(HuangerIcons.Shield, null, Modifier.padding(top = 1.dp).size(14.dp), tint = c.ink3)
        Text(text, Modifier.weight(1f), style = HuangerType.Hint, color = c.ink3)
    }
}

/** 截图测试用:几行放在一起。 */
@Composable
internal fun SafetyLines(lines: List<String>) {
    Column { lines.forEach { SafetyLine(it) } }
}
