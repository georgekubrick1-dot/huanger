package ai.xianhuang.agent.rn

import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.trigger.TriggerSnapshot
import ai.xianhuang.agent.ui.biz.ReminderFeed
import ai.xianhuang.agent.ui.biz.ReminderRow
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 桥上 `getDeliveredReminders` 给的东西(纯逻辑):本机晃儿定时提醒已送达的记录,写成 `[{triggerId, threadId, text, atMs}]`。
 * 晃友页「晃儿提醒」拿它和消息盒子合在一起(合并在 RN 的 `rn/src/pages/friends/reminders.ts`,规则同 `ReminderFeed.merge`)。
 *
 * 两个来源:
 * - 计划表里还在的(重复提醒):筛法同 [ReminderFeed.local];
 * - 对话里的送达记录:一次性提醒送达后会从计划表里删掉(`retireDeliveredOneShots`),只剩对话里
 *   `runId = "reminder:<triggerId>:<到点毫秒>"` 那一轮,从这里补回来,不然一次性提醒永远进不了「晃儿通知」。
 * 两边按 triggerId + 到点时间去重。
 */
object RnReminders {
    fun json(snapshot: TriggerSnapshot, history: Map<String, List<Turn>> = emptyMap(), notices: List<ReminderRow.Local> = emptyList()): String {
        // 0.6.17 起的提醒送达记在 PlanLedger(晃儿通知,不进对话),放最前,去重时它的 originRun 留下
        val rows = (notices + ReminderFeed.local(snapshot.triggers, snapshot.windows) + fromTurns(history)).distinctBy { it.key }
        return buildJsonArray {
            rows.forEach { r ->
                add(buildJsonObject {
                    put("triggerId", r.triggerId)
                    put("threadId", r.threadId)
                    put("text", r.text)
                    put("atMs", r.atMs)
                    r.originRun?.let { put("originRun", it) }
                })
            }
        }.toString()
    }

    /** 对话(id → 已结束的轮次)里的提醒送达轮;runId 读不懂、没有文字的跳过。 */
    fun fromTurns(history: Map<String, List<Turn>>): List<ReminderRow.Local> = history.flatMap { (threadId, turns) ->
        turns.mapNotNull { t ->
            val parts = t.runId?.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.split(':') ?: return@mapNotNull null
            if (parts.size < 2) return@mapNotNull null
            val atMs = parts.last().toLongOrNull() ?: return@mapNotNull null
            val triggerId = parts.dropLast(1).joinToString(":").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val text = t.outcome.takeIf(String::isNotBlank) ?: return@mapNotNull null
            ReminderRow.Local(triggerId, threadId, text, atMs)
        }
    }

    private const val PREFIX = "reminder:"
}
