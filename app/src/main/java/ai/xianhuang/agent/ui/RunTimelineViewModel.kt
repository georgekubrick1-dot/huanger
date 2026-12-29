package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.model.takeWhole
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.core.agent.FailureCode
import ai.xianhuang.agent.core.agent.FailureTexts
import ai.xianhuang.agent.core.privacy.Pii
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.core.record.merged
import ai.xianhuang.agent.record.RunRecordLink
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.core.run.RunStore as RunLedger
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import ai.xianhuang.agent.core.assembly.knownTools

enum class TagTone { Ok, Warn, Bad }

/** 时间线上的标签:守卫、核查、确认、接管、障碍的结论。 */
data class Tag(val text: String, val tone: TagTone)

/** 实际执行入口报出的活动;连续的读取可以合在一行,动作保持逐条可见。 */
data class TimelineActivity(
    val kind: String,
    val label: String,
    val target: String?,
    val effect: String?,
    val count: Int = 1,
    val obsIds: List<Int> = emptyList(),
    /** 给人看的说法「动作词 · 对象」(见 [step]),不带工具名、包名、编号。 */
    val text: String = label,
)

/** 已记录的耗时。批量/脚本的子动作包含在外层工具耗时里，只计一次。 */
data class StepTiming(
    val modelMs: Long? = null,
    val toolMs: Long? = null,
    val retryMs: Long = 0,
) {
    val totalMs: Long? get() = if (modelMs != null && toolMs != null) modelMs + toolMs else null
}

/**
 * 时间线的一行。[said] 是模型这一步说的话(截到 80 字),[tool] 是工具的中文说法,
 * [detail] 是参数里最能说明对象的那一个(记录里已脱敏,原样显示),[screenshotId] 是这一步存下的画面。
 */
data class TimelineStep(
    val step: Int,
    val said: String,
    val tool: String?,
    val detail: String?,
    val result: String?,
    val tags: List<Tag>,
    val screenshotId: Int?,
    val activities: List<TimelineActivity> = emptyList(),
    val timing: StepTiming = StepTiming(),
    /** 这一步开始做的时刻(毫秒):这一步第一次问模型发出去的时候;没有模型记录时取这一步最早一条事件的时刻。读不到为 null。 */
    val startedAt: Long? = null,
    /** 截短前的原话和对象;界面点「展开」时显示。没截短时和 [said]/[detail] 相同。 */
    val fullSaid: String = said,
    val fullDetail: String? = detail,
    /** 这一步所在那一段的运行记录(画面按它取);只有一段时为 null,用页面那一条。 */
    val recordId: String? = null,
    /** 并进来的那一段的第一步:那一段开始的时刻(界面在这一步上面写「晃儿帮你主动跟进 · 时刻」或「你接着说 · 时刻」);其余为 null。 */
    val stageStartedAt: Long? = null,
    /** 并进来的那一段是用户在同一个任务里接着说的(补充、回答、追加要求,0.6.16.1),不是晃儿自己发起的跟进。 */
    val stageByUser: Boolean = false,
    /**
     * 这一步做了什么:「调用工具 · 保存路线」「点击按钮 · 去结算」(见 [StepLine]);和吊顶的步骤列表同一套说法。
     * 有实际动作时按第一件动作写,没有时按模型调的工具写。
     */
    val title: String = "",
    /** 模型这一步调的工具(内部名,只用来定说法,不显示)。 */
    internal val toolName: String? = null,
    /** 这一步的调用没做成([result] 是具体说法);界面按它标红。 */
    val failed: Boolean = false,
)

data class TimelineHeader(
    val goal: String,
    val criteria: List<String>,
    val outcome: String,
    /** 这次运行还没结束:结局、核查、统计都还没写齐,页面按秒接着读(见 [RunTimelineScreen])。 */
    val running: Boolean = false,
    val verdict: String,
    val duration: String?,
    val modelCalls: Int,
    /** 这次运行的步数上限;不限制或旧记录为 null。 */
    val stepLimit: Int? = null,
    /** 用了几步(和 [stepLimit] 一起显示);步数用完后的最后一轮收尾记作第上限加一步,不算一步,所以不超过上限。 */
    val stepsUsed: Int = 0,
    val usedMemory: List<String> = emptyList(),
    /** 这次运行的小结;记录里没有开始事件时为 null(只显示用时)。 */
    val metrics: RunMetrics? = null,
    /** 这次运行是从同一账号别的设备同步来的:那台设备的名字(不知道为空串);本机的运行为 null。 */
    val elsewhere: String? = null,
)

