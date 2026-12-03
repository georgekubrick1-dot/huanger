package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.observation.tag
import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.replay.ReplayOutcome
import ai.xianhuang.agent.core.replay.Replayer
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.decision.Decider
import ai.xianhuang.agent.core.replay.SoftReplay
import ai.xianhuang.agent.core.replay.SoftResult
import ai.xianhuang.agent.core.uistate.interfaces
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private val REPLAY_SOURCE: String get() = Feedback["replay_source"]
private val REPLAY_SCREEN_HEADER: String get() = Feedback["replay_screen_header"]
private val REPLAY_NO_SCREEN: String get() = Feedback["replay_no_screen"]
/** 「滚出屏的字」在走完说明里的占位(拼好交还说明后换成那一段或空串)。 */
private const val PASSED_MARK = "\u0000passed\u0000"
/** 滚出屏的字最多抄这么多行、这么多字;单行长过 [MAX_PASSED_LINE] 的是正文不是条目,不抄。 */
private const val MAX_PASSED_LINES = 40
private const val MAX_PASSED_CHARS = 2_400
private const val MAX_PASSED_LINE = 160

/**
 * 经验回放:第一次模型调用之前,有合适的路线就先照着做,做完或对不上都交还模型;任务结束后按结局更新路线的计数。
 * 路线出了问题(匹配、读写路线)都不影响任务。每个任务开始时 [reset]。
 */
