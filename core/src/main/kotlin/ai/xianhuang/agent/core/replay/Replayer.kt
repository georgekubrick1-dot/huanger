package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.run.SKIPPED_FOR_NEW_MESSAGE
import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.interfaces
import ai.xianhuang.agent.core.tool.ToolDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.hypot
import ai.xianhuang.agent.core.tool.Verb

sealed interface ReplayOutcome {
    /** 走完(或核对通过)的步数。 */
    val done: Int

    /** [read]:路线带读法([Route.readAt])且走到了答案那一页时,引擎按读法抄出的那块文字。 */
    data class Completed(override val done: Int, val read: RouteRead? = null) : ReplayOutcome
    /**
     * [executed]:第 done+1 步真的执行了(界面可能已经动过);执行前就被拒的(参数、链接、编号过期、App 被占等)为 false。
     * [error] 是那一步工具结果的错误码,交还时一并告诉模型。
     */
    data class Diverged(
        override val done: Int, val expected: String, val seen: String, val executed: Boolean = false, val error: String? = null,
        /** 因为环境原因没执行或没能判断(用户正用着这个 App、别的任务占着、读不到屏、页面一直在变……):不说明路线本身对不上。 */
        val blocked: Boolean = false,
    ) : ReplayOutcome
    /** 下一步是不可逆操作(或判不清),停在它之前交还模型走正常确认流程。 */
    data class StoppedForConfirmation(override val done: Int) : ReplayOutcome
}

/** 回放走到答案那一页时按 [ReadSpec] 抄出的文字:[page] 卡片 id(没有卡片为 null)、[region] 读的那一块(选择器源码,没写为 null 即卡片内容区)。 */
data class RouteRead(val page: String?, val region: String?, val texts: List<String>)

/**
 * 不调模型地照路线一步步做。每步:锁屏关卡 → 读屏 → 轻量核对(前台包名、动作前锚点、选择器唯一命中)→
 * 经 [ActionExecutor] 执行(守卫一有提示就停;不可逆或判不清都停,回放从不认为用户已同意)→ 核对动作后的变化。
 * 任何一处对不上就停,交还模型。输入的字只来自路线里的固定文字和本次原话里的槽值。
 */
