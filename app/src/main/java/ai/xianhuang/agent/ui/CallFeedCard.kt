package ai.xianhuang.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.calls.CallFeed
import ai.xianhuang.agent.calls.CallFeedLine
import ai.xianhuang.agent.calls.CallLine
import ai.xianhuang.agent.calls.CallRecord
import ai.xianhuang.agent.calls.CallRuntime
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerCard
import ai.xianhuang.agent.ui.theme.HuangerTheme
import kotlinx.coroutines.delay

/**
 * 对话里的一张通话卡:正在打的那一通随说随显示双方的话(通话语言的原文,不翻译),打完后留在原处、内容换成通话记录里的转写。
 * [at] 是它在对话流里的时刻(拨出那一刻);[phase] 不为 null 表示还在打,[status] 是打完后的结果([CallRecord] 的状态)。
 */
internal data class CallCard(
    val id: String,
    val at: Long,
    val phase: CallRuntime.Phase?,
    val status: String?,
    val connectedAt: Long?,
    val durationSec: Long,
    val lines: List<CallFeedLine>,
) {
    val live: Boolean get() = phase != null
}

internal object CallCards {
    /** 打完的卡片默认只露前几行,点开看全。 */
    const val COLLAPSED_LINES = 4

    /**
     * 这个对话里要画的通话卡,按拨出时刻排。正在打的那一通([feed])在记录存下之前画实时的;记录一到就换成记录(同一个 id,同一个位置),
     * 不画两张。别的对话的电话不画。
     */
    fun of(conversationId: String?, feed: CallFeed?, records: List<CallRecord>): List<CallCard> {
        if (conversationId == null) return emptyList()
        val done = records.filter { it.conversationId == conversationId }.map {
            CallCard(it.id, it.startedAt, null, it.status, it.connectedAt, it.durationSec, it.transcript.map { l -> CallFeedLine(l.role, l.text) })
        }
        val live = feed?.takeIf { f -> f.conversationId == conversationId && done.none { it.id == f.id } }
            ?.let { CallCard(it.id, it.startedAt, it.phase, null, it.connectedAt, 0, it.lines) }
        return (done + listOfNotNull(live)).sortedBy { it.at }
    }

    /** 通话计时:分:秒。 */
    fun clock(seconds: Long): String = "%d:%02d".format(seconds.coerceAtLeast(0) / 60, seconds.coerceAtLeast(0) % 60)
}

@Composable
internal fun CallFeedCardRow(card: CallCard, statusLabel: (String) -> String, onHangup: () -> Unit, onTakeover: () -> Unit) {
    val c = HuangerTheme.colors
    HuangerCard(Modifier.padding(top = 8.dp, bottom = 12.dp).fillMaxWidth().testTag("call-feed-${if (card.live) "live" else "done"}")) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(if (card.phase == CallRuntime.Phase.Active) c.ok else if (card.live) c.warnSolid else c.ink3, CircleShape))
                Text(
                    when (card.phase) {
                        CallRuntime.Phase.Dialing -> stringResource(R.string.calls_notif_dialing)
                        CallRuntime.Phase.Ringing -> stringResource(R.string.calls_feed_ringing)
                        CallRuntime.Phase.Active -> stringResource(R.string.calls_feed_active)
                        CallRuntime.Phase.Ending -> stringResource(R.string.calls_notif_ending)
                        null -> stringResource(R.string.calls_feed_ended, statusLabel(card.status.orEmpty()))
                    },
                    Modifier.weight(1f), style = FeedTitle, color = c.ink,
                )
                CallClock(card)
            }
            var open by rememberSaveable(card.id) { mutableStateOf(false) }
            val shown = if (card.live || open) card.lines else card.lines.take(CallCards.COLLAPSED_LINES)
            shown.forEach { line ->
                Column(Modifier.padding(top = 10.dp).fillMaxWidth()) {
                    Text(
                        stringResource(if (line.role == CallLine.AI) R.string.calls_feed_speaker_ai else R.string.calls_detail_speaker_other),
                        style = FeedSpeaker, color = if (line.role == CallLine.AI) c.accent else c.ink3,
                    )
                    // 对方还在说的那一句灰显,定稿后变正常颜色
                    Text(if (line.final) line.text else line.text + " …", Modifier.padding(top = 2.dp), style = FeedText, color = if (line.final) c.ink else c.ink3)
                }
            }
            if (!card.live && card.lines.size > CallCards.COLLAPSED_LINES) {
                Text(
                    stringResource(if (open) R.string.calls_feed_less else R.string.calls_feed_more),
                    Modifier.padding(top = 10.dp).clickable { open = !open }.testTag("call-feed-toggle"), style = FeedSpeaker, color = c.accent,
                )
            }
            if (card.phase != null && card.phase != CallRuntime.Phase.Ending) {
                Row(Modifier.padding(top = 14.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HuangerButton(stringResource(R.string.calls_action_hangup), onHangup, Modifier.weight(1f).testTag("call-feed-hangup"),
                        kind = ButtonKind.Tonal, size = ButtonSize.Medium)
                    // 接通后才谈得上接过来自己说
                    if (card.phase == CallRuntime.Phase.Active) {
                        HuangerButton(stringResource(R.string.calls_action_takeover), onTakeover, Modifier.weight(1f).testTag("call-feed-takeover"),
                            kind = ButtonKind.Tonal, size = ButtonSize.Medium)
                    } else Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** 通话计时:接通后每秒走一格;打完显示通话时长;没接通不显示。 */
@Composable
private fun CallClock(card: CallCard) {
    val c = HuangerTheme.colors
    val connectedAt = card.connectedAt
    val seconds: Long? = when {
        !card.live -> card.durationSec.takeIf { connectedAt != null }
        connectedAt == null -> null
        else -> {
            var now by remember(card.id) { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(card.id, card.phase) {
                while (card.phase == CallRuntime.Phase.Active) { now = System.currentTimeMillis(); delay(500) }
            }
            (now - connectedAt) / 1000
        }
    }
    if (seconds != null) Text(CallCards.clock(seconds), style = FeedSpeaker, color = c.ink3)
}

private val FeedTitle = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
private val FeedSpeaker = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
private val FeedText = TextStyle(fontSize = 14.sp, lineHeight = 21.5.sp)
