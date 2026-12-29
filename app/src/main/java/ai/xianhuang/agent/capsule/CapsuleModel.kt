package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.R
import ai.xianhuang.agent.cap.web.KeptPage
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.trPlural
import ai.xianhuang.agent.confirm.ConfirmationCopy
import ai.xianhuang.agent.core.agent.RunProgress
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.task.SteerNote
import ai.xianhuang.agent.ui.Exchange

/** 设置里「悬浮胶囊」的三选一;存成名字,认不出(没设过、旧版本)时是默认的「一直显示」(随时能双击发这一屏)。 */
enum class CapsuleMode {
    Off, DuringTasks, Always;

    companion object {
        val DEFAULT = Always
        fun parse(name: String?): CapsuleMode = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/**
 * 一个任务此刻的样子:编号([TaskRun.key])、所在对话、状态、接管走到哪一步;
 * 卡片还要它的目标 [goal] 和这一问一答此刻的样子 [exchange](步骤、要你做的事、结果,和对话页同一套推法)。
 * [queueAhead]/[queueBehind] 是它在接管队里前后各有几件(主屏一次只交一个 App);不在队里或不知道时 [queueAhead] 为 -1,
 * 这时按它开始等接管的先后算。[runId] 是它的运行记录(对话里记下的那一轮带着同一个编号;还没开起记录时为 null)。
 * [onScreen] 是它此刻在操作一块画面:有自己的虚拟屏([ai.xianhuang.agent.task.TaskRun.displayId] 不是 -1),
 * 或正在用内置浏览器([ai.xianhuang.agent.task.TaskRun.webOpen]);卡片据此选任务卡片还是对话卡片。
 * [steers] 是它进行中插的话和去向([ai.xianhuang.agent.task.TaskRun.steers]),对话卡片的来回里接在原话后面。
 */
data class CapsuleRun(
    val key: String,
    val conversationId: String,
    val state: TaskState,
    val stage: Takeover.Stage = Takeover.Stage.None,
    val goal: String = "",
    val exchange: Exchange? = null,
    val queueAhead: Int = -1,
    val queueBehind: Int = 0,
    val runId: String? = null,
    val onScreen: Boolean = false,
    val steers: List<SteerNote> = emptyList(),
    val foregroundPhone: Boolean = false,
    val handControl: Boolean = false,
    /** 接管没成的原因(挪不到主屏等),卡片上如实写;没有为 null(见 [ai.xianhuang.agent.task.TaskRun.takeoverNote])。 */
    val takeoverNote: String? = null,
    /** 小画面上此刻是用户禁用的 App 时它的显示名:不放画面,改成占位(见 [ai.xianhuang.agent.task.BlockedPreview]);没有为 null。 */
    val blockedApp: String? = null,
    /** 正在录制路书时已录下的界面步数([ai.xianhuang.agent.task.TaskRun.recordingStepsActive]);没在录为 null。 */
    val recordingSteps: Int? = null,
    /** 正在同时比价的屏数(见 [ai.xianhuang.agent.task.TaskRun.comparisonScreens]);没在比价为 0。 */
    val comparing: Int = 0,
    /** 在决策卡上点「暂停」停下的(0.7.1.2):结束后写「已暂停」,不写已停止(见 [ai.xianhuang.agent.task.TaskRun.pausePressed])。 */
    val paused: Boolean = false,
    /** 接管的这个 App 换屏会刷新页面([ai.xianhuang.agent.task.TaskRun.takeoverRefreshes]):接管条上写一句。 */
    val pageRefreshes: Boolean = false,
    /** 估的总步数和总时长([ai.xianhuang.agent.task.TaskRun.eta]);卡片上的用时后面接估的总时长。不写估算为 null。 */
    val eta: ai.xianhuang.agent.core.eta.EtaView? = null,
) {
    val controllingMainScreen: Boolean get() = foregroundPhone && handControl && (state is TaskState.Running || state is TaskState.Held)

    /**
     * 前台模式(Agent 屏就是主屏)下正在录制路书:用户在主屏上亲手示范,胶囊是录制条(「录制中 · 已录 N 步 | 不录了 | 录完了」),
     * 不是接管条「你来处理 · 处理好了」——那样用户以为是交给晃儿,一点就把录制结束了(0.6.14 Play7T RC1)。
     * 优先于 [controllingMainScreen]。副屏录制时闲晃在前台、示范在小窗里,胶囊照旧。
     */
    val recordingOnMain: Boolean get() = foregroundPhone && recordingSteps != null && (state is TaskState.Running || state is TaskState.Held)
}

/**
 * 决定胶囊显示什么的全部输入:各任务([runs],含刚结束、状态已是终态的)、开关、Huanger 自己的界面在不在前台、
 * 屏幕亮着且没锁、无障碍服务在运行且浮层画得出来、卡片是不是展开着([cardOpen])、任务结束后留在后台运行的那一页([kept])。
 */
data class CapsuleInputs(
    val runs: List<CapsuleRun>,
    val mode: CapsuleMode,
    val huangerInForeground: Boolean,
    val screenInteractive: Boolean,
    val serviceAvailable: Boolean,
    val cardOpen: Boolean = false,
    val kept: KeptPage? = null,
    /** 主动能力判为值得提醒、用户还没在提醒列表里看过的条数(只要个数,不带通知里的任何字)。 */
    val notices: Int = 0,
)

/** 胶囊的状态,按优先级从高到低排([ordinal] 小的先显示);[Idle] 是「一直显示」时没任务的图标。 */
enum class CapsuleKind {
    HandedOver,
    /** 前台模式下录制路书,用户在主屏上示范:顶部的录制条(见 [CapsuleRun.recordingOnMain])。 */
    Recording,
    NeedTakeover, NeedConfirm, NeedAnswer,
    /** 要你在手机上动一下手(如在系统的选择框里选一个),动完自动接着做。 */
    NeedStep,
    Held, Running, Done, Failed, Cancelled,
    /** 没有任务在跑,任务结束后留下的那一页在后台运行(「后台网页运行中」,绿点)。 */
    KeptPage,
    /** 没有别的事时,有判为值得提醒、还没看过的通知:空闲图标角上一个数,点开是提醒列表。不展开、不写字。 */
    Notice,
    Idle;

    /** 要你处理(胶囊变橙)。App 已经交到你手上([HandedOver])是顶部那一条,不算在内。 */
    val needsYou: Boolean get() = this == NeedTakeover || this == NeedConfirm || this == NeedAnswer || this == NeedStep

    /** 顶部那一条(不是一颗或胶囊):App 交到你手上,或前台录制中。 */
    val bar: Boolean get() = this == HandedOver || this == Recording

    /** 还没结束(在跑、等你、等条件);[KeptPage]、[Notice]、[Idle] 不算。 */
    val active: Boolean get() = this != Done && this != Failed && this != Cancelled && this != KeptPage && this != Notice && this != Idle
}

sealed interface CapsuleView {
    data object Hidden : CapsuleView

    /**
     * 显示胶囊(或「你在处理」/录制中那一条):[text] 是那一行字(已拼好「共 N 件」),[detail] 只在那一条([CapsuleKind.bar])时有,
     * 是那条下面的小字;[recordedSteps] 只在 [CapsuleKind.Recording] 时有,是已录下的步数(不够时点「录完了」先问一句)。[count] 是进行中的任务数([CapsuleKind.Notice] 时是还没看的提醒条数),[needCount] 是其中要你处理的件数。
     * [runKey]/[conversationId] 是胶囊说的那件事。平时是一颗 Huanger 图标(状态画在圈和角标上),
     * [pill] 时展开成带这一行字的胶囊(有要你处理的、刚办完时)。[widthEpoch] 不变时胶囊只变宽不变窄,
     * 变了(换了状态或换了一件事)重新定宽。
     */
    data class Shown(
        val kind: CapsuleKind,
        val text: String,
        val detail: String? = null,
        val count: Int = 0,
        val needCount: Int = 0,
        val runKey: String? = null,
        val conversationId: String? = null,
        val pill: Boolean = false,
        val widthEpoch: Int = 0,
        val recordedSteps: Int? = null,
        /** 球上晃儿形象的样子(0.7.2.7,见 [CapsuleMood]);默认按 [kind] 推。 */
        val mood: ai.xianhuang.agent.ui.HuangerMood = CapsuleMood.of(kind),
    ) : CapsuleView
}

/**
 * 胶囊的纯逻辑:每次输入变了(或到了 [nextChangeAt])调 [update],得到此刻该显示什么。规则:
 * - 不显示:开关关着、无障碍服务不可用、Huanger 自己的界面在前台、屏幕关着或锁着;
 * - 一次只显示最要紧的那件事,优先级见 [CapsuleKind];好几件事时拼上「共 N 件」,有要你处理的变橙:「1 件要你处理 · 共 2 件」;
 * - 平时是一颗图标:在跑、等条件时只在圈和角标上变,换了一步不展开;
 * - 有要你处理的、而用户还没在卡片里看过它时展开成胶囊,一直停着,直到打开卡片或那件事不再要你;
 *   打开卡片时看到的那几件(同一件事、同一个等待)记为看过,收起后回到一颗(橙色),来了新的才再展开;
 * - 办好了 / 没办成 / 已停止先展开 [PILL_MS],再缩回一颗带着结果角标,共停 [LINGER_MS] 后消失(「一直显示」时回到图标);
 *   在卡片里看过的直接是一颗;卡片展开着时这段时间停表:用户正看着的结果不会被收走,收起卡片后接着走剩下的时间;
 *   停完消失的不再回来(调用方之后还列着它也不算);对话删掉了([forget])时它已结束的任务马上消失;
 * - 没有任务、结果也停完了,而任务结束后留下的那一页还在后台运行时,展开成「后台网页运行中」一直停着(开关是「从不显示」时照样不显示,
 *   只靠通知);
 * - 再没有别的事、开关是「一直显示」时,有判为值得提醒、还没看过的通知就在图标角上写个数([CapsuleKind.Notice]),不展开、不计时;
 * - 同一件事、同一个状态里换句时每句至少停 [MIN_SENTENCE_MS],这期间来的只留最后一句;换了状态或换了一件事马上换。
 * 卡片按什么先后挑那一件见 [cardRuns]。
 * [reasonLabel] 把接管原因(login 等)换成给人看的名字,认不出为 null。时间由调用方给,测试里用假时钟。
 */
class CapsuleModel(private val reasonLabel: (String) -> String? = { null }) {
    private class Ended(val run: CapsuleRun, val at: Long)

    /** 一件事此刻在等的那一下:同一件、同一个状态、同一个接管阶段算同一个。 */
    private data class Mark(val key: String, val state: TaskState, val stage: Takeover.Stage)

    /** 各任务第一次出现的时刻:同样要紧时按先后排,卡片上显示用时。 */
    private val firstSeen = HashMap<String, Long>()
    private val ended = HashMap<String, Ended>()
    /** 停完或对话删掉而拿掉的已结束任务:调用方还列着时不再记进 [ended];调用方不再列的就忘掉。 */
    private val dropped = HashSet<String>()
    /** 在等接管或已经接手的任务,按开始等的先后:主屏一次只交一个,排在前面的先处理。 */
    private val takeoverSince = LinkedHashMap<String, Long>()
    /** 用户在卡片里看过的要你处理和结果:不再展开成胶囊。 */
    private val seen = HashSet<Mark>()
    /** 卡片展开起的时刻;展开着时结束的任务不往下计时。 */
    private var frozenSince: Long? = null
    private var lastRuns: List<CapsuleRun> = emptyList()

    private var shownIdentity: Triple<CapsuleKind, String?, Boolean>? = null
    private var shownText: String? = null
    private var shownAt = 0L
    private var epoch = 0

    /** 输入不变时输出下一次会变的时刻(等着换的那句话、办完后缩回一颗和消失);没有为 null。 */
    var nextChangeAt: Long? = null
        private set

    fun update(inputs: CapsuleInputs, now: Long): CapsuleView {
        nextChangeAt = null
        lastRuns = inputs.runs
        val keys = inputs.runs.map { it.key }.toSet()
        inputs.runs.forEach { firstSeen.getOrPut(it.key) { now } }
        if (inputs.cardOpen) {
            if (frozenSince == null) frozenSince = now
        } else frozenSince?.let { since ->
            // 收起卡片:展开的这段时间不算,结束的任务接着走剩下的时间
            val paused = now - since
            ended.replaceAll { _, e -> Ended(e.run, e.at + paused) }
            frozenSince = null
        }
        dropped.retainAll(keys)
        inputs.runs.filter { it.state.ended() && it.key !in dropped }.forEach { ended.getOrPut(it.key) { Ended(it, frozenSince ?: now) } }
        if (frozenSince == null) drop(ended.filterValues { now - it.at >= LINGER_MS }.keys)
        firstSeen.keys.retainAll(keys + ended.keys)
        val waiting = inputs.runs.filter { it.state is TaskState.WaitingTakeover && it.stage != Takeover.Stage.None }.map { it.key }
        takeoverSince.keys.retainAll(waiting.toSet())
        waiting.forEach { takeoverSince.getOrPut(it) { now } }
        // 看过的只留还在的;卡片展开着时此刻的要你处理和结果都算看过
        val marks = needMarks(inputs.runs) + ended.values.map { it.run.mark() }
        seen.retainAll(marks)
        if (inputs.cardOpen) seen += marks

        if (inputs.mode == CapsuleMode.Off || !inputs.serviceAvailable || inputs.huangerInForeground || !inputs.screenInteractive) {
            // 再出现时直接显示最新的那句,不接着上次的节流
            shownIdentity = null
            shownText = null
            return CapsuleView.Hidden
        }
        val candidate = activeView(inputs.runs) ?: endedView(now) ?: keptView(inputs.kept) ?: noticeView(inputs) ?: idleView(inputs.mode) ?: run {
            shownIdentity = null
            shownText = null
            return CapsuleView.Hidden
        }
        return throttle(candidate, now)
    }

    /** 对话 [conversationId] 删掉了:它已结束的任务马上从胶囊和卡片上拿掉,进行中的照旧。 */
    fun forget(conversationId: String) = drop(ended.filterValues { it.run.conversationId == conversationId }.keys)

    private fun drop(keys: Set<String>) {
        ended.keys.removeAll(keys)
        dropped += keys
    }

    private fun needMarks(runs: List<CapsuleRun>): Set<Mark> =
        runs.filter { it.state != TaskState.Idle && !it.state.ended() && describe(it).kind.needsYou }.map { it.mark() }.toSet()

    private fun CapsuleRun.mark() = Mark(key, state, stage)

    private fun activeView(runs: List<CapsuleRun>): CapsuleView.Shown? {
        val active = runs.filter { it.state != TaskState.Idle && !it.state.ended() }
        if (active.isEmpty()) return null
        val described = active.map { it to describe(it) }
        // 同样要紧的几件里先说接管队里排在前面的,再说先开始的那件
        val (top, line) = described.minWith(order)
        val count = active.size
        val needCount = described.count { it.second.kind.needsYou }
        var detail: String? = null
        val text = when {
            line.kind == CapsuleKind.HandedOver -> {
                val behind = spot(top)?.second ?: described.count { it.first !== top && it.second.kind == CapsuleKind.NeedTakeover }
                detail = if (behind > 0) trPlural(R.plurals.capsule_behind, behind)
                    // 换屏会刷新页面:用户此刻在那个 App 里,只看得到这一条,不写在这里就看不到(0.7.1.2 荣耀 B站回归)
                    else if (top.pageRefreshes) listOfNotNull(tr(R.string.capsule_page_refreshes), tr(R.string.capsule_then_tap_right)).joinToString(" · ")
                    else listOfNotNull(line.reason, tr(R.string.capsule_then_tap_right)).joinToString(" · ")
                line.text
            }
            line.kind == CapsuleKind.Recording -> {
                detail = tr(R.string.capsule_recording_detail)
                line.text
            }
            count >= 2 && needCount > 0 -> tr(R.string.capsule_need_of_total, needCount, count)
            count >= 2 -> tr(R.string.capsule_of_total, line.text, count)
            else -> line.text
        }
        // 有还没在卡片里看过的要你处理:展开成胶囊,一直停着
        val pill = line.kind.needsYou && described.any { (r, l) -> l.kind.needsYou && r.mark() !in seen }
        return CapsuleView.Shown(line.kind, text, detail, count, needCount, top.key, top.conversationId, pill = pill,
            recordedSteps = if (line.kind == CapsuleKind.Recording) top.recordingSteps else null,
            mood = CapsuleMood.of(line.kind, top.exchange))
    }

    /** 最近结束的那件:先展开成胶囊,再缩回一颗带着结果角标;在卡片里看过的直接是一颗;卡片展开着时停表。 */
    private fun endedView(now: Long): CapsuleView.Shown? {
        val last = ended.values.maxByOrNull { it.at } ?: return null
        val age = (frozenSince ?: now) - last.at
        val pill = age < PILL_MS && last.run.mark() !in seen
        if (frozenSince == null) later(last.at + if (pill) PILL_MS else LINGER_MS)
        val (kind, text) = if (last.run.paused && last.run.state == TaskState.Cancelled) CapsuleKind.Cancelled to tr(R.string.chat_paused) else endedLine(last.run.state)
        return CapsuleView.Shown(kind, text, runKey = last.run.key, conversationId = last.run.conversationId, pill = pill)
    }

    private fun endedLine(s: TaskState): Pair<CapsuleKind, String> = when (s) {
        is TaskState.Succeeded -> CapsuleKind.Done to succeededCapsuleLine()
        is TaskState.Failed -> CapsuleKind.Failed to tr(R.string.capsule_failed_tap)
        else -> CapsuleKind.Cancelled to tr(R.string.capsule_stopped)
    }

    /**
     * 卡片从中挑一件的几件事(上一次 [update] 的输入,见 [CapsuleCards.of]):进行中的按要紧程度排(同样要紧的先开始的在前),
     * 后面是还没消失的已结束的(最近结束的在前)。在跑、等条件时带开始的时刻;等接管的带排在它前后的件数。
     */
    fun cardRuns(): List<CardRun> {
        val active = lastRuns.filter { it.state != TaskState.Idle && !it.state.ended() }
            .map { it to describe(it) }
            .sortedWith(order)
        val activeKeys = active.map { it.first.key }.toSet()
        return active.map { (r, line) ->
            val (ahead, behind) = spot(r) ?: (0 to 0)
            val timed = line.kind == CapsuleKind.Running || line.kind == CapsuleKind.Held
            CardRun(r, line.kind, line.text, startedAt = if (timed) firstSeen[r.key] else null, ahead = ahead, behind = behind)
        } + ended.values.filter { it.run.key !in activeKeys }.sortedByDescending { it.at }.map { e ->
            val (kind, text) = endedLine(e.run.state)
            CardRun(e.run, kind, text)
        }
    }

    /**
     * 单独一件事在卡片里的样子(不经 [update]、不排先后):别处只跟着一件事时用(浏览器页上那一页的对话面板)。
     * 已结束的按结束的说法;等接管的排位用它自带的队列位置。
     */
    fun cardRunOf(r: CapsuleRun): CardRun {
        if (r.state.ended()) {
            val (kind, text) = endedLine(r.state)
            return CardRun(r, kind, text)
        }
        val line = describe(r)
        return CardRun(r, line.kind, line.text, ahead = r.queueAhead.coerceAtLeast(0), behind = r.queueBehind)
    }

    /** 要紧的在前;同样要紧的,接管队里排在前面的在前,再按开始的先后。 */
    private val order = compareBy<Pair<CapsuleRun, Line>>(
        { it.second.kind.ordinal }, { spot(it.first)?.first ?: Int.MAX_VALUE }, { firstSeen[it.first.key] ?: 0L },
    )

    /** 在接管队里前后各有几件:有真实的队列位置用它,没有时按开始等接管的先后;不在等接管为 null。 */
    private fun spot(r: CapsuleRun): Pair<Int, Int>? {
        if (r.queueAhead >= 0) return r.queueAhead to r.queueBehind
        val queue = takeoverSince.keys.toList()
        val i = queue.indexOf(r.key)
        return if (i < 0) null else i to queue.size - 1 - i
    }

    /** 留在后台运行的那一页:展开成胶囊,说的是它来自的那个对话。 */
    private fun keptView(kept: KeptPage?): CapsuleView.Shown? =
        kept?.let { CapsuleView.Shown(CapsuleKind.KeptPage, KEPT, conversationId = it.conversationId, pill = true) }

    /**
     * 值得提醒的条数:和空闲图标一样只在「一直显示」时有(「有任务时显示」只管任务;那时从主动能力页进提醒列表)。
     * 只是一颗图标角上的数,不展开、不写字:通知里的字(谁都能发)不上胶囊。
     */
    private fun noticeView(inputs: CapsuleInputs): CapsuleView.Shown? =
        if (inputs.mode == CapsuleMode.Always && inputs.notices > 0) CapsuleView.Shown(CapsuleKind.Notice, "", count = inputs.notices) else null

    private fun idleView(mode: CapsuleMode): CapsuleView.Shown? =
        if (mode == CapsuleMode.Always) CapsuleView.Shown(CapsuleKind.Idle, "") else null

    /**
     * 同一件事、同一个状态里换句:离上一句不到 [MIN_SENTENCE_MS] 就先留着上一句,到时候再换成那时最新的。
     * 展开、缩回也算换了一段,胶囊重新定宽。
     */
    private fun throttle(v: CapsuleView.Shown, now: Long): CapsuleView.Shown {
        val identity = Triple(v.kind, v.runKey, v.pill)
        if (identity != shownIdentity) {
            shownIdentity = identity
            shownText = v.text
            shownAt = now
            epoch++
            return v.copy(widthEpoch = epoch)
        }
        if (v.text != shownText) {
            if (now - shownAt >= MIN_SENTENCE_MS) {
                shownText = v.text
                shownAt = now
            } else {
                later(shownAt + MIN_SENTENCE_MS)
            }
        }
        return v.copy(text = shownText ?: v.text, widthEpoch = epoch)
    }

    private fun later(at: Long) {
        nextChangeAt = nextChangeAt?.coerceAtMost(at) ?: at
    }

    private class Line(val kind: CapsuleKind, val text: String, val reason: String? = null)

    private fun describe(r: CapsuleRun): Line = if (r.recordingOnMain) Line(CapsuleKind.Recording, tr(R.string.capsule_recording, r.recordingSteps ?: 0))
    else if (r.controllingMainScreen) Line(CapsuleKind.HandedOver, HANDED_OVER) else when (val s = r.state) {
        is TaskState.WaitingTakeover -> when (r.stage) {
            Takeover.Stage.HandedOver -> Line(CapsuleKind.HandedOver, HANDED_OVER, ai.xianhuang.agent.ui.TakeoverCopy.capsuleNeed(s.reason, s.permission, reasonLabel))
            // 系统权限框:直接写「需要授权位置权限」,不套「需要你:」,也不按原因写成风控验证
            Takeover.Stage.Waiting -> ai.xianhuang.agent.ui.TakeoverCopy.permissionTitle(s.permission)?.let { Line(CapsuleKind.NeedTakeover, tr(it)) } ?: Line(
                CapsuleKind.NeedTakeover,
                tr(R.string.capsule_needs_you, reasonLabel(s.reason) ?: oneLine(s.message).ifEmpty { tr(R.string.capsule_handle_it) }),
            )
            // 已交还、循环还没往下走的那一小段
            Takeover.Stage.None -> Line(CapsuleKind.Running, CONTINUING)
        }
        is TaskState.WaitingConfirmation -> Line(CapsuleKind.NeedConfirm, tr(R.string.capsule_needs_ok, ConfirmationCopy.actionLabel(s.request)))
        is TaskState.WaitingInput -> Line(CapsuleKind.NeedAnswer, tr(R.string.capsule_asks, oneLine(s.prompt)))
        is TaskState.Held -> if (s.reason.needsYou) Line(CapsuleKind.NeedStep, tr(R.string.capsule_needs_you, oneLine(s.reason.why).ifEmpty { tr(R.string.capsule_handle_it) }))
        else Line(CapsuleKind.Held, oneLine(s.reason.why).let { if (it.isEmpty()) tr(R.string.capsule_hold) else tr(R.string.capsule_hold_why, it) })
        is TaskState.Running -> if (r.comparing >= 2) Line(CapsuleKind.Running, tr(R.string.comparison_strip_title, r.comparing)) else Line(CapsuleKind.Running, runningText(s))
        else -> Line(CapsuleKind.Running, THINKING)
    }

    companion object {
        const val MIN_SENTENCE_MS = 1_500L
        /** 办完后展开成胶囊多久。 */
        const val PILL_MS = 4_000L
        /** 办完后一共停多久(展开的那段加上缩回一颗带角标的那段)。 */
        const val LINGER_MS = 10_000L
        val HANDED_OVER: String get() = tr(R.string.capsule_you_handle)
        val THINKING: String get() = tr(R.string.capsule_thinking)
        val PREPARING: String get() = tr(R.string.runtime_preparing)
        val CONTINUING: String get() = tr(R.string.capsule_continuing)
        val KEPT: String get() = tr(R.string.kept_capsule)

        /** 此刻在做什么:回放、批量执行写进度;否则先用模型随调用写的话,再用调用里的用意,都没有用固定说法。 */
        fun runningText(s: TaskState.Running): String {
            s.progress?.let { return progressText(it) }
            val said = listOfNotNull(s.narration, s.reason).map(::oneLine).firstOrNull { it.isNotEmpty() }
            return said ?: if (s.step == 0) PREPARING else THINKING
        }

        fun progressText(p: RunProgress): String = when (p) {
            is RunProgress.Replay -> tr(R.string.capsule_replay, p.step, p.total)
            is RunProgress.Reference -> ai.xianhuang.agent.ui.StatusCopy.reference(p)
            is RunProgress.Batch -> trPlural(R.plurals.capsule_batch, p.steps)
            is RunProgress.Task -> p.display
            is RunProgress.Segment -> ai.xianhuang.agent.ui.StatusCopy.progress(p)
            is RunProgress.WaitingForApp -> tr(R.string.progress_waiting_app, p.app)
        }

        /** 模型写的字压成一行。 */
        private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()

        private fun TaskState.ended() = this is TaskState.Succeeded || this is TaskState.Failed || this == TaskState.Cancelled
    }
}

/**
 * 胶囊的透明度:一颗图标不碰它 [IDLE_MS] 后淡到 [BALL](圈和角标保持实色,由界面管);
 * 碰到或状态变了马上恢复(调用方从那一刻重新计时)。展开成胶囊时、要你处理时、「你来处理」和录制中那一条不淡。
 */
object CapsuleFade {
    const val IDLE_MS = 3_000L
    const val BALL = 0.4f

    /** [idleFor] 是离上次碰到或状态变了过了多久。 */
    fun alpha(kind: CapsuleKind, needCount: Int, pill: Boolean, idleFor: Long): Float = when {
        pill || kind.needsYou || needCount > 0 || kind.bar -> 1f
        idleFor < IDLE_MS -> 1f
        else -> BALL
    }
}

/** 0732 修法 E1(U-5):刚交出回答时胶囊那一行;判定还没出来,不写「办好了」,写「已结束,核对中」(紧急回退时照旧)。 */
internal fun succeededCapsuleLine(m: ai.xianhuang.agent.ui.VerdictMode = ai.xianhuang.agent.ui.VerdictView.mode): String =
    if (m == ai.xianhuang.agent.ui.VerdictMode.Legacy) tr(R.string.capsule_done_tap) else tr(R.string.chat_verdict_checking)