class Replayer(
    private val tools: ToolDispatcher,
    private val executor: ActionExecutor,
    private val gate: suspend () -> Unit,
    private val sink: RunSink,
    private val clock: () -> Long = System::currentTimeMillis,
    /** 每读到一屏告诉调用方(引擎借此在回放经过的页上照规则流的 read 抄值;只读,不动手)。 */
    private val onScreen: (ScreenSnapshot) -> Unit = {},
    /** 认页面的眼睛(只认核对过的卡;档位为关、没接卡片为 null)。见 [RoutePageLens]。 */
    private val pages: () -> RoutePageLens? = { tools.ctx.config.routePages },
    /** 目标还没出来时短等(测试里换成虚拟时间)。 */
    private val pause: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    /**
     * 回放认页(开关 SpeedFlags.pageScore,默认关):没有卡片可认的页,按录制时记下的整屏固定文字打分([PageScore]),
     * 分数不够或和别的页分不开就按「不知道」交还,不猜。关着、或这一步没记整屏文字(老路线)时走老办法(3 段锚点中 2 段)。
     */
    private val score: () -> Boolean = { false },
    /** 每步动作的上限(P2,见 [STEP_TIMEOUT_MS]);测试里可以改短。 */
    private val stepTimeoutMs: Long = STEP_TIMEOUT_MS,
) {
    private var seq = 0
    /**
     * 做成了的每一步动手之前的那一屏(步号从 0 起,按先后)。路线末尾是滚动时,交还说明里把滚出屏的字抄给模型
     * (见 RouteReplay 的 scrolledAway);只读,不据此点任何东西。
     */
    internal val passed = mutableListOf<Pair<Int, ScreenSnapshot>>()
    /** 等开屏期间的「页面对不上」不记事件(等完仍对不上才记一次)。 */
    private var quietMismatch = false

    private fun pageOf(snap: ScreenSnapshot?): RoutePage? = runCatching { pages()?.match(snap) }.getOrNull()

    /** 从第 [from] 步(0 起)照路线做到底;前面的步视为已做(软回放重新对上路线后从这里接着走)。 */
    suspend fun run(choice: RouteChoice, from: Int = 0): ReplayOutcome {
        val total = choice.route.steps.size
        var i = from
        var waits = 0
        var lastSig: String? = null
        while (i < total) {
            resumeTo = null
            // 冷启动开屏、加载中:动作前页面对不上(还没动手)先等几次再认,等的那几次不记事件
            quietMismatch = waits < SETTLE_WAITS
            val out = step(choice, i, strict = true)
            quietMismatch = false
            val jump = resumeTo
            if (jump != null) { i = jump; waits = 0; lastSig = null; continue }
            if (out is ReplayOutcome.Diverged && !out.executed && settling(out.expected) && waits < SETTLE_WAITS) {
                // 断得便宜(P2):刚打开 App 的下一步,隔了一次等待、这一屏还和上次一字不差(而且有内容,不是开屏、白屏),
                // 是 App 停在了上次的页面(0.7.3.6 真机 155 次中断里 110 次断在这一步),再等也对不上:记一笔就交还,不把几次等待都等完。
                // 别的步照旧等满:打完字联想列表还没换掉时,前后两次读到的也是同一屏(滴滴 S2)
                val sig = screenSig?.takeIf { afterLaunch(choice.route.steps, i) }
                if (sig != null && sig == lastSig) {
                    lastUnknown?.let { emit(RunEvent.State(clock(), "replay_page_unknown", it)) }
                    emit(RunEvent.State(clock(), "replay_page_settled", "step ${i + 1} after ${waits} wait(s)"))
                    emit(RunEvent.Replay(clock(), choice.route.id, i + 1, total, false, Redactor.text(lastWhy)))
                    return out
                }
                lastSig = sig
                waits++
                pause(SETTLE_WAIT_MS); continue
            }
            if (out != null) return out
            i++; waits = 0; lastSig = null
        }
        return ReplayOutcome.Completed(total, readAt(choice.route))
    }

    /** 最近一次读到的「动作前这一屏」的记号(包名 + 全部字);字太少(开屏、白屏、加载中)为 null,不拿来判停稳。 */
    private var screenSig: String? = null
    /** 最近一次对不上的原因、打分认不准的分数(等待期间没记事件的那次,停稳交还时补记)。 */
    private var lastWhy: String = ""
    private var lastUnknown: String? = null

    /** 第 [i] 步是不是紧跟在打开 App 那一步后面。 */
    private fun afterLaunch(steps: List<RouteStep>, i: Int): Boolean =
        i > 0 && tools.index[steps[i - 1].tool]?.verb == Verb.LaunchApp

    private fun signature(snap: ScreenSnapshot): String? {
        val names = snap.elements.map { it.name.trim() }.filter { it.isNotEmpty() }
        if (names.distinct().size < SETTLED_MIN_TEXTS) return null
        return (snap.packageName ?: "") + "\u0001" + names.joinToString("\u0001")
    }

    /** 当前页对上的是后面第几步,从那里接着走(按页面中途接入);由 [step] 设、[run] 取。 */
    private var resumeTo: Int? = null

    /** 一次认页的结果:[by] 是按什么认的(card 卡片 / frame 整屏固定文字 / anchors 老办法的锚点),[result] 只有 frame 才有。 */
    private class Fit(val ok: Boolean, val by: String, val value: Double, val result: PageScore.Result? = null)

    /**
     * 第 [i] 步的「动作前这一页」对不对得上:有卡片 id 且认得出页时按卡片比;否则开着 [score] 且这一步记了整屏文字时按 [PageScore] 打分
     * (只有明确对上才算,「不知道」不算,而且锚点也要对上);再否则按锚点。
     */
    private fun fit(steps: List<RouteStep>, i: Int, snap: ScreenSnapshot, m: RoutePage?): Fit {
        val step = steps[i]
        if (step.page != null && m != null) return (m.id == step.page).let { Fit(it, "card", if (it) 1.0 else 0.0) }
        val ok = anchorsMatch(step, snap)
        // 打分明确对上、老办法的锚点也对上才认:开着只会比关着更严
        if (score()) PageScore.judge(steps, i, snap)?.let { return Fit(ok && it.verdict == PageScore.Verdict.Match, "frame", it.score, it) }
        return Fit(ok, "anchors", if (ok) 1.0 else 0.0)
    }

    /**
     * 按页面中途接入(0.7.1.2 §4):第 [i] 步对不上这一屏(或是打开已在前台的 App)时,往后找第一个「动作前这一页」对得上的步。
     * 跳过的那一段不能有打字(不然上次搜的结果页会被当成这次的);按锚点认的步要有至少 2 段锚点。找不到为 null。
     */
    private fun resumeAt(choice: RouteChoice, i: Int, snap: ScreenSnapshot, m: RoutePage?): Int? {
        val steps = choice.route.steps
        for (j in i + 1 until steps.size) {
            if (tools.index[steps[j - 1].tool]?.verb == Verb.TypeText) return null
            val st = steps[j]
            val ok = if (st.page != null && m != null) m.id == st.page
                // 记了整屏记号的步:中途接入除了锚点,还要打分明确对上(「不知道」不接)
                else st.before.texts.size >= 2 && anchorsMatch(st, snap) &&
                    (!score() || st.before.frame.isEmpty() || PageScore.judge(steps, j, snap)?.verdict == PageScore.Verdict.Match)
            if (ok) return j
        }
        return null
    }

    /** 走完路线后按读法抄答案那一块(答案页对得上时)。 */
    private suspend fun readAt(route: Route): RouteRead? {
        val spec = route.readAt ?: return null
        val snap = read() ?: return null
        val m = pageOf(snap)
        if (spec.page != null && m?.id != spec.page) return null
        if (spec.page == null && spec.anchors.texts.isNotEmpty() && !anchorsMatch(RouteStep("", "{}", null, spec.anchors, spec.anchors), snap)) return null
        // 按 region 抄;没写 region 时退回卡片内容区,再退回规则流在这页的 read
        val texts = m?.read(spec.region, snap).orEmpty()
        if (texts.isEmpty()) return null
        emit(RunEvent.State(clock(), "route_read", RunEvent.clip(Redactor.text("${spec.page ?: snap.packageName}: ${texts.joinToString(" | ")}"))))
        return RouteRead(spec.page, spec.region ?: m?.contentSource, texts)
    }

    /**
     * 只做第 [i] 步,不核对前台包名和动作前锚点(软回放里决策模型选了「路线下一步」时用):
     * 目标仍要唯一命中,动作仍经同一执行入口,动作后仍要看到变化。对上了为 null,否则同 [run] 的结局。
     */
    internal suspend fun runStep(choice: RouteChoice, i: Int): ReplayOutcome? = step(choice, i, strict = false)

    /**
     * 不执行,只看第 [i] 步在 [snap] 这一屏上做不做得了:[strict] 时和回放一样核对前台包名与动作前锚点,
     * 否则只看参数填得上、目标唯一命中(点击必须有目标)。
     */
    internal fun fits(choice: RouteChoice, i: Int, snap: ScreenSnapshot, strict: Boolean): Boolean {
        val step = choice.route.steps.getOrNull(i) ?: return false
        val verb = tools.index[step.tool]?.takeIf { it.routable }?.verb ?: return false
        if (snap.protected) return false
        val m = pageOf(snap)
        if (strict && !fit(choice.route.steps, i, snap, m).ok) return false
        if (m?.forbidden == true) return false
        if (build(step, choice.slots) == null) return false
        val target = m?.element(step.page, step.control) ?: step.target?.let { find(snap, it, choice.slots) ?: firstOfList(m, step) ?: return false }
        if (m?.controlOf(target)?.unsafe == true) return false
        return !(verb == Verb.Tap && target == null)
    }

    /** 第 [i] 步在 [snap] 上要点的元素(唯一命中时);没有目标或找不到为 null。 */
    internal fun target(choice: RouteChoice, i: Int, snap: ScreenSnapshot): UiElement? {
        val st = choice.route.steps.getOrNull(i) ?: return null
        val m = pageOf(snap)
        return m?.element(st.page, st.control) ?: st.target?.let { find(snap, it, choice.slots) } ?: firstOfList(m, st)
    }

    private fun anchorsMatch(step: RouteStep, snap: ScreenSnapshot): Boolean {
        step.before.packageName?.let { if (snap.packageName != it) return false }
        val names = snap.elements.map { it.name.trim() }.toSet()
        return step.before.texts.count { it in names } >= minOf(2, step.before.texts.size)
    }

    private suspend fun step(choice: RouteChoice, i: Int, strict: Boolean): ReplayOutcome? {
        val steps = choice.route.steps
        val total = steps.size
        val step = steps[i]
        fun event(i: Int, matched: Boolean, detail: String) =
            emit(RunEvent.Replay(clock(), choice.route.id, i + 1, total, matched, Redactor.text(detail)))
        fun diverged(why: String, seen: String, executed: Boolean = false, error: String? = null, blocked: Boolean = false): ReplayOutcome {
            lastWhy = why
            if (!(quietMismatch && settling(why))) event(i, false, why)
            return ReplayOutcome.Diverged(i, describe(step, choice.slots) + " ($why)", seen, executed, error, blocked)
        }
        val verb = tools.index[step.tool]?.takeIf { it.routable }?.verb ?: return diverged("not a replayable action", "")
        // 锁屏、被拿走时先等;等完再读屏,核对和执行都按等完之后的一屏(执行入口不再等第二次)
        try { gate() } catch (e: ai.xianhuang.agent.core.gate.TargetAppRestoreFailed) {
            return diverged("could not restore the target app", e.message.orEmpty(), error = ai.xianhuang.agent.core.gate.TargetAppRestoreFailed.CODE, blocked = true)
        }
        screenSig = null; lastUnknown = null
        var s0 = read() ?: return diverged("the screen could not be read", "", blocked = true)
        var m0 = pageOf(s0)
        // 页对上了、要点的目标还没出来(打完字联想列表还在加载):短等重读几次再判,别一下就交还
        var waits = 0
        while (waits < LOAD_RETRIES && !s0.protected && (step.target != null || step.control != null) && fit(steps, i, s0, m0).ok &&
            m0?.forbidden != true && targetOn(s0, m0, step, choice.slots) == null) {
            pause(LOAD_WAIT_MS)
            s0 = read() ?: break
            m0 = pageOf(s0)
            waits++
        }
        if (waits > 0) emit(RunEvent.State(clock(), "replay_wait_target", "step ${i + 1} waited ${waits * LOAD_WAIT_MS}ms"))
        val snap = s0
        screenSig = signature(snap)
        val m = m0
        if (snap.protected) return diverged("the page is protected", PROTECTED_SEEN)
        val seen = summary(snap)
        // 等过几次读到的仍在变(动画、跑马灯、直播一类):核对不上说明不了路线对不上,按环境原因算
        val moving = snap.changedDuringRead
        var fitted: Fit? = null
        if (strict) {
            // 打开的 App 已在前台、停在路线后面某一步的那一页(按卡片认):不再冷启动,直接从那一步接着走
            if (verb == Verb.LaunchApp && step.before.packageName == null && m != null) {
                val pkg = (parse(step.argsJson)?.get("package") as? JsonPrimitive)?.contentOrNull
                if (pkg == snap.packageName) resumeCardOnly(choice, i, snap, m)?.let { event(i, true, "resumed at step ${it + 1}: already on page ${m.id}"); resumeTo = it; return null }
            }
            val f = fit(steps, i, snap, m)
            if (!f.ok) {
                resumeAt(choice, i, snap, m)?.let { j -> event(i, true, "resumed at step ${j + 1}: the screen is on ${m?.id ?: "its page"}"); resumeTo = j; return null }
                step.before.packageName?.let { if (snap.packageName != it) return diverged("the foreground app is not $it", seen) }
                // 打分认不准(分数不够,或和这条路线里别的页分不开):不猜,记一条再按对不上交还;等开屏的那几次不记
                f.result?.takeIf { it.verdict == PageScore.Verdict.Unknown }?.let {
                    val detail = "step ${i + 1} score=${fmt(it.score)} second=${fmt(it.second)}"
                    if (quietMismatch) lastUnknown = detail else emit(RunEvent.State(clock(), "replay_page_unknown", detail))
                }
                return diverged(if (step.page != null && m != null) "the page is ${m.id}, not ${step.page}" else "the page before the action does not match", seen, blocked = moving)
            }
            fitted = f
        }
        // 规则的安全语义(§2):禁区页上一下都不点
        if (m?.forbidden == true) {
            event(i, false, "page ${m.id} is a no-tap page (payment / call / compose), handed back to the model")
            return ReplayOutcome.StoppedForConfirmation(i)
        }

        // 开着回放认页时,对上的那一步在事件里多带分数和按什么认的(不核对页面的单步没有)
        val how = fitted?.takeIf { score() }?.let { " score=${fmt(it.value)} by=${it.by}" }.orEmpty()
        val args = build(step, choice.slots) ?: return diverged("the slots in the arguments cannot be filled", seen)
        // 控件先按卡片当前的选择器找(卡片升级后老路书跟上),找不到再用录制时的选择器(找不到时换着特征再找,见 relaxed)
        foundBy = null
        val target = m?.element(step.page, step.control) ?: step.target?.let { sel ->
            find(snap, sel, choice.slots) ?: firstOfList(m, step) ?: return diverged("the target element is not unique or not found", seen, blocked = moving)
        }
        val by = foundBy?.let { " found_by=$it" }.orEmpty()
        // 禁点、提交类、不可逆类卡片控件:不由路书点,交还模型
        m?.controlOf(target)?.takeIf { it.unsafe }?.let { c ->
            event(i, false, "control ${c.name} on ${m.id} is ${if (c.deny) "denied" else c.risk}, handed back to the model")
            return ReplayOutcome.StoppedForConfirmation(i)
        }
        if (verb == Verb.Tap && target == null) return diverged("the tap has no target to check", seen)
        // 链接只开参考资料里此刻还在的:资料改过,路线里记着的链接就不再放行
        if (verb == Verb.OpenLink) {
            fun arg(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull
            if (!tools.linkAllowed(arg("action"), arg("uri"), arg("package"))) return diverged("the link is no longer in the reference material", seen)
        }
        val call = target?.let { JsonObject(args + mapOf("ref" to JsonPrimitive(it.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))) } ?: args

        val id = "replay-${++seq}"
        // 每步动作有上限(P2):到时还没做完就交还模型,这一下可能已经做了,模型先看屏
        val done = withTimeoutOrNull(stepTimeoutMs) { executor.run(Part.ToolCall(id, step.tool, call.toString()), Origin.Replay) }
        val ran = done ?: run {
            // 做到上限还没做完:此刻已在这一步要到的地方就接着走(见 arrived),不是才交还
            val now = tools.interfaces.peek()
            if (now == null || now.protected || !arrived(step, args, now))
                return diverged("the step did not finish within ${stepTimeoutMs / 1000} s", seen, executed = true, error = STEP_TIMEOUT)
            emit(RunEvent.State(clock(), "replay_step_slow", "step ${i + 1} ${step.tool} arrived by ${stepTimeoutMs}ms, still finishing"))
            passed += i to snap
            event(i, true, describe(step, choice.slots) + " (arrived before the step finished)" + how + by)
            return null
        }
        val out = when (val o = ran) {
            is ActionOutcome.Ran -> o
            // 被拒的这一步怎么办按拒绝码查登记表(P8):没登记的也交还模型,不抛异常
            is ActionOutcome.Refused -> when (val h = ReplayRefusals.of(o.code)) {
                ReplayRefusals.Handling.Confirm -> {
                    event(i, false, "irreversible action, handed back to the model for confirmation")
                    return ReplayOutcome.StoppedForConfirmation(i)
                }
                ReplayRefusals.Handling.AlreadyDone -> { event(i, true, describe(step, choice.slots) + " (already as wanted)" + how + by); return null }
                is ReplayRefusals.Handling.HandBack -> {
                    if (!ReplayRefusals.registered(o.code)) emit(RunEvent.State(clock(), "replay_refusal_unregistered", RunEvent.clip(o.code)))
                    // 用户刚接手过、屏变了:这一步没做,说明不了路线对不对(环境原因)
                    return diverged(h.why, seen, error = o.code.takeIf { h.withCode }, blocked = o.code == ai.xianhuang.agent.core.action.HandbackScreen.CODE)
                }
            }
            is ActionOutcome.Cancelled -> return diverged("cancelled", seen, blocked = true)
        }
        val exec = out.exec
        // 动作后只读一屏:路线锚点和「有没有出现预期文字」都用它
        val fresh = out.seen ?: tools.interfaces.peek()
        val effective = effectiveWrite(verb, exec.content)
        val now = fresh?.let { if (it.protected) PROTECTED_SEEN else summary(it) } ?: seen
        if (exec.outcome != null || !StatusRead.executed(exec.content)) {
            val error = (exec.content["error"] as? JsonPrimitive)?.contentOrNull
            val executed = exec.outcome != null || error !in NOT_EXECUTED
            return diverged("the action failed" + error?.let { ": $it" }.orEmpty(), now, executed = executed, error = error,
                blocked = !executed && error in BLOCKED_BEFORE)
        }
        val shown = fresh?.elements?.map { it.name.trim() }?.toSet().orEmpty()
        val landed = exec.content["changed"] == JsonPrimitive(true) || exec.content["verification"] == JsonPrimitive("match") ||
            (effective && verb in OPENS) ||
            step.after.texts.any { it in shown }
        if (!landed) return diverged("no expected change after the action", now, executed = true)
        passed += i to snap
        event(i, true, describe(step, choice.slots) + how + by)
        return null
    }

    /**
     * 一步做到上限([stepTimeoutMs])还没做完时,[snap] 是不是这一步要到的地方(P2,0.7.3.8 β):这一下多半已经做了,
     * 只是收尾(等开屏广告、等界面停稳)还没完,屏上已经到了就接着走,不交还。打开 App 看前台是不是那个 App;
     * 别的步卡片认得出就按卡片比动作后那一页,否则按动作后锚点 3 段中 2 段(没记锚点的不算到了)。
     * 0.7.3.7 R2 问题 4:6 次真回放 3 次断在第 1 步打开 App,交还时 App 已开在首页。
     */
    private fun arrived(step: RouteStep, args: JsonObject, snap: ScreenSnapshot): Boolean {
        if (tools.index[step.tool]?.verb == Verb.LaunchApp) {
            val pkg = (args["package"] as? JsonPrimitive)?.contentOrNull ?: return false
            return snap.packageName == pkg
        }
        step.toPage?.let { to -> pageOf(snap)?.let { return it.id == to } }
        val after = step.after
        if (after.texts.isEmpty()) return false
        after.packageName?.let { if (snap.packageName != it) return false }
        val names = snap.elements.map { it.name.trim() }.toSet()
        return after.texts.count { it in names } >= minOf(2, after.texts.size)
    }

    /** 第 [step] 步在这一屏上的目标(卡片控件优先,再录制时的选择器);找不到为 null。 */
    private fun targetOn(snap: ScreenSnapshot, m: RoutePage?, step: RouteStep, slots: List<String>): UiElement? =
        m?.element(step.page, step.control) ?: step.target?.let { find(snap, it, slots) } ?: firstOfList(m, step)

    /**
     * 老路书(录制时没认出列表控件、control 为空)点列表的那一步:这页规则流写明「取第一项」、
     * 而此刻第一项就在录制时点的位置附近(屏宽 15% 内)时,点它。录制的选择器不唯一时(无编号的列表行)靠这个接上。
     */
    private fun firstOfList(m: RoutePage?, step: RouteStep): UiElement? {
        if (step.control != null || step.page == null) return null
        val b = step.target?.bounds?.takeIf { it.size == 4 } ?: return null
        val e = m?.element(step.page, RoutePage.FIRST_OF_LIST) ?: return null
        return e.takeIf { it.bounds.size == 4 && hypot(cx(it.bounds) - cx(b), cy(it.bounds) - cy(b)) <= NEAR }
    }

    /** 只按卡片认的中途接入(打开已在前台的 App 时用)。 */
    private fun resumeCardOnly(choice: RouteChoice, i: Int, snap: ScreenSnapshot, m: RoutePage): Int? {
        val steps = choice.route.steps
        for (j in i + 1 until steps.size) {
            if (tools.index[steps[j - 1].tool]?.verb == Verb.TypeText) return null
            if (steps[j].page == m.id) return j
        }
        return null
    }

    private fun parse(s: String): JsonObject? = try { Json.parseToJsonElement(s) as? JsonObject } catch (e: Exception) { null }

    private fun fmt(v: Double): String = String.format(java.util.Locale.ROOT, "%.2f", v)

    /** 读路线此刻所在的那块屏;读不到为 null。 */
    internal suspend fun read(): ScreenSnapshot? = try {
        // 读路线此刻所在的那块屏(最近一步动作的那块)
        val dump = tools.index.nameOf(Verb.ListElements, tools.surface)!!
        // 只拿来核对页面:不认字(见 LeanStep)
        val r = kotlinx.coroutines.withContext(ai.xianhuang.agent.core.tool.LeanStep.ON) { tools.executeRead(Part.ToolCall("replay-read-${++seq}", dump, "{}"), 0) }
        (r.content["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let { tools.interfaces.snapshotFor(tools.declared(dump), JsonObject(mapOf("snapshotId" to JsonPrimitive(it)))) }
            ?.also { s -> runCatching { onScreen(s) } }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** 去掉编号;每个字符串参数里的 `{n}` 都换成槽值。槽号超出范围、或非字符串参数里带着槽,为 null。 */
    private fun build(step: RouteStep, slots: List<String>): JsonObject? {
        val o = try { Json.parseToJsonElement(step.argsJson) as? JsonObject } catch (e: Exception) { null } ?: return null
        val out = mutableMapOf<String, JsonElement>()
        for ((k, v) in o) {
            if (k == "ref" || k == "snapshotId" || k in ROUTE_NOTES) continue
            out[k] = when {
                v is JsonPrimitive && v.isString -> JsonPrimitive(fill(v.content, slots) ?: return null)
                SLOT.containsMatchIn(v.toString()) -> return null
                else -> v
            }
        }
        return JsonObject(out)
    }

    /**
     * 在当前屏里按选择器找唯一的目标。名字为空不比名字;`{n}` 先换成槽值。
     * 记录时唯一、现在却不止一个:页面已不是那时的样子(如列表里多了同名条目),不认。
     * 记录时就不唯一:取同序号的那个,且只有它离记录时的位置不超过屏宽 15% 才认。
     */
    private fun find(s: ScreenSnapshot, sel: Selector, slots: List<String>): UiElement? {
        val name = fill(sel.name, slots) ?: return null
        val same = s.elements.filter { it.role == sel.role && it.resourceId == sel.resourceId && (name.isEmpty() || it.name.trim() == name) }
        if (same.size == 1) return same.single()
        if (same.isEmpty()) return relaxed(s, sel, name)
        if (sel.uniqueAtRecord || sel.bounds.size != 4) return null
        fun near(e: UiElement) = e.bounds.size == 4 && hypot(cx(e.bounds) - cx(sel.bounds), cy(e.bounds) - cy(sel.bounds)) <= NEAR
        val pick = same.getOrNull(sel.ordinal)?.takeIf(::near) ?: return null
        return pick.takeIf { same.count(::near) == 1 }
    }

    /** 最近一次 [find] 是换着特征找到的:name(按名字)/ resource(按资源名 + 位置);照原样找到为 null。 */
    private var foundBy: String? = null

    /**
     * 录制时的选择器(角色 + 资源名 + 名字)在这一屏上一个都找不到时,换着特征再找一次(P2,App 小改版常常只改了其中一样):
     * - 名字(非空)和角色对上、资源名变了:唯一就认;不唯一时离录制位置屏宽 15% 内只有一个才认;
     * - 资源名(非空)和角色对上、名字变了:离录制位置屏宽 15% 内只有一个才认。名字里有槽值(按本次原话挑的那一项)的不这样认。
     * 只在一个都找不到时用(找到好几个说明页面变了样,照旧不认)。认出来的这一下照样经执行入口和守卫,动作后照样核对变化。
     */
    private fun relaxed(s: ScreenSnapshot, sel: Selector, name: String): UiElement? {
        fun near(e: UiElement) = sel.bounds.size == 4 && e.bounds.size == 4 && hypot(cx(e.bounds) - cx(sel.bounds), cy(e.bounds) - cy(sel.bounds)) <= NEAR
        if (name.isNotEmpty()) {
            val byName = s.elements.filter { it.role == sel.role && it.name.trim() == name }
            (byName.singleOrNull() ?: byName.filter(::near).singleOrNull())?.let { foundBy = "name"; return it }
        }
        val rid = sel.resourceId
        if (!rid.isNullOrEmpty() && !SLOT.containsMatchIn(sel.name)) {
            s.elements.filter { it.role == sel.role && it.resourceId == rid }.filter(::near).singleOrNull()?.let { foundBy = "resource"; return it }
        }
        return null
    }

    private fun cx(b: List<Int>) = (b[0] + b[2]) / 2.0
    private fun cy(b: List<Int>) = (b[1] + b[3]) / 2.0

    internal fun summary(s: ScreenSnapshot): String =
        "${s.packageName ?: "unknown app"}: " + s.elements.map { it.name.trim() }.filter { it.isNotEmpty() }.distinct().take(8).joinToString(", ")

    private fun emit(e: RunEvent) {
        try { sink.event(e) } catch (x: CancellationException) { throw x } catch (x: Exception) { /* 记录失败不影响回放 */ }
    }

    companion object {
        /** 这些错误在动作执行之前就拒了,界面没被动过。 */
        private val NOT_EXECUTED = setOf(
            "invalid_arguments", "unknown_tool", "invalid_link", "link_unresolved", "ref_expired", "app_in_use_by_other_task",
            "app_wait_would_deadlock", "app_wait_timed_out",
            "app_in_use_by_user", "app_not_found", "no_app_open", "confirmation_required", "batch_stopped", "keyboard_covered",
            SKIPPED_FOR_NEW_MESSAGE,
        )

        /** 其中属于环境原因的:App 正被用户或别的任务占着、动作前用户插了话。和「App 没装」「链接打不开」不同,换个时候多半就好了。 */
        private val BLOCKED_BEFORE = setOf(
            "app_in_use_by_user", "app_in_use_by_other_task", "app_wait_would_deadlock", "app_wait_timed_out", SKIPPED_FOR_NEW_MESSAGE,
        )

        /** 「这一屏不是动作前那一页」(卡片不对、锚点不对):开屏/加载中常见,可以等一会再认。受保护页不算。 */
        internal fun settling(why: String) = "the page before the action does not match" in why ||
            Regex("the page is (?!protected)\\S+, not ").containsMatchIn(why)
        /** 动作前页面对不上时先等几次(开屏、加载),每次 [SETTLE_WAIT_MS]。 */
        const val SETTLE_WAITS = 3
        const val SETTLE_WAIT_MS = 1_200L
        /** 目标没出来时最多再读几次、每次隔多久(合计 1.5s;滴滴打完字联想列表约 0.5–1s 才出来)。 */
        internal const val LOAD_RETRIES = 3
        internal const val LOAD_WAIT_MS = 500L

        /**
         * 每步动作(经执行入口做这一下,含动作后等画面稳定)的上限(P2):到时没做完就交还模型。0.7.3.6 真机回放每步中位 4.8 秒,
         * 最慢的一步 28 秒;模型驱动的一步也差不多,卡在一步上没有再等的价值。
         */
        const val STEP_TIMEOUT_MS = 8_000L
        /** 一步做超时交还时给模型的错误码。 */
        const val STEP_TIMEOUT = "replay_step_timeout"
        /** 一屏至少有这么多段不同的字,才拿「两次读到一模一样」判它停稳了(开屏、白屏、加载中的字少)。 */
        internal const val SETTLED_MIN_TEXTS = 3

        /** 屏宽 15%(0–999 坐标)。 */
        private const val NEAR = 150.0
        private const val PROTECTED_SEEN = "a protected page"
        private val SLOT = Regex("\\{(\\d+)\\}")

        /** 把 `{n}` 换成第 n 个槽值;槽号不存在为 null。 */
        internal fun fill(s: String, slots: List<String>): String? {
            var bad = false
            val out = SLOT.replace(s) { m -> slots.getOrNull(m.groupValues[1].toInt() - 1) ?: run { bad = true; "" } }
            return out.takeUnless { bad }
        }

        /** 给模型看的一步说明。 */
        /**
         * 前 [done] 步里照本次原话填进去的值(按第一次用到的先后,去重):输入的字记 typed,按名字点中的目标记 picked。
         * 交还时让模型在屏上核对这些值(开关 SpeedFlags.replayBrief),和规则流的 verify 一个用意。
         */
        fun filled(steps: List<RouteStep>, done: Int, slots: List<String>): List<Pair<String, String>> {
            val out = LinkedHashMap<String, String>()
            fun note(text: String?, how: String) {
                if (text == null) return
                SLOT.findAll(text).forEach { m -> slots.getOrNull(m.groupValues[1].toInt() - 1)?.takeIf { it.isNotBlank() }?.let { out.putIfAbsent(it, how) } }
            }
            for (st in steps.take(done)) {
                val o = try { Json.parseToJsonElement(st.argsJson) as? JsonObject } catch (e: Exception) { null }
                o?.values?.forEach { v -> (v as? JsonPrimitive)?.takeIf { it.isString }?.let { note(it.content, "typed") } }
                note(st.target?.name, "picked")
            }
            return out.map { it.key to it.value }
        }

        fun describe(step: RouteStep, slots: List<String>): String {
            val o = try { Json.parseToJsonElement(step.argsJson) as? JsonObject } catch (e: Exception) { null }
            val what = listOfNotNull(
                step.target?.name?.let { fill(it, slots) }?.takeIf { it.isNotEmpty() }?.let { "「$it」" },
                (o?.get("text") as? JsonPrimitive)?.contentOrNull?.let { fill(it, slots) }?.let { "type 「$it」" },
                (o?.get("package") as? JsonPrimitive)?.contentOrNull,
                (o?.get("direction") as? JsonPrimitive)?.contentOrNull,
                (o?.get("key") as? JsonPrimitive)?.contentOrNull,
            ).joinToString(" ")
            return if (what.isEmpty()) step.tool else "${step.tool} $what"
        }
    }
}