sealed interface TimelineUi {
    data object Loading : TimelineUi
    /** 本机没有这次的记录;[reason] 说明为什么(入口一直在,点进来要说清楚)。 */
    data class Expired(val reason: RunRecordLink.Gone) : TimelineUi {
        val text: String get() = when (reason) {
            RunRecordLink.Gone.NoRun -> tr(R.string.timeline_gone_no_run)
            RunRecordLink.Gone.BeforeRecord -> tr(R.string.timeline_gone_before_record)
            RunRecordLink.Gone.Expired -> tr(R.string.timeline_expired)
            RunRecordLink.Gone.NotOnThisPhone -> tr(R.string.timeline_gone_not_here)
        }
    }

    /**
     * [earlier]:这一页第一段(用户最早发起的那一轮)的记录本机没有、后面接着说的几段还在时,第一段为什么没了
     * (旧对话隔了很久又接着说,最早那段超过存储上限被清理);页面照常显示还在的几段,在最早一步下面说明。
     */
    data class Ready(
        val header: TimelineHeader,
        val steps: List<TimelineStep>,
        val earlier: RunRecordLink.Gone? = null,
    ) : TimelineUi {
        val earlierText: String? get() = when (earlier) {
            RunRecordLink.Gone.Expired -> tr(R.string.timeline_earlier_cleared)
            RunRecordLink.Gone.NotOnThisPhone -> tr(R.string.timeline_earlier_not_here)
            else -> null
        }
    }
}

