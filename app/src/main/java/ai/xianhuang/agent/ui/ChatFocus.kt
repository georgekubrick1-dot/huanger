package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.BodyMessage

/**
 * 从晃儿通知、安排点进对话时要定位到哪条消息(纯逻辑,0.6.17)。
 *
 * 入口带的是「定位串」:用 `|` 隔开的几个候选,按先后试,第一个在对话里找得到的算数:
 * - `run:<运行编号>`:正文里 `runId` 等于它的那一轮。运行编号就是 `TaskRun.key`(= `Turn.runKey`、`RunSpec.id`、
 *   记下的事的 `AgendaItem.runId`、计划的 `TriggerDefinition.originRun`、结果通知的 `result:<key>` 去掉前缀);
 *   固定提醒送达那一轮是 `reminder:<计划编号>:<到点毫秒>`(见 `TriggerRuntime.deliverReminder`)。
 * - `trigger:<计划编号>`:这个计划最近一次送达的提醒(`reminder:<编号>:…`),没有就最近一次没跑成/结果待确认的那一轮
 *   (`schedule-failed:` / `schedule-uncertain:`)。
 *
 * - `event:<eventId>`:正文里的那一条(用户的话、晃儿的话都行)。
 * - `text:<原文>`:晃儿说过、含这段原文的最早那一条(提醒原文常被建它的那条回复原样引用:「到点时你会收到这句：「…」」)。
 * - `near:<毫秒>`:离这个时刻最近的晃儿那条,优先它之后 30 分钟内的第一条(旧条目没记来源那一轮时按创建时间兜底)。
 *
 * 那一轮里优先定位晃儿说的最后一段话(结果或提醒原文),没有就那一轮的开头那一行。都找不到为 null:调用方打开对话、
 * 停在末尾,并提示「原消息已不在」(0.7.2.1 chat-focus,不再静默)。
 *
 * 各入口一律用这里的拼法(0.7.2.1):提醒 [reminder]、计划 [plan]、记下的事 [agenda]、结果通知 [fromDelivery]。
 */
object ChatFocus {
    /** 拼一个定位串;空的候选丢掉,一个都没有为 null。 */
    fun of(vararg candidates: String?): String? =
        candidates.filterNotNull().map(String::trim).filter { it.isNotEmpty() && it.substringAfter(':', "").isNotBlank() }
            .distinct().joinToString("|").takeIf(String::isNotEmpty)

    fun run(id: String?): String? = id?.trim()?.takeIf(String::isNotEmpty)?.let { "run:$it" }
    fun trigger(id: String?): String? = id?.trim()?.takeIf(String::isNotEmpty)?.let { "trigger:$it" }
    fun event(id: String?): String? = id?.trim()?.takeIf(String::isNotEmpty)?.let { "event:$it" }
    /** 原文定位:去掉分隔符 `|`、压掉空白,取前 [TEXT_MAX] 个字。 */
    fun text(t: String?): String? = t?.let(::normText)?.take(TEXT_MAX)?.takeIf { it.length >= 2 }?.let { "text:$it" }
    fun near(atMs: Long?): String? = atMs?.takeIf { it > 0 }?.let { "near:$it" }

    /**
     * 晃儿通知里一条提醒(以及它的系统通知):先建它的那一轮([originRun]),再按提醒原文找建它时那条回复,
     * 再退到 0.6.17 前写进对话的送达轮、这个计划最近一次。
     */
    fun reminder(triggerId: String, atMs: Long, originRun: String?, text: String?): String? =
        of(run(originRun), text(text), run("reminder:$triggerId:$atMs"), trigger(triggerId))

    /** 安排里一条计划的「看对话」:建它的那一轮,再按提醒原文 / 目标原文,最后这个计划最近一次送达。 */
    fun plan(p: ai.xianhuang.agent.core.trigger.TriggerDefinition): String? =
        of(run(p.anchorRun()), text(p.reminderText), trigger(p.id))

    /** 一组计划(外卖跟进等):各成员建它的那一轮。 */
    fun plans(ps: List<ai.xianhuang.agent.core.trigger.TriggerDefinition>): String? =
        of(*(ps.map { run(it.anchorRun()) } + ps.map { trigger(it.id) }).toTypedArray())

    /** 记下的事:记它的那一轮;旧条目没有就按创建时间找最近的那条晃儿回复。 */
    fun agenda(runId: String?, createdAtMs: Long?): String? = of(run(runId), near(createdAtMs))