internal class RouteReplay(
    private val routes: RouteMatcher,
    private val tools: ToolDispatcher,
    private val gate: suspend () -> Unit,
    /** 对外显示回放进度(也是关卡等完之后恢复的状态)。 */
    private val show: (TaskState.Running) -> Unit,
    private val emit: (RunEvent) -> Unit,
    private val clock: () -> Long,
    /** 决策模型(软回放与影子比对用);关着时只照路线走。 */
    private val decider: Decider = Decider.NONE,
    /** 回放每读一屏的旁听(见 [Replayer] onScreen)。 */
    private val onScreen: (ai.xianhuang.agent.core.uistate.ScreenSnapshot) -> Unit = {},
    /** 回放认页按整屏固定文字打分(SpeedFlags.pageScore,见 [Replayer] score);默认关。 */
    private val pageScore: () -> Boolean = { false },
    /**
     * 交还时多说两件事(SpeedFlags.replayBrief,默认关):对不上时现在在哪一页、从这里能去哪、路线还剩哪几步;
     * 路线照原话填过值时,要求先在屏上核对这些值再作答。只加说明和两条记录,不多读屏、不多点。
     */
    private val brief: () -> Boolean = { false },
) {
    /** 本次任务回放过的路线与(照路线确定性走的那一段的)结果;路线的计数只按这一段算,软回放补上的不算路线自己走通。 */
    /** 路书分段取时每段可以各回放一条,所以是一组(不分段的任务至多一条,和以前一样)。 */
    private val replayed = mutableListOf<Pair<Route, ReplayOutcome>>()
    /** 影子档:交还时对同一屏问的决策模型,等主模型的下一步来比对。 */
    private var shadow: Deferred<SoftReplay.Shadow?>? = null

    fun reset() { replayed.clear(); dropShadow() }

    /** 不再等影子比对(任务结束时):还没回来的就不记了。 */
    fun dropShadow() { shadow?.cancel(); shadow = null; compared = false }

    /** 这次交还的影子已经拿去比过了。 */
    private var compared = false

    /**
     * 交还后主模型的第一个决定([verb]、[args];不带调用时 verb 为 null):和影子档的决策模型选择比对,记一条 [RunEvent.Decision]。
     * 不等决策模型:它回来时再记(任务结束前没回来就不记),不拖慢主流程。只比一次。
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun compareShadow(verb: Verb?, args: JsonObject?) {
        val d = shadow ?: return
        if (compared) return
        compared = true
        d.invokeOnCompletion { cause ->
            if (cause != null) return@invokeOnCompletion
            val s = try { d.getCompleted() } catch (e: Exception) { null } ?: return@invokeOnCompletion
            try { s.compare(SoftReplay.llmChoice(s.ask, verb, args)) } catch (e: Exception) { /* 记录失败不影响任务 */ }
        }
    }

    /** 交还时读屏用最近操作的那块屏的读元素工具(回放的路线落在哪块屏就读哪块)。 */
    private val dumpTool: String get() = tools.index.nameOf(Verb.ListElements, tools.surface)!!

    /**
     * 找路线并回放;回放过就把经过(做了哪几步、在哪对不上)和一份当前全量读屏交给模型,返回读屏里的前台 App。
     */
    /**
     * [packages]:路书分段取时只在这一段的 App 的路线里找([task] 是这一段的原话);不分段为 null。
     */
    suspend fun run(task: String, history: MutableList<Message>, executor: ActionExecutor, ctx: ContextBuilder, track: StepTrack,
        packages: Collection<String>? = null): Place? {
        val choice = try {
            withContext(Dispatchers.IO) { routes.choose(task, decider, packages) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        val total = choice.route.steps.size
        var running = TaskState.Running(0, REPLAY_NOTE, progress = RunProgress.Replay(1, total))
        show(running)
        val replayer = Replayer(
            tools, executor, gate = gate,
            sink = object : RunSink {
                override fun event(e: RunEvent) {
                    emit(e)
                    // 一步对上了就显示下一步
                    if (e is RunEvent.Replay && e.matched && e.step < e.total) {
                        running = running.copy(progress = RunProgress.Replay(e.step + 1, e.total))
                        show(running)
                    }
                }
                override fun media(mediaId: Int, png: ByteArray) = Unit
            },
            clock = clock,
            onScreen = onScreen,
            score = pageScore,
        )
        val first = replayer.run(choice)
        replayed += choice.route to first
        update(choice.route.id) { r ->
            when (first) {
                is ReplayOutcome.Diverged -> {
                    val misses = if (r.missStep == first.done) r.consecutiveMisses + 1 else 1
                    r.copy(consecutiveMisses = misses, missStep = first.done, disabled = r.disabled || misses >= ROUTE_MISSES_TO_DISABLE, lastUsedMs = clock())
                }
                else -> r.copy(lastUsedMs = clock())
            }
        }
        // 软回放(决策模型启用档):对不上、或走完了还没确认办成时,先在闭集候选里选几步;不可逆的一步照旧只交还
        val soft = SoftReplay(replayer, tools, executor, decider, gate, emitter(), clock)
        val softResult: SoftResult? = if (soft.executes && first !is ReplayOutcome.StoppedForConfirmation) {
            running = running.copy(note = SOFT_NOTE)
            show(running)
            soft.run(task, choice, first)
        } else null
        val out = softResult?.outcome ?: first
        val steps = choice.route.steps
        val doneLines = steps.take(out.done).mapIndexed { i, st -> "${i + 1}. ${Replayer.describe(st, choice.slots)}" }.joinToString("\n")
        val headBase = when (out) {
            // 走到了答案那一页、引擎按读法抄出了那一块(0.7.1.2 §3):模型直接按它回答,出处写页面 + 区域
            is ReplayOutcome.Completed -> out.read?.let { r ->
                Feedback.format("replay.completed_read", "total" to steps.size, "steps" to doneLines, "page" to (r.page ?: "-"),
                    "region" to (r.region ?: "-"), "texts" to r.texts.joinToString("\n") { "- $it" })
            } ?: Feedback.format("replay.completed", "total" to steps.size, "steps" to doneLines, "passed" to PASSED_MARK)
            is ReplayOutcome.Diverged -> {
                val error = out.error?.let { Feedback.format("replay.error_code", "code" to it) }.orEmpty()
                val next = if (out.executed) Feedback.format("replay.diverged_executed", "step" to (out.done + 1), "expected" to out.expected, "seen" to out.seen, "error" to error)
                else Feedback.format("replay.diverged_skipped", "step" to (out.done + 1), "expected" to out.expected, "seen" to out.seen, "error" to error)
                Feedback.format("replay.progress", "done" to out.done, "total" to steps.size, "steps" to doneLines.ifEmpty { Feedback["replay.no_steps"] }, "next" to next)
            }
            is ReplayOutcome.StoppedForConfirmation -> Feedback.format("replay.progress", "done" to out.done, "total" to steps.size, "steps" to doneLines.ifEmpty { Feedback["replay.no_steps"] },
                "next" to Feedback.format("replay.stopped", "step" to (out.done + 1), "action" to Replayer.describe(steps[out.done], choice.slots)))
        }
        val headSoft = softResult?.takeIf { it.steps.isNotEmpty() || it.claimedDone }?.let { r ->
            listOfNotNull(
                headBase,
                r.steps.takeIf { it.isNotEmpty() }?.let { st -> Feedback.format("replay.soft", "steps" to st.mapIndexed { i, x -> "${i + 1}. $x" }.joinToString("\n")) },
                Feedback["replay.soft_done"].takeIf { r.claimedDone },
            ).joinToString("\n")
        } ?: headBase
        // 当前全量读屏:模型从这里拿编号接着做;读不到就只交说明,任务照常继续
        val looked = try {
            tools.executeRead(Part.ToolCall("replay_handback", dumpTool, "{}"), 0).takeIf { it.content["ok"] == JsonPrimitive(true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val read = looked?.content
        // 路线末尾是滚动:滚动之前那几屏上、现在屏上已经看不到的字抄给模型(榜单的前几名常在这里),省得它滚回去重做
        val away = if (out is ReplayOutcome.Completed && read != null) scrolledAway(steps, out.done, replayer.passed, read) else emptyList()
        if (away.isNotEmpty()) emit(RunEvent.State(clock(), "replay_passed", "lines=${away.size} chars=${away.sumOf { it.length }}"))
        // 占位那一行换成抄下的那一段;没有可抄的就去掉这一行
        val passedText = away.takeIf { it.isNotEmpty() }?.let { Feedback.format("replay.passed", "texts" to it.joinToString("\n") { l -> "- $l" }) }
        val headFull = headSoft.split("\n").mapNotNull { if (it == PASSED_MARK) passedText else it }.joinToString("\n")
        val head = if (brief()) listOfNotNull(headFull, briefing(choice, out, read)).joinToString("\n\n") else headFull
        // 影子档:对交还的这一屏问一次决策模型(不执行、不等它),主模型给出下一步后比对
        if (read != null && out !is ReplayOutcome.Completed && soft.shadows) startShadow(soft, task, choice, out, read)
        if (read != null) {
            // 读屏做成一对工具调用与结果:裁剪和「模型看得到哪几屏」按读屏工具认它,各家接口对调用和结果的配对要求也都满足
            val id = "replay_handback"
            history += Message(Role.Assistant, listOf(Part.Text(Feedback.format("replay.handback", "head" to head, "note" to REPLAY_SCREEN_HEADER)), Part.ToolCall(id, dumpTool, "{}")), Author.Huanger)
            history += Message(Role.Tool, listOf(Part.ToolResult(id, read.toString(), isError = false, looked?.observations.orEmpty().map { it.tag })), Author.Huanger)
            // 能看图的主模型:交还时和动作之后一样看到此刻的画面
            tools.imageNow()?.let { (png, shotId) -> history += Message(Role.User, listOf(Part.Text(Feedback["action_frame_note"]), tools.modelImage(png, shotId)), Author.Huanger) }
        } else {
            history += ctx.notice(REPLAY_SOURCE, Feedback.format("replay.handback", "head" to head, "note" to REPLAY_NO_SCREEN))
        }
        // 交还之后的一步按恢复步算(大小模型分工时交给主模型)
        track.markRecovery()
        return looked?.place
    }

    /**
     * 路线末尾连着几步滚动时,滚动之前各屏上有、交还这一屏([read])上已经没有的字,按屏上顺序去重。
     * 销量榜、搜索结果的前几名常在滚动之前那一屏:模型只拿到最后一屏时会滚回去、重新排序(0.7.2.2 S23 淘宝托特包,多花 43 秒)。
     * 只读、只抄本次运行里引擎读到的屏;受保护的屏、密码框不抄;最多 [MAX_PASSED_LINES] 行、[MAX_PASSED_CHARS] 字。
     */
    private fun scrolledAway(steps: List<ai.xianhuang.agent.core.replay.RouteStep>, done: Int,
                             passed: List<Pair<Int, ai.xianhuang.agent.core.uistate.ScreenSnapshot>>, read: JsonObject): List<String> {
        var from = done
        while (from > 0 && tools.index[steps[from - 1].tool]?.verb == ai.xianhuang.agent.core.tool.Verb.Scroll) from--
        if (from == done) return emptyList()
        val now = (read["elements"] as? kotlinx.serialization.json.JsonArray).orEmpty()
            .mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull?.trim() }.toSet()
        val out = LinkedHashSet<String>()
        var chars = 0
        for ((i, snap) in passed) {
            if (i < from || i >= done || snap.protected) continue
            for (e in snap.elements) {
                val name = e.name.trim()
                if (e.secret || name.isEmpty() || name.length > MAX_PASSED_LINE || name in now || name in out) continue
                if (out.size >= MAX_PASSED_LINES || chars + name.length > MAX_PASSED_CHARS) return out.toList()
                out += name; chars += name.length
            }
        }
        return out.toList()
    }

    /** 交还说明里多出来的那一段(见 [brief]);没什么可说时为 null。[read] 是交还时那一份读屏,读不到为 null。 */
    private fun briefing(choice: ai.xianhuang.agent.core.replay.RouteChoice, out: ReplayOutcome, read: JsonObject?): String? {
        val steps = choice.route.steps
        val parts = mutableListOf<String>()
        if (out !is ReplayOutcome.Completed) {
            val snap = try {
                (read?.get("snapshotId") as? JsonPrimitive)?.contentOrNull?.let { id ->
                    tools.interfaces.snapshotFor(tools.declared(dumpTool), JsonObject(mapOf("snapshotId" to JsonPrimitive(id))))
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            val page = snap?.let { s -> runCatching { tools.ctx.config.routePages?.match(s) }.getOrNull() }
            val exits = runCatching { page?.exits.orEmpty() }.getOrDefault(emptyList()).take(MAX_EXITS)
            if (snap != null) {
                val app = snap.packageName ?: "an unknown app"
                parts += if (page != null) Feedback.format("replay.where_page", "name" to page.name, "page" to page.id, "app" to app)
                    else Feedback.format("replay.where_unknown", "app" to app)
                if (exits.isNotEmpty()) parts += Feedback.format("replay.where_exits", "exits" to exits.joinToString("; ") { "「${it.label}」 → ${it.to}" })
                // 这一页正好是路线后面某一步的起点(按卡片认):告诉模型路线从哪一步接得上
                page?.let { p -> steps.withIndex().firstOrNull { (i, st) -> i > out.done && st.page == p.id } }
                    ?.let { parts += Feedback.format("replay.where_route_step", "step" to (it.index + 1)) }
            }
            val ahead = steps.drop(out.done).take(MAX_AHEAD)
            if (ahead.isNotEmpty()) parts += Feedback.format("replay.route_ahead",
                "steps" to ahead.mapIndexed { i, st -> "${out.done + i + 1}. ${Replayer.describe(st, choice.slots)}" }.joinToString("\n"))
            emit(RunEvent.State(clock(), "replay_where", "page=${page?.id ?: "unknown"} exits=${exits.size} ahead=${ahead.size}"))
        }
        val filled = Replayer.filled(steps, out.done, choice.slots)
        if (filled.isNotEmpty()) {
            parts += Feedback.format("replay.verify", "values" to filled.joinToString(", ") { (v, how) -> "「$v」 ($how)" })
            emit(RunEvent.State(clock(), "replay_verify", "slots=${filled.size}"))
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private suspend fun startShadow(soft: SoftReplay, task: String, choice: ai.xianhuang.agent.core.replay.RouteChoice, out: ReplayOutcome, read: JsonObject) {
        val snap = try {
            (read["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let { id ->
                tools.interfaces.snapshotFor(tools.declared(dumpTool), JsonObject(mapOf("snapshotId" to JsonPrimitive(id))))
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return
        dropShadow()
        // 和主模型调用并行,不挂在任务的协程上(任务收尾不等它,见 dropShadow);任何失败都只是不记
        val ctx = currentCoroutineContext()
        // 立即开始(到第一次真的等网络为止是同步的),之后在任务的调度器上继续
        shadow = CoroutineScope(ctx.minusKey(Job) + SupervisorJob()).async(start = CoroutineStart.UNDISPATCHED) {
            try { soft.shadowAsk(task, choice, out, snap) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        }
    }

    private fun emitter() = object : RunSink {
        override fun event(e: RunEvent) = emit(e)
        override fun media(mediaId: Int, png: ByteArray) = Unit
    }

    /** 回放走完且这次运行算办成了([LearnGate],[outcome] 是交出回答后判的结局):成功计数 +1、清掉连续失误。 */
    suspend fun noteResult(end: TaskState, outcome: RunOutcome) {
        if (!LearnGate.done(end, outcome)) return
        for ((route, out) in replayed.toList()) {
            if (out !is ReplayOutcome.Completed) continue
            update(route.id) { it.copy(successes = it.successes + 1, consecutiveMisses = 0, missStep = null) }
        }
    }

    private suspend fun update(id: String, change: (Route) -> Route) {
        val store = routes.store
        try {
            // 读改写一次完成:并行的另一个任务同时改这条路线时计数不会丢
            withContext(Dispatchers.IO) { store.update(id, change) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 路线计数写不进去不影响任务
        }
    }

    companion object {
        /** 回放期间界面上这一步的说明。 */
        const val REPLAY_NOTE = "照以前走通的路线操作"
        /** 软回放期间界面上这一步的说明。 */
        const val SOFT_NOTE = "照以前走通的路线操作，页面有变化，正在对照"
        /** 同一步连续对不上这么多次就停用路线。 */
        const val ROUTE_MISSES_TO_DISABLE = 2
        /** 交还说明里最多列几条去向、几步没走的路线。 */
        const val MAX_EXITS = 6
        const val MAX_AHEAD = 5
    }
}