/** 一次运行的只读时间线。[load] 读盘,要在后台线程调。 */
class RunTimelineViewModel(
    private val store: RunStore,
    /** 对话里那一轮记的编号;多数就是记录编号,中断补记的一轮经 [ledger] 换成记录编号(见 [RunRecordLink])。 */
    private val turnRunId: String,
    private val toolLabels: ToolLabels = ToolLabels(knownTools()),
    /** 包名 → 手机上的 App 名(查不到原样返回,界面再按内置知识找,仍不写包名)。 */
    private val appLabel: (String) -> String = { it },
    private val resolveMemory: (List<String>) -> List<String> = { emptyList() },
    /**
     * 这次运行的任务此刻还在跑。没有结束记录、任务也不在了(进程被杀、记录写到一半)的运行算已结束,
     * 页面不为它一直按秒重读。
     */
    private val alive: (runId: String) -> Boolean = { false },
    /** 运行账本(`runs-v3.json`):中断补记那一轮的编号要靠它找回记录。 */
    private val ledger: RunLedger? = null,
    /**
     * 同属这一个「运行过程」的其余各段(并进这一轮的跟进、它们的条件检查,见 [RunGroups]),不含 [turnRunId] 自己;
     * 读的时候才问(跟进在后面才开始)。旧记录、没有跟进时为空,页面和以前一样。
     */
    private val stages: () -> List<String> = { emptyList() },
    /**
     * 这次运行是从同一账号别的设备同步来的副本:那台设备的名字(不知道为空串),本机的运行为 null(见 [RemoteRuns])。
     * 别的设备的记录本机没在跑,没有结束事件时也不算「进行中」,结局写「在另一台设备上运行」。
     */
    private val elsewhere: (runId: String) -> String? = { null },
) {
    /** 这次运行的详细记录编号。 */
    val runId: String = RunRecordLink.recordId(turnRunId, ledger)

    fun load(): TimelineUi {
        val summary = store.summary(runId)
        val events = store.events(runId)
        val later = runCatching { stages() }.getOrDefault(emptyList()).map { RunRecordLink.recordId(it, ledger) }.filter { it != runId }.distinct()
            .mapNotNull { id -> store.events(id).takeIf { it.isNotEmpty() }?.let { id to it } }
        if (summary != null || events.isNotEmpty()) return build(runId, summary, events, later, earlier = null)
        val why = RunRecordLink.whyGone(turnRunId, runId, ledger, store::clearedBefore)
        if (later.isEmpty()) return TimelineUi.Expired(why)
        // 第一段没了、接着说的几段还在:从还在的第一段开始照常显示,页面最底下说明更早的那段
        val (head, headEvents) = later.first()
        return build(head, store.summary(head), headEvents, later.drop(1), earlier = why)
    }

    /** 以 [runId] 这一段打头、[more] 各段接在后面的一页;[earlier] 见 [TimelineUi.Ready.earlier]。 */
    private fun build(
        runId: String,
        summary: ai.xianhuang.agent.core.record.RunSummary?,
        events: List<RunEvent>,
        more: List<Pair<String, List<RunEvent>>>,
        earlier: RunRecordLink.Gone?,
    ): TimelineUi {
        val started = events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()
        val ended = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()
        val startMs = summary?.startedAtMs ?: events.first().atMs
        val endMs = summary?.endedAtMs ?: ended?.atMs
        val metrics = RunMetrics.of(events, runId)
        val remote = elsewhere(runId)
        val header = TimelineHeader(
            // 手机号和对话里一样打码再显示(代打电话的任务,任务原话里就写着对方号码)
            goal = Pii.maskPhones(summary?.goal ?: started?.goal.orEmpty()),
            criteria = (summary?.criteria?.takeIf { it.isNotEmpty() }
                ?: events.filterIsInstance<RunEvent.Criteria>().lastOrNull()?.criteria.orEmpty()).map(Pii::maskPhones),
            outcome = elsewhereLabel(remote, ended == null && summary?.endedAtMs == null)
                ?: outcomeLabel(summary?.outcome ?: ended?.outcome,
                    summary?.judged ?: events.filterIsInstance<RunEvent.OutcomeJudged>().lastOrNull()?.outcome,
                    ended?.answerOrReason),
            // 结束事件或结束时间只要有一个就算跑完了;都没有时还要任务真在本机跑(别的设备同步来的不算),界面据此决定要不要按秒重读
            running = ended == null && summary?.endedAtMs == null && remote == null && alive(runId),
            elsewhere = remote,
            verdict = verdictLabel(summary?.verdict ?: events.filterIsInstance<RunEvent.Verifier>().lastOrNull()?.verdict),
            duration = endMs?.let { duration(it - startMs) },
            modelCalls = events.count { it is RunEvent.ModelReply },
            stepLimit = started?.stepLimit,
            stepsUsed = metrics?.steps?.let { n -> started?.stepLimit?.let { minOf(n, it) } ?: n } ?: 0,
            usedMemory = resolveMemory(events.filterIsInstance<RunEvent.MemoryUsed>().lastOrNull()?.ids.orEmpty()),
            metrics = metrics,
        )
        // 打头的不是页面那一条(那条已被清理)时:画面按这一段的记录取,第一步下面照样写「你接着说 · 时刻」
        fun headed(rows: List<TimelineStep>): List<TimelineStep> = if (earlier == null) rows else rows.mapIndexed { k, r ->
            if (r.recordId != null && r.recordId != runId) r
            else r.copy(recordId = runId, stageStartedAt = if (k == 0) events.first().atMs else r.stageStartedAt,
                stageByUser = if (k == 0) started?.origin == null else r.stageByUser)
        }
        if (more.isEmpty()) return TimelineUi.Ready(header, headed(steps(events, toolLabels, appLabel)), earlier)
        // 并进来的跟进:各段的步骤接着往下编号,小结、用时、次数是几段合起来的
        var offset = 0
        val all = (listOf(runId to events) + more).flatMapIndexed { i, (id, evs) ->
            val rows = steps(evs, toolLabels, appLabel)
            val base = offset
            offset += rows.maxOfOrNull { it.step } ?: 0
            // 用户接着说的那一段(运行开头记的来处是界面)和晃儿自己发起的跟进分开写
            val byUser = evs.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.let { it.origin == null } == true
            rows.mapIndexed { k, r -> r.copy(step = base + r.step, recordId = id, stageStartedAt = if (i > 0 && k == 0) evs.first().atMs else null,
                stageByUser = i > 0 && k == 0 && byUser) }
        }
        val parts = listOfNotNull(metrics) + more.mapNotNull { (id, evs) -> RunMetrics.of(evs, id) }
        val stillRunning = more.any { (id, evs) -> evs.none { it is RunEvent.TaskEnded } && elsewhere(id) == null && alive(id) }
        val lastEnd = more.last().second.let { evs -> evs.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.atMs }
        val merged = RunMetrics.merged(parts)
        return TimelineUi.Ready(header.copy(
            running = header.running || stillRunning,
            modelCalls = header.modelCalls + more.sumOf { (_, evs) -> evs.count { it is RunEvent.ModelReply } },
            stepsUsed = header.stepsUsed + more.sumOf { (id, evs) -> RunMetrics.of(evs, id)?.steps ?: 0 },
            duration = merged?.totalMs?.let(::duration) ?: lastEnd?.let { duration(it - startMs) } ?: header.duration,
            metrics = merged,
        ), headed(all), earlier)
    }

    /** 这一页包含的全部运行记录(第一段是 [runId]);上报、导出按这一组取。 */
    fun recordIds(): List<String> = (listOf(runId) + runCatching { stages() }.getOrDefault(emptyList()).map { RunRecordLink.recordId(it, ledger) }).distinct()

    fun screen(screenshotId: Int, recordId: String? = null): File? = store.screen(recordId ?: runId, screenshotId)

    /** 用量记录按这一页还在的第一段取(打头那段被清理时取接着说的那段)。 */
    fun usageLog(): String = store.usageLog(recordIds().firstOrNull { store.summary(it) != null } ?: runId)

    companion object {
        const val SAID_MAX = 80

        /** 按步号归组;没有步号的事件(核查、确认、接管、障碍)挂在它之前最近的一步上。 */
        internal fun steps(events: List<RunEvent>, labels: ToolLabels = ToolLabels(knownTools()), appLabel: (String) -> String = { it }): List<TimelineStep> {
            val rows = LinkedHashMap<Int, TimelineStep>()
            val modelTimes = mutableMapOf<Int, Long>()
            val retryTimes = mutableMapOf<Int, Long>()
            val toolTimes = mutableMapOf<Int, MutableList<RunEvent.ToolResult>>()
            val startTimes = mutableMapOf<Int, Long>()
            fun started(step: Int, at: Long) { if (at > 0) startTimes[step] = minOf(startTimes[step] ?: at, at) }
            var current: Int? = null
            fun at(step: Int) = rows.getOrPut(step) { TimelineStep(step, "", null, null, null, emptyList(), null) }.also { current = step }
            fun tag(t: Tag) { current?.let { s -> rows[s] = rows.getValue(s).let { it.copy(tags = it.tags + t) } } }
            for (e in events) when (e) {
                // 改派掉的轻量模型回复没执行,不进步骤;调用次数照算
                is RunEvent.ModelReply -> {
                    val elapsed = e.latencyMs.coerceAtLeast(0) + e.retryWaitMs.coerceAtLeast(0)
                    // 回复到手的时刻减去等它的时间,就是这一步开始问模型的时刻。带调用的回复 atMs 是执行完才记的,
                    // 所以优先用 repliedAtMs;旧记录没有它,退回 atMs(会比实际晚出操作那一段)
                    if (e.acted) started(e.step, (e.repliedAtMs ?: e.atMs) - elapsed)
                    if (elapsed > 0) modelTimes[e.step] = modelTimes.getOrDefault(e.step, 0) + elapsed
                    if (e.retryWaitMs > 0) retryTimes[e.step] = retryTimes.getOrDefault(e.step, 0) + e.retryWaitMs
                    if (e.acted) {
                        val row = at(e.step)
                        val said = listOf(row.said, e.text.trim()).filter { it.isNotEmpty() }.joinToString(" ")
                        rows[e.step] = row.copy(
                            said = said,
                            tool = e.tool?.let(labels::label) ?: row.tool,
                            toolName = e.tool ?: row.toolName,
                            detail = e.argsJson?.let(::detailOf) ?: row.detail,
                            fullDetail = e.argsJson?.let(::fullDetailOf) ?: row.fullDetail,
                        )
                    }
                }
                is RunEvent.ToolResult -> {
                    toolTimes.getOrPut(e.step) { mutableListOf() } += e
                    val row = at(e.step)
                    rows[e.step] = row.copy(
                        result = resultLabel(e.resultJson, e.changed),
                        failed = resultFailed(e.resultJson),
                        tags = row.tags + guardTags(e.resultJson),
                        screenshotId = row.screenshotId ?: e.screenshotId,
                    )
                }
                is RunEvent.Media -> at(e.step).let { rows[e.step] = it.copy(screenshotId = it.screenshotId ?: e.mediaId) }
                is RunEvent.Activity -> {
                    val row = at(e.step)
                    val next = TimelineActivity(e.kind, labels.label(e.label), e.target, e.effect, obsIds = e.obsIds,
                        text = labels.step(e.label, e.subject, e.target, appLabel, e.input).text)
                    val last = row.activities.lastOrNull()
                    val activities = if (e.kind == "observe" && last?.kind == "observe" && last.target == e.target) {
                        row.activities.dropLast(1) + last.copy(count = last.count + 1, obsIds = (last.obsIds + e.obsIds).distinct())
                    } else row.activities + next
                    rows[e.step] = row.copy(activities = activities)
                }
                is RunEvent.Verifier -> tag(verifierTag(e.verdict))
                is RunEvent.Confirmation -> tag(
                    when (e.decision) {
                        "approved", "reused" -> Tag(tr(R.string.tag_approved), TagTone.Ok)
                        "declined", "declined_before" -> Tag(tr(R.string.tag_declined), TagTone.Bad)
                        // 确认卡没人答(超时):不是用户不同意,说「确认超时，没有执行」
                        "timed_out" -> Tag(tr(R.string.tag_timed_out), TagTone.Warn)
                        else -> Tag(tr(R.string.tag_needs_ok), TagTone.Warn)
                    },
                )
                // 没送到用户手里的那次不标「接管」
                is RunEvent.Takeover -> if (e.outcome != "unavailable") tag(Tag(tr(R.string.tag_takeover), TagTone.Warn))
                is RunEvent.Barrier -> tag(Tag(tr(R.string.tag_barrier), TagTone.Warn))
                else -> Unit
            }
            // 应用访问卡片答过之后没执行的那一步(app_access_allowed / declined):卡片已经显示过选择,不再算成一步动作
            val cardOnly = toolTimes.filterValues { rs -> rs.isNotEmpty() && rs.all { CARD_ANSWER.containsMatchIn(it.resultJson) } }.keys
            // 写操作账本收尾时标成未确认的那几步(回答末尾说了「这一步没能确认」):这一步不写「生效」,和回答说法一致(0.7.3.3 对话 4e377dfc)
            val unconfirmedSteps = unconfirmedSteps(events)
            return rows.values.filterNot { it.step in cardOnly && it.activities.isEmpty() }.map { row ->
                val results = toolTimes[row.step].orEmpty()
                // do_steps 和复合工具也会记子动作;外层的 durationMs 已包含它们。
                val outer = results.filter { it.source == "model" && it.durationMs > 0 }
                val measured = (outer.ifEmpty { results.filter { it.durationMs > 0 } }).sumOf { it.durationMs }
                // 这一步做了什么:有实际动作按第一件写;没有时按模型调的工具写(包名换成 App 名,编号、坐标不写)
                val title = row.activities.firstOrNull()?.text ?: labels.step(row.toolName, target = row.fullDetail, appLabel = appLabel).text
                // 参数里的对象:只留人读得懂的(输入的字、搜索词);编号、坐标、包名不写,和说法里已有的不重复
                // 输入的字只按活动里记的写(普通框、最多 12 个字,见 ShownInput),不从调用参数里取:参数不知道是不是密码框
                val verb = labels.info(row.toolName ?: "")?.verb
                val typing = verb == ai.xianhuang.agent.core.tool.Verb.TypeText
                // 「请你处理」参数里的 reason 是内部原因码(login、other……),不是给人看的字:换成界面上已有的说法,没有说法的不写
                val handOver = verb == ai.xianhuang.agent.core.tool.Verb.HandToUser
                val readable = { d: String? ->
                    when {
                        typing -> null
                        handOver -> takeoverReasonShown(d)
                        else -> readableTarget(d, appLabel)?.takeIf { it !in title }
                    }
                }
                row.copy(
                    result = if (row.step in unconfirmedSteps && !row.failed) tr(R.string.effect_unconfirmed) else row.result,
                    said = clipSaid(Pii.maskPhones(row.said)),
                    fullSaid = Pii.maskPhones(row.said),
                    timing = StepTiming(modelTimes[row.step], measured.takeIf { it > 0 }, retryTimes[row.step] ?: 0),
                    startedAt = startTimes[row.step] ?: results.filter { it.atMs > 0 }.minOfOrNull { it.atMs - it.durationMs.coerceAtLeast(0) },
                    title = title,
                    detail = readable(row.detail),
                    fullDetail = readable(row.fullDetail),
                )
            }
        }

        /**
         * 写操作账本收尾快照([RunEvent.Effects],任务结束时记)里状态为未确认的那几笔所在的步。
         * 没有快照的旧记录、还在跑的运行为空,步骤结果照旧按工具结果写。
         */
        internal fun unconfirmedSteps(events: List<RunEvent>): Set<Int> =
            events.filterIsInstance<RunEvent.Effects>().lastOrNull()?.items.orEmpty()
                .filter { it.status == ai.xianhuang.agent.core.agent.EffectStatus.Unconfirmed.wire }.map { it.step }.toSet()

        /** 步骤下面那一行:开始的时刻(「14:03:27」,读不到不写)在前,后面是耗时。 */
        internal fun timingLine(s: TimelineStep, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
            listOfNotNull(s.startedAt?.let { startClock(it, zone) }, timingLabel(s.timing)).joinToString(" · ")

        internal fun startClock(atMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
            START_CLOCK.format(java.time.Instant.ofEpochMilli(atMs).atZone(zone))

        private val START_CLOCK = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")

        internal fun timingLabel(t: StepTiming): String {
            if (t.modelMs == null && t.toolMs == null) return tr(R.string.timing_unrecorded)
            return buildList {
                t.totalMs?.let { add(tr(R.string.timing_total, shortDuration(it))) }
                t.modelMs?.let { add(tr(R.string.timing_model, shortDuration(it))) }
                t.toolMs?.let { add(tr(R.string.timing_tool, shortDuration(it))) }
                if (t.retryMs > 0) add(tr(R.string.timing_retry, shortDuration(t.retryMs)))
            }.joinToString(" · ")
        }

        private fun shortDuration(ms: Long): String = when {
            ms < 1_000 -> tr(R.string.duration_ms, ms)
            ms < 60_000 -> tr(R.string.duration_seconds_decimal, "%.1f".format(java.util.Locale.ROOT, ms / 1_000.0))
            else -> duration(ms)
        }

        private fun clipSaid(s: String) = if (s.length <= SAID_MAX) s else s.takeWhole(SAID_MAX) + "…"

        // 按键名、滑动方向、元素编号只对模型有意义(英文、编号),不写给人看
        private val DETAIL_KEYS = listOf("text", "package", "query", "answer", "reason")

        /**
         * 「请你处理」那一步标题后面接的原因:[code] 是调用参数里的原因码(见 [ai.xianhuang.agent.core.tool.TAKEOVER_REASONS],
         * 旧说法先按 [ai.xianhuang.agent.core.tool.TAKEOVER_REASON_ALIASES] 换),换成接管卡用的那套说法(「登录」「付款」……)。
         * 「other」和认不出的码没有给人看的说法,返回 null,标题就只写「交给你处理」
         * (0.7.3.4 小米回归 mi-R2-37:标题是「交给你处理 · other」)。
         */
        internal fun takeoverReasonShown(code: String?): String? {
            val given = code?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return takeoverReasonLabel(ai.xianhuang.agent.core.tool.TAKEOVER_REASON_ALIASES[given] ?: given)?.let { tr(it) }
        }

        private fun detailOf(argsJson: String): String? = fullDetailOf(argsJson)?.let(::clipSaid)

        private fun fullDetailOf(argsJson: String): String? {
            val o = parse(argsJson) ?: return null
            return DETAIL_KEYS.firstNotNullOfOrNull { k -> (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } }
        }

        // 结果可能被截短成不合法的 JSON:ok / error 只按顶层键的写法找(元素文字里的引号是转义过的,不会误中)
        private val NOT_OK = Regex(""""ok"\s*:\s*false""")
        private val ERROR = Regex(""""error"\s*:\s*"([a-z_]+)"""")
        private val NOT_DONE = Regex(""""status"\s*:\s*"not_done"""")
        private val COMPLETED_ROW = Regex(""""status"\s*:\s*"completed"""")
        private val CARD_ANSWER = Regex(""""error"\s*:\s*"app_access_(allowed|declined)"""")
        private val TAKEOVER_REASON = Regex(""""reason"\s*:\s*"(takeover_skipped|takeover_timeout)"""")

        /** 结果顶层的 status(运行记录里 shadow 档挪进 f3 段的不算,影子档回看不变);解析不了为 null。 */
        private fun topStatus(json: String): String? = (parse(json)?.get("status") as? JsonPrimitive)?.takeIf { it.isString }?.content

        /** 这次调用没做成(界面按它标红,不按文字判断);比价里只是有子任务没办成的不算。 */
        internal fun resultFailed(json: String): Boolean =
            NOT_OK.containsMatchIn(json) && !(!ERROR.containsMatchIn(json) && NOT_DONE.containsMatchIn(json))

        internal fun resultLabel(json: String, changed: Boolean?): String = when {
            // 比价有平台没读到价、但至少两家比出了结果(读到价或明确无房/无价):比出来了,只是不全,写「部分完成」(0.7.3.2 对话 b2c4ef0c)
            NOT_OK.containsMatchIn(json) && !ERROR.containsMatchIn(json) && NOT_DONE.containsMatchIn(json) &&
                COMPLETED_ROW.findAll(json).count() >= 2 -> tr(R.string.effect_partial)
            // 比价有子任务没读到价格:写「没办成」,不写成出错,也不写成完成(0.6.14 RC1 K12s)
            NOT_OK.containsMatchIn(json) && !ERROR.containsMatchIn(json) && NOT_DONE.containsMatchIn(json) -> tr(R.string.result_not_done)
            // 没做成:按错误码说具体情况(界面变了、没找到、等了没反应),不写「出错」;认不出的码写「页面没按预期变化」
            // 「请你处理」被跳过、等到超时的结果没有 error,只有 reason:按它写,不落到「页面没按预期变化」
            NOT_OK.containsMatchIn(json) -> (ERROR.find(json) ?: TAKEOVER_REASON.find(json))?.groupValues?.get(1)
                .let { code -> code?.let { ERROR_LABELS[it] } ?: ChatCopy.failedLabel(code) }
            // F3/E B6:结果顶层带统一返回约定(f3.status_text=on 才给模型、才在顶层)的,派发了没核实写「已执行,待确认」,部分写「部分完成」
            changed != false && topStatus(json) == "dispatched" -> tr(R.string.effect_dispatched)
            changed != false && topStatus(json) == "partial" -> tr(R.string.effect_partial)
            changed == true -> tr(R.string.result_effective)
            changed == false -> tr(R.string.result_unchanged)
            else -> tr(R.string.result_completed)
        }

        private fun guardTags(json: String): List<Tag> = guardObjects(json).mapNotNull { o ->
            val severity = (o["severity"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val what = (o["code"] as? JsonPrimitive)?.contentOrNull?.let { GUARD_LABELS[it] }
            val head = if (severity == "stop") tr(R.string.guard_stop) else tr(R.string.guard_warn)
            Tag(if (what == null) head else tr(R.string.guard_with_what, head, what), if (severity == "stop") TagTone.Bad else TagTone.Warn)
        }

        /**
         * 结果里 guard 数组的每一项。完整的 JSON 直接解析;被截短时从 `"guard":[` 往后逐个取出完整的对象,
         * 截断处那个不完整的丢掉。
         */
        private fun guardObjects(json: String): List<JsonObject> {
            parse(json)?.let { o -> return (o["guard"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty() }
            val start = GUARD_START.findAll(json).lastOrNull()?.range?.last?.plus(1) ?: return emptyList()
            val out = mutableListOf<JsonObject>()
            var depth = 0
            var inString = false
            var escaped = false
            var from = -1
            for (i in start until json.length) {
                val c = json[i]
                when {
                    escaped -> escaped = false
                    inString -> if (c == '\\') escaped = true else if (c == '"') inString = false
                    c == '"' -> inString = true
                    c == '{' -> { if (depth == 0) from = i; depth++ }
                    c == '}' -> { depth--; if (depth == 0) parse(json.substring(from, i + 1))?.let(out::add) }
                    c == ']' && depth == 0 -> break
                }
            }
            return out
        }

        private val GUARD_START = Regex(""""guard"\s*:\s*\[""")

        private fun parse(s: String): JsonObject? = try {
            Json.parseToJsonElement(s) as? JsonObject
        } catch (e: SerializationException) {
            null
        }

        private val GUARD_LABELS get() = mapOf(
            "repeating_action" to tr(R.string.guard_repeating),
            "no_progress" to tr(R.string.guard_no_progress),
            "too_many_failures" to tr(R.string.guard_failures),
        )

        private val ERROR_LABELS get() = mapOf(
            "ref_expired" to tr(R.string.err_ref_expired),
            "no_app_open" to tr(R.string.err_no_app),
            "invalid_arguments" to tr(R.string.err_invalid_args),
            "operation_failed" to tr(R.string.err_op_failed),
            "unknown_tool" to tr(R.string.err_unknown_tool),
            "protected_content" to tr(R.string.err_protected),
            "confirmation_required" to tr(R.string.err_confirm_required),
            "confirmation_mismatch" to tr(R.string.err_confirm_mismatch),
            "confirmation_declined" to tr(R.string.err_confirm_declined),
            "confirmation_timed_out" to tr(R.string.err_confirm_timed_out),
            "action_not_applied" to tr(R.string.err_not_applied),
            "verification_failed" to tr(R.string.verify_failed),
            "parallel_tool_call_skipped" to tr(R.string.err_parallel_skipped),
            "screenshot_unavailable" to tr(R.string.err_no_screenshot),
            "display_capture_unavailable" to tr(R.string.err_no_screenshot),
            "vision_unavailable" to tr(R.string.err_vision),
            "payment_requires_takeover" to tr(R.string.err_payment),
            "finish_missing_evidence" to tr(R.string.err_no_evidence),
            "double_click_unsupported" to tr(R.string.err_double_click),
            "app_blocked" to tr(R.string.err_app_blocked),
            "app_access_unverified" to tr(R.string.err_app_unverified),
            "app_access_unavailable" to tr(R.string.err_app_unavailable),
            "app_access_protected" to tr(R.string.err_app_protected),
        )

        private fun verifierTag(verdict: String) = when (verdict) {
            "pass" -> Tag(tr(R.string.verify_passed), TagTone.Ok)
            "fail" -> Tag(tr(R.string.verify_failed), TagTone.Bad)
            else -> Tag(tr(R.string.verify_unverified), TagTone.Warn)
        }

        private fun verdictLabel(verdict: String?) = if (verdict == null) tr(R.string.verify_none) else verifierTag(verdict).text

        /**
         * 别的设备同步来的运行:还没有结局时写「在另一台设备上运行」(本机不知道它后来怎样);有结局时按结局写,另起一行注明来源。
         * 本机的运行([remote] 为 null)返回 null。
         */
        internal fun elsewhereLabel(remote: String?, unfinished: Boolean): String? = when {
            remote == null || !unfinished -> null
            remote.isBlank() -> tr(R.string.timeline_elsewhere)
            else -> tr(R.string.chat_elsewhere_on, remote)
        }

        /** [judged]:交出回答后判的结局;回答如实说没办成、只办了一部分的按它写。 */
        private fun outcomeLabel(outcome: String?, judged: String?, reason: String? = null) = when {
            // 没办成(0727 cmpcard):不只写「没有完成」,带上晃儿说的原因(被哪一步拦下、哪家要验证)
            outcome == "failed" && failedWhy(reason) != null -> tr(R.string.outcome_failed_why, failedWhy(reason)!!)
            outcome != "succeeded" && outcome != "unverified" -> outcomeLabel(outcome)
            judged == "partial" -> tr(R.string.outcome_partial)
            judged == "not_possible" -> tr(R.string.outcome_not_possible)
            // 看屏判定核不了对错(RunJudge):办完了,没能核实
            judged == "unverified" -> tr(R.string.outcome_unverified)
            else -> outcomeLabel(outcome)
        }

        /** 没办成的原因取第一句、至多 [WHY_MAX] 字;空的或只是占位为 null。 */
        internal fun failedWhy(reason: String?): String? {
            val first = reason?.trim()?.split('\n', '。', '！', '!')?.firstOrNull { it.isNotBlank() }?.trim() ?: return null
            if (first.isEmpty() || first in PLACEHOLDERS || first == FailureTexts.text(FailureCode.Cancelled) ||
                first == FailureTexts.text(FailureCode.Aborted)) return null
            return if (first.length > WHY_MAX) first.takeWhole(WHY_MAX) + "…" else first
        }
        private const val WHY_MAX = 40
        /** 取消、异常中断的结束说明不算原因;旧记录里是中文,新记录按当时的界面语言(见 [FailureTexts])。 */
        private val PLACEHOLDERS = setOf("已取消", "任务异常中断")

        private fun outcomeLabel(outcome: String?) = when (outcome) {
            "succeeded" -> tr(R.string.outcome_succeeded)
            "unverified" -> tr(R.string.outcome_unverified)
            "failed" -> tr(R.string.outcome_failed)
            "cancelled" -> tr(R.string.steer_cancelled)
            ai.xianhuang.agent.core.agent.Conversation.PAUSED -> tr(R.string.chat_paused)
            "error" -> tr(R.string.outcome_error)
            null -> tr(R.string.outcome_unfinished)
            else -> outcome
        }

        internal fun duration(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return if (s < 60) tr(R.string.duration_s, s) else tr(R.string.duration_m_s, s / 60, s % 60)
        }
    }
}