    /** 计划到点的那一个时段(`<计划编号>:<到点毫秒>`,见 `TriggerWindow.key`)送达/没跑成/结果待确认的那一轮。 */
    fun window(key: String): String? =
        of(run("reminder:$key"), run("schedule-failed:$key"), run("schedule-uncertain:$key"))

    /** 结果通知的投递编号(`result:<运行编号>`、`condition:<运行编号>`)→ 定位串;认不出为 null。 */
    fun fromDelivery(deliveryId: String?): String? {
        // 判定回写的那条(`result:<运行编号>:judged`,见 TaskService.JUDGED_SUFFIX)定位到同一轮
        val d = deliveryId?.removeSuffix(":judged") ?: return null
        for (prefix in listOf("result:", "condition:", "interrupted:")) if (d.startsWith(prefix)) return run(d.removePrefix(prefix))
        // 补送失败 / 结果不明的提示:套在原投递编号外面
        for (prefix in listOf("failed:", "uncertain:")) if (d.startsWith(prefix)) return fromDelivery(d.removePrefix(prefix))
        return null
    }

    /** 在显示的正文 [body](已按时间排好)里找 [focus] 指的那条消息的 eventId。 */
    fun eventId(body: List<BodyMessage>, focus: String?): String? {
        if (focus.isNullOrBlank()) return null
        for (candidate in focus.split('|')) {
            val kind = candidate.substringBefore(':', "")
            val value = candidate.substringAfter(':', "").trim()
            if (value.isEmpty()) continue
            when (kind) {
                "event" -> body.firstOrNull { it.eventId == value }?.let { return it.eventId }
                "text" -> body.firstOrNull { it.author != "user" && value in normText(it.text) }?.let { return it.eventId }
                "near" -> value.toLongOrNull()?.let { near(body, it) }?.let { return it.eventId }
            }
            val runs: List<BodyMessage> = when (kind) {
                "run" -> body.filter { it.runId == value }
                "trigger" -> latestRun(body, listOf("reminder:$value:")) ?: latestRun(body, listOf("schedule-failed:$value:", "schedule-uncertain:$value:")).orEmpty()
                else -> emptyList()
            }
            pick(runs)?.let { return it.eventId }
        }
        return null
    }

    /** [ChatJump.eventId] 以它开头时是对话页的行 key(不是正文),见 [rowOf]、`jumpKey`。 */
    const val ROW = "row:"

    /**
     * 正文里找不到时:[focus] 里 `run:` 指的那一轮在对话页的哪一行(`row:r<下标>`,每一轮都有的结尾那一行:结果、恢复按钮、卡片)。
     * [runs] 按对话页的轮次给 (runKey, runId)。找不到为 null。
     */
    fun rowOf(runs: List<Pair<String?, String?>>, focus: String?): String? {
        if (focus.isNullOrBlank()) return null
        for (candidate in focus.split('|')) {
            if (candidate.substringBefore(':', "") != "run") continue
            val value = candidate.substringAfter(':', "").trim().takeIf(String::isNotEmpty) ?: continue
            val i = runs.indexOfLast { (key, id) -> key == value || id == value }
            if (i >= 0) return "${ROW}r$i"
        }
        return null
    }

    private const val TEXT_MAX = 40
    private const val NEAR_AFTER_MS = 30 * 60_000L
    private fun normText(t: String) = t.replace('|', ' ').replace(Regex("\\s+"), "").trim()

    /** 旧条目按时间兜底:[atMs] 之后 30 分钟内晃儿的第一条(建它那一轮的回复),没有就离它最近的晃儿那条。 */
    private fun near(body: List<BodyMessage>, atMs: Long): BodyMessage? {
        val replies = body.filter { it.author == "assistant" }
        return replies.firstOrNull { it.atMs >= atMs && it.atMs - atMs <= NEAR_AFTER_MS }
            ?: replies.minByOrNull { kotlin.math.abs(it.atMs - atMs) }
    }

    /** runId 以某个前缀开头的几轮里最晚那一轮的全部消息;没有为 null。 */
    private fun latestRun(body: List<BodyMessage>, prefixes: List<String>): List<BodyMessage>? {
        val hits = body.filter { m -> prefixes.any { m.runId.startsWith(it) } }
        val run = hits.maxByOrNull { it.atMs }?.runId ?: return null
        return hits.filter { it.runId == run }
    }

    /** 一轮里定位哪条:晃儿最后说的那段,没有就最后一条(那一轮开头的用户话或「晃儿帮你主动跟进」那一行)。 */
    private fun pick(run: List<BodyMessage>): BodyMessage? =
        run.lastOrNull { it.author == "assistant" } ?: run.lastOrNull()
}
