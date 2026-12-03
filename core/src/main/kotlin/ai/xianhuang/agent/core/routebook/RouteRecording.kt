package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.memory.SensitiveFilter
import ai.xianhuang.agent.core.replay.RouteStep
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * 录制路书:用户在对话里和晃儿说清要录什么,然后在闲晃里的副屏上亲手示范一遍,晃儿把示范记成路书草稿
 * (和办成的任务记下的路线同一种结构 [ai.xianhuang.agent.core.replay.Route])。
 * 这里是平台无关的部分:目标、阶段与状态机、会话。设计见 docs/dev/route-recording.md。
 */

/**
 * 录制前和用户说清的目标:在哪个 App([appLabel]/[packageName])、要做成什么([goal])、哪一步算完成([doneWhen])、
 * 哪些地方要停下来让用户确认([stops],可以为空:用户说了没有)。[packageName] 由 App 按已装的 App 认出来,认不出为 null。
 */
@Serializable
data class RecordingBrief(
    val appLabel: String = "",
    val packageName: String? = null,
    val goal: String = "",
    val doneWhen: String = "",
    val stops: List<String> = emptyList(),
    /** 用户已经说过「没有要停下确认的地方」(区别于还没问到)。 */
    val stopsAsked: Boolean = false,
) {
    /** 下一个还没说清的地方;都说清了为 null。 */
    val missing: BriefField?
        get() = when {
            appLabel.isBlank() -> BriefField.App
            goal.isBlank() -> BriefField.Goal
            doneWhen.isBlank() -> BriefField.DoneWhen
            !stopsAsked && stops.isEmpty() -> BriefField.Stops
            else -> null
        }

    /** 每一项都说清了,而且认出了 App。 */
    val complete: Boolean get() = missing == null && packageName != null

    /** 有一项夹着密码、验证码、卡号一类的字:这样的目标不收(也就不落盘)。 */
    val sensitive: Boolean
        get() = (listOf(appLabel, goal, doneWhen) + stops).any { it.isNotBlank() && SensitiveFilter.hit(it) != null }

    /** 给达成判定看的一段:要做成什么、算完成的那一步。 */
    fun judgeGoal(): String = buildString {
        append(goal.trim())
        if (doneWhen.isNotBlank()) append("\n完成的标志:").append(doneWhen.trim())
    }

    fun clipped(): RecordingBrief = copy(
        appLabel = appLabel.trim().take(MAX_FIELD), goal = goal.trim().take(MAX_FIELD), doneWhen = doneWhen.trim().take(MAX_FIELD),
        stops = stops.map { it.trim().take(MAX_FIELD) }.filter { it.isNotEmpty() }.distinct().take(MAX_STOPS),
    )

    companion object {
        const val MAX_FIELD = 120
        const val MAX_STOPS = 8
    }
}

enum class BriefField { App, Goal, DoneWhen, Stops }

/**
 * 录制的阶段。只有 [Recording] 收事件。
 * - [Briefing]:在对话里说清目标;[Ready]:目标确认了,还没开始;
 * - [Recording] / [Paused]:副屏开着、用户在闲晃里的副屏画面上操作;
 * - [Interrupted]:闲晃退到后台、无障碍断开或任务停下,不再记;
 * - [Finished]:用户点了左上角「交还」(或停下后收尾),去做草稿;[Discarded]:放弃。
 */
@Serializable
enum class RecordingPhase {
    Briefing, Ready, Recording, Paused, Interrupted, Finished, Discarded;

    /** 副屏还开着(录着或暂停着)。 */
    val live: Boolean get() = this == Recording || this == Paused
}

/** 为什么停下:闲晃退到后台(副屏画面不在用户眼前了)、无障碍关了、任务停下了。 */
@Serializable
enum class RecordingStop { AppLeft, AccessibilityOff, Cancelled }

/**
 * 一次录制。[steps] 是记下的步骤(结构同本机路线,输入的字写成 `{n}`,原文只在内存里,见 [RecordingTape]);
 * [typedSlots] 是记下的输入有几处;[secretInput] 是往密码框里输入过(这样的录制做不成路书);
 * [skipped] 是记不下的操作(长按等)有几处;[truncated] 是超过步数上限后没再记。
 */
@Serializable
data class RecordingSession(
    val id: String,
    val phase: RecordingPhase = RecordingPhase.Briefing,
    val brief: RecordingBrief = RecordingBrief(),
    val confirmed: Boolean = false,
    val steps: List<RouteStep> = emptyList(),
    val typedSlots: Int = 0,
    val secretInput: Boolean = false,
    val skipped: Int = 0,
    val truncated: Boolean = false,
    val stopReason: RecordingStop? = null,
    val startedAt: Long = 0,
    val updatedAt: Long = 0,
    /** 录制时拨过的系统设置开关(拨之前、之后的样子);分享前给达成判定核对最后是不是目标要的那样。 */
    val settings: List<ai.xianhuang.agent.core.action.SettingChange> = emptyList(),
)

