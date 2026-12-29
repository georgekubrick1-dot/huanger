package ai.xianhuang.agent.core.eta

import ai.xianhuang.agent.core.agent.RunProgress
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.math.roundToLong

/**
 * 界面上写的估算。[shown] 为 null 时还没估出来(刚开始,在等任务说明)。
 * [waiting]:此刻停着等用户处理或在排队,只写步数,不写总时长(要等多久说不准)。
 */
data class EtaView(val shown: EtaShown?, val waiting: Boolean = false)

/**
 * 一次运行从头到尾的估算:吃运行事件([onEvent])和任务状态([onState]),给出界面上写的数([view])。
 *
 * - 什么时候估:任务说明写好时估一次(知道要不要动手、大概在哪个 App),头一次打开认识的 App 再估一次,之后每开始一步按
 *   「跑到这一步还没完的任务最后跑了多少步」重估;写出来的数没差多少就不换(见 [EtaShown.next])。
 * - 只是聊天、讲解的,或者任务说明没写好的,到第 2 步才写(多数一步就答完了)。
 * - 时间从用户发出这句话([startedAt])算起,和界面上的用时同一个起点;开工前的准备、等用户、排队算等掉的,
 *   不算进每步用时,只加在总时长上。
 * - 开局、每次换数、结束各记一条运行事件 [EVENT](只有数字),农场跑出来的拿去算界面上写的到底差多少。
 */
class EtaTracker(
    private val table: EtaTable,
    private val device: EtaDevice,
    private val startedAt: Long,
    private val clock: () -> Long = System::currentTimeMillis,
    private val record: (RunEvent.State) -> Unit = {},
    /** 办成了、之前写过估算:本机据此学一次(见 [EtaDevice.learn])。 */
    private val finished: (Done) -> Unit = {},
) {
    /** 办成的一次:原话、App、步数、干活用了多久。 */
    data class Done(val goal: String, val app: Int?, val steps: Int, val activeMs: Long)

    private var goal: String? = null
    private var app: Int? = null
    private var opened = false
    private var hint: String? = null
    /** 聊天、讲解,或者还不知道是不是:先不写。 */
    private var quiet = false
    private var specDone = false
    private var guess: EtaGuess? = null
    private var shown: EtaShown? = null
    private var changes = 0
    private var step = 0
    /** 这次运行从第几步开始数的(接着断点做时不是 1)。 */
    private var firstStep = 0
    /** 做完前几步时已经干了多久。 */
    private var doneMs = 0L
    private var waitedMs = 0L
    /** 从什么时候开始等的;在干活为 null。开工之前(连手机、读知识)也算等。 */
    private var waitingSince: Long? = startedAt
    private var ended = false

    /** 此刻界面上写的;不写估算为 null。 */
    @Volatile var view: EtaView? = null
        private set

    /** 此刻状态栏上写的总时长(毫秒);没写为 null。计划卡片上的「大概几分钟」用它,两处是同一个数。 */
    val totalMs: Long? get() = view?.shown?.ms

    @Synchronized fun onEvent(e: RunEvent) {
        if (ended) return
        when (e) {
            is RunEvent.TaskStarted -> {
                goal = e.goal
                resume()
                refresh()
            }
            is RunEvent.State -> when (e.name) {
                "task_spec" -> { specDone = true; readSpec(e.detail); quiet = quiet || e.detail == "deferred"; estimate() }
                "task_spec_fallback_intent" -> { quiet = e.detail == DISCUSS; refresh() }
                "task_spec_late", "task_spec_updated" -> { quiet = false; readSpec(e.detail); estimate() }
            }
            is RunEvent.Activity -> if (!opened) table.indexOf(e.target)?.let { opened = true; app = it; estimate() }
            is RunEvent.TaskEnded -> end(e.outcome)
            else -> Unit
        }
    }

    @Synchronized fun onState(s: TaskState) {
        if (ended || goal == null || s is TaskState.Terminal || s is TaskState.Idle) return
        val running = s as? TaskState.Running
        if (running == null || running.progress is RunProgress.WaitingForApp) {
            if (waitingSince == null) { waitingSince = clock(); refresh() }
            return
        }
        val waited = waitingSince != null
        resume()
        if (running.step > step) {
            if (step == 0) firstStep = running.step
            step = running.step
            doneMs = activeMs()
            if (step - firstStep >= 1) quiet = false
            // 说明一直没来(没有开这个能力、出了错):开始干活了就照原话估
            specDone = true
            if (guess == null) estimate() else refresh()
        } else if (waited) refresh()
    }

    private fun resume() {
        waitingSince?.let { waitedMs += clock() - it }
        waitingSince = null
    }

    private fun activeMs(): Long = (waitingSince ?: clock()) - startedAt - waitedMs

    private fun readSpec(detail: String) {
        val o = runCatching { Json.parseToJsonElement(detail) as? JsonObject }.getOrNull() ?: return
        fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
        quiet = text("intent") == DISCUSS
        hint = text("app_hint")
    }

    /** 重新找相近的题(知道得更多了:App、说明)。 */
    private fun estimate() {
        val g = goal ?: return
        if (!opened) app = table.appOf(g, hint)
        guess = device.guess(table, g, app)
        refresh()
    }

    /** 按此刻走到第几步、用了多久重估,够不同才换界面上的数。 */
    private fun refresh() {
        val g = guess
        if (!specDone) { view = EtaView(null, waitingSince != null); return }
        if (g == null || quiet) { view = null; return }
        val k = step.coerceAtLeast(1)
        val now = clock()
        // 停着等的这段也往后推,不然写着的总时长会被用时追上
        val waited = waitedMs + (waitingSince?.let { now - it } ?: 0L)
        val steps = table.totalSteps(g, k)
        val ms = waited + table.totalMs(g, steps, k, doneMs, if (step == 0) 0 else step - firstStep)
        val before = shown
        val next = EtaShown.next(before, steps, ms, k, now - startedAt)
        shown = next
        view = EtaView(next, waitingSince != null)
        if (before == next) return
        if (before != null) changes++
        note(if (before == null) "start" else "update") {
            put("table", table.revision)
            put("step", step)
            put("steps", next.steps)
            put("ms", next.ms - waited)
            put("sim", (g.similarity * 100).roundToLong() / 100.0)
            put("pace", (device.pace * 100).roundToLong() / 100.0)
        }
    }

    private fun end(outcome: String) {
        resume()
        ended = true
        view = null
        shown ?: return
        val active = activeMs()
        note("end") {
            put("table", table.revision)
            put("outcome", outcome)
            put("steps", step)
            put("ms", active)
            put("waitMs", waitedMs)
            put("changes", changes)
        }
        // 接着断点做的不是完整的一次,不学
        if (outcome == "succeeded" && step >= 1 && firstStep == 1 && active >= MIN_MS) finished(Done(goal.orEmpty(), app, step, active))
    }

    private fun note(phase: String, more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) =
        record(RunEvent.State(clock(), EVENT, buildJsonObject { put("phase", phase); more() }.toString()))

    companion object {
        /** 运行记录里的事件名;detail 是 JSON,`phase` 为 start / update / end。 */
        const val EVENT = "eta"
        private const val DISCUSS = "discuss"
        /** 太短的(秒回)不学。 */
        private const val MIN_MS = 3_000L
    }
}