/** 为什么不能开始(或继续)录制。 */
enum class StartRefusal { GoalNotConfirmed, NoAccessibility, NoScreen, WrongPhase }

/**
 * 录制的状态机(纯函数):每个动作给出新会话,或说明为什么不行。界面和运行时都只经这里换阶段。
 * 硬规则:目标没确认不能开始;副屏画面没在闲晃里显示、无障碍没开时不能开始或继续;闲晃退到后台或无障碍关掉立即停下。
 */
object RecordingMachine {
    sealed interface Result {
        data class Ok(val session: RecordingSession) : Result
        data class Refused(val why: StartRefusal) : Result
    }

    /** 更新正在说的目标(还在对话里)。确认过的目标不再改,要改先 [reopenBrief]。 */
    fun updateBrief(s: RecordingSession, brief: RecordingBrief, now: Long): RecordingSession =
        if (s.phase != RecordingPhase.Briefing) s else s.copy(brief = brief.clipped(), confirmed = false, updatedAt = now)

    /** 用户在对话里的确认卡片上点了「开始录制」:每一项都说清、认出了 App、不带敏感字才算。 */
    fun confirm(s: RecordingSession, now: Long): RecordingSession? {
        if (s.phase != RecordingPhase.Briefing || !s.brief.complete || s.brief.sensitive) return null
        return s.copy(phase = RecordingPhase.Ready, confirmed = true, updatedAt = now)
    }

    /** 确认后想再改目标:回到对话,确认作废。只在还没开始录时可以。 */
    fun reopenBrief(s: RecordingSession, now: Long): RecordingSession? =
        if (s.phase != RecordingPhase.Ready) null else s.copy(phase = RecordingPhase.Briefing, confirmed = false, updatedAt = now)

    /**
     * 开始录制。[screenShown]:副屏建好、画面在闲晃里显示(闲晃在前台);[accessibilityOn]:无障碍服务连着。
     * 按这个顺序查,第一条不满足的就是原因。
     */
    fun start(s: RecordingSession, accessibilityOn: Boolean, screenShown: Boolean, now: Long): Result = when {
        !s.confirmed || s.brief.packageName == null -> Result.Refused(StartRefusal.GoalNotConfirmed)
        s.phase != RecordingPhase.Ready -> Result.Refused(StartRefusal.WrongPhase)
        !accessibilityOn -> Result.Refused(StartRefusal.NoAccessibility)
        !screenShown -> Result.Refused(StartRefusal.NoScreen)
        else -> Result.Ok(s.copy(phase = RecordingPhase.Recording, startedAt = now, updatedAt = now, stopReason = null))
    }

    fun pause(s: RecordingSession, now: Long): RecordingSession =
        if (s.phase != RecordingPhase.Recording) s else s.copy(phase = RecordingPhase.Paused, updatedAt = now)

    /** 从暂停处继续:同样要副屏画面在闲晃里显示、无障碍连着。 */
    fun resume(s: RecordingSession, accessibilityOn: Boolean, screenShown: Boolean, now: Long): Result = when {
        s.phase != RecordingPhase.Paused -> Result.Refused(StartRefusal.WrongPhase)
        !accessibilityOn -> Result.Refused(StartRefusal.NoAccessibility)
        !screenShown -> Result.Refused(StartRefusal.NoScreen)
        else -> Result.Ok(s.copy(phase = RecordingPhase.Recording, stopReason = null, updatedAt = now))
    }

    /** 闲晃退到后台、无障碍关掉、任务停下:录着或暂停着的立即停下;别的阶段不变。 */
    fun lost(s: RecordingSession, reason: RecordingStop, now: Long): RecordingSession =
        if (!s.phase.live) s else s.copy(phase = RecordingPhase.Interrupted, stopReason = reason, updatedAt = now)

    /** 用户点了左上角「交还」;停下之后收尾也走这里(停下前录到的照样做草稿,到没到终点由达成判定看)。 */
    fun finish(s: RecordingSession, now: Long): RecordingSession? =
        if (s.phase.live || s.phase == RecordingPhase.Interrupted) s.copy(phase = RecordingPhase.Finished, updatedAt = now) else null

    fun discard(s: RecordingSession, now: Long): RecordingSession = s.copy(phase = RecordingPhase.Discarded, steps = emptyList(), updatedAt = now)

    /** 此刻收不收事件。 */
    fun collects(s: RecordingSession): Boolean = s.phase == RecordingPhase.Recording
}

/** 会话的编码(进运行记录、测试核对用):只有步骤(输入写成 `{n}`)、目标和阶段,没有输入的原文。 */
object RecordingCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(s: RecordingSession): String = json.encodeToString(RecordingSession.serializer(), s)
    fun decode(text: String): RecordingSession? = runCatching { json.decodeFromString(RecordingSession.serializer(), text) }.getOrNull()
}
