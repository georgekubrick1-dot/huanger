package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.verify.AnswerSource

/** 不经模型、一下做好几步时的进度,任务卡片和通知据此写明在干什么。 */
sealed interface RunProgress {
    /** 照着记住的路线做,正在做第 [step]/[total] 步。 */
    data class Replay(val step: Int, val total: Int) : RunProgress
    /** 开局挑中了一本路书作参考([contributors] 位晃友走过)。不经模型连做,只是开局的一行提示。 */
    data class Reference(val contributors: Int) : RunProgress
    /** 一次执行模型给的 [steps] 步(do_steps)。 */
    data class Batch(val steps: Int) : RunProgress
    /** 主模型随工作回报的已确认数量/边界(见 TaskProgress.kt);[display] 已按用户语言书写。 */
    data class Task(val display: String) : RunProgress
    /** 路书分段取:跨几个 App 的任务正在第 [n]/[total] 段,这一段在 [app](界面上的名字)。 */
    data class Segment(val n: Int, val total: Int, val app: String) : RunProgress
    /**
     * 另一个任务正用着 [app](界面上的名字),这一步停下来等它放开(打开 App 时模型要了等)。
     * 只是在等别的任务,不要用户做什么:界面上照样算在干活,不算「要你处理」。
     */
    data class WaitingForApp(val app: String) : RunProgress
}

sealed interface TaskState {
    /** 收尾了的几种:回答了、失败了、取消了。 */
    sealed interface Terminal : TaskState
    /** 还没开始运行。 */
    data object Idle : TaskState
    /**
     * [note] 是模型最近一句话,没有话时是最近调用的工具名。
     * [tool] 是这一步要调用的工具;为空表示这一步还在等模型回复(此时 [note] 仍是上一步的)。
     * [progress] 非空时这一步不经模型连做几步(回放路线、批量执行)。
     * [reason] 是模型给这次调用写的用意(调用参数里的 reason);没写时为 null。
     * [narration] 是模型随这次调用写的话(进度说明,不是回答);界面上「在做什么」先用它,没有再用 [reason]。
     * [preview] 是当前模型请求已流出的可见文字，尚未确认是最终答复还是工具进度。
     * [reply] 为 true 时 [narration] 不是进度说明,是给用户的回复(答他中途问的、回应他的选择,见 [ReplyToUser]):界面作为正文全文显示。
     */
    data class Running(
        val step: Int, val note: String, val tool: String? = null, val progress: RunProgress? = null, val reason: String? = null,
        val narration: String? = null,
        val preview: String? = null,
        val reply: Boolean = false,
    ) : TaskState
    /** 一个能力的前置条件此刻不满足,停在这里等(见 [GateReason]);条件满足或用户点了继续后恢复 Running。 */
    data class Held(val reason: GateReason) : TaskState
    /**
     * 付款时 [item]/[amount]/[address] 在接管卡片上单独列出;用 [AgentLoop.resumeAfterTakeover] 交回结局。
     * [permission]:要用户在系统权限框上授的权限种类(见 Outcome.Takeover.permission);卡片标题按它写。
     */
    data class WaitingTakeover(
        val reason: String, val message: String,
        val item: String? = null, val amount: String? = null, val address: String? = null,
        val permission: String? = null,
    ) : TaskState
    /** [confirm] 为 true 时是先问用户的确认(见 AskFirst):只认这几个选项,没有「其他」「稍后」。 */
    /** [payCard] 不为 null 时是付款卡(0.7.2.0):界面按付款卡画 App、店、商品、金额和支付方式,两个按钮「确认付款」「不付了」。 */
    data class WaitingInput(
        val prompt: String, val options: List<String>? = null, val confirm: Boolean = false,
        val payCard: ai.xianhuang.agent.core.action.PayCard? = null, val payApp: String? = null,
        /** 先问卡问的是哪一类([ai.xianhuang.agent.core.action.AskFirst.Kind] 的名字);普通追问为 null。评测按它拒数据授权。 */
        val askKind: String? = null,
        /** 询问卡(0.7.2.7)的按钮;普通决策卡为 null。 */
        val inquiry: ai.xianhuang.agent.core.inquiry.Inquiry? = null,
    ) : TaskState
    /**
     * 等用户同意一次要花钱的操作(只能同意这一次);用 [AgentLoop.answerConfirmation] 回答,等到回答、取消或超时(超时按不同意)。
     * [taskWide] 时(不花钱的删除,见 [ai.xianhuang.agent.core.gate.ConfirmationGate.taskWide])卡上多一项「本次任务内都允许」。
     */
    data class WaitingConfirmation(val request: ConfirmationRequest, val taskWide: Boolean = false) : TaskState
    /**
     * 模型不带工具调用的回复就是 [answer](原样给用户看)。核对有三种结果:
     * [reviewed] 为 false 是什么也没核对(聊天、回答里没有可核对的值、也没请核查模型),这时 [verified] 也是 false,界面不打标;
     * 核对过而且都对上时 [verified] 为 true;核对过却没能核实时 [verified] 为 false,[note] 是原因。
     * [unconfirmed] 是退回一次后仍没对上的那几处(回答照样交出,这几处标成未确认)。
     * [sources] 是代码从证据账本里找到的、支撑回答的那几次读取(模型不写依据)。
     * 学东西(经验路线、个人技能、App 知识)看判过的结局,不看这里的核对,见 [LearnGate]。
     * [stop] 只会是用户自己说了算了([StopKind.UserDropped]):按语境算办完,但不学。
     * [unlearnable] 是运行中标下的「这次不能学」的原因(见 `ToolContext.markUnlearnable`),
     * 和 [stop] 一起由 [LearnGate.learnable] 看;界面怎么显示不看它们。
     */
    data class Succeeded(
        val answer: String, val verified: Boolean = true, val note: String? = null,
        val sources: List<AnswerSource> = emptyList(), val unconfirmed: List<String> = emptyList(),
        val reviewed: Boolean = true,
        val stop: StopKind? = null,
        val unlearnable: List<String> = emptyList(),
    ) : Terminal {
        /** 核对过却没能核实(界面标出、评测记成 unverified)。 */
        val doubtful: Boolean get() = reviewed && !verified
    }
    /**
     * [kind] 由产生失败的代码自己给出,不从 [reason] 文字里猜。[code] 是程序生成的原因的失败码([FailureCode]):
     * [reason] 已按它取了当前语言的文案;模型自己写的放弃理由、旧记录没有码,为 null,原样显示。
     * [stop] 不为 null 时是如实停下([StopKind]):界面不弹恢复卡,这次运行不学。[unlearnable] 同 [Succeeded.unlearnable]。
     */
    data class Failed(
        val reason: String, val kind: FailKind, val code: FailureCode? = null,
        val stop: StopKind? = null,
        val unlearnable: List<String> = emptyList(),
    ) : Terminal
    data object Cancelled : Terminal
}

/**
 * 如实停下的结局(P1,R1-05):做不下去时为什么停。同一种停法结局固定,不看模型收尾时是回了文字还是调了 end_not_done。
 * - [blocked] 的几种(分段没办成、守卫叫停、环境不满足、等用户超时)记成 [TaskState.Failed]:受阻,没办成。
 * - [UserDropped](用户自己说了不要了、没有就算了)记成办完:按语境算办成。规则 `loop.abandon_succeeded` 关着时退回记 Failed,停法照记。
 * 不论哪种,界面都不弹「这一轮没做完,接下来怎么办?」恢复卡,这次运行一律不学(不存回放路线、不自动上传、不进知识池,见 [LearnGate.learnable])。
 * [wire] 写进运行记录(`task_ended.stop`)和对话记录(`Turn.stop`)。
 */
enum class StopKind(val wire: String, val blocked: Boolean) {
    SegmentFailed("segment_failed", true),
    Guard("guard", true),
    Environment("environment", true),
    UserAbsent("user_absent", true),
    UserDropped("user_dropped", false);

    companion object {
        fun ofWire(s: String?): StopKind? = entries.firstOrNull { it.wire == s }

        /** end_not_done 的 subtype 里说的是环境(设备、App 用不了)的那几种。 */
        private val ENVIRONMENT_SUBTYPES = setOf("device_unavailable")

        /** 模型 end_not_done 写的 [subtype] 对应的停法;不是如实停下的几种为 null。 */
        fun ofSubtype(subtype: String?): StopKind? = if (subtype in ENVIRONMENT_SUBTYPES) Environment else null
    }
}

/** 这次运行为什么不能学:如实停下的停法([StopKind.wire])在前,运行中标下的原因在后;能学为空。 */
val TaskState.unlearnableReasons: List<String> get() = when (this) {
    is TaskState.Succeeded -> listOfNotNull(stop?.wire) + unlearnable
    is TaskState.Failed -> listOfNotNull(stop?.wire) + unlearnable
    else -> emptyList()
}

/** 加上运行中标下的不可学原因(去重);不是 Succeeded / Failed 原样返回。 */
fun TaskState.withUnlearnable(reasons: Collection<String>): TaskState {
    if (reasons.isEmpty()) return this
    return when (this) {
        is TaskState.Succeeded -> copy(unlearnable = (unlearnable + reasons).distinct())
        is TaskState.Failed -> copy(unlearnable = (unlearnable + reasons).distinct())
        else -> this
    }
}

/**
 * 为什么停下来等:由给出这个前置条件的能力定(核心不认识具体是什么)。[code] 是运行记录里 state 事件的名字,
 * [why] 是给用户看的说明(可为空),[resumable] 为 true 时用户可以点「继续」,否则条件满足后自动继续。
 * [needsYou] 为 true 时要用户在手机上动一下手才能接着做(界面上算「要你处理」,不只是等条件)。
 */
data class GateReason(val code: String, val why: String = "", val resumable: Boolean = false, val needsYou: Boolean = false) {
    /** 还没开始、排在开始队列里(并行已满、同一对话已有任务):轮到时自动开始,点「继续」不能让它插队。 */
    val queued: Boolean get() = code == QUEUED

    companion object {
        const val QUEUED = "queued"

        /** 排队等开始;[why] 是给用户看的那句(比如前面还有几个任务)。 */
        fun queued(why: String) = GateReason(QUEUED, why)
    }
}

/** 任务失败的来源。 */
enum class FailKind {
    /** Agent 调用 end_not_done,如实说做不成。 */
    GaveUp,
    /** 模型调用出错、返回异常,或停止操作却没有给出结果。 */
    Model,
    /** 操作保护触发,安全停止。 */
    Guard,
    StepLimit,
    /** 用户设的 Token 上限(每任务,或某个服务商每天)到了:和步数用完一样算没做完,不算模型出错。 */
    TokenLimit,
    /** 定时任务跑过了设置里的最长运行时间,停下;和预算用完一样,说明不了做法灵不灵。 */
    TimeLimit,
    /** 运行环境不满足或出错(手机操作助手、无障碍、没配模型、虚拟屏断开等)。 */
    Environment,
    /**
     * 已受理,执行它的任务服务或进程中途没了(被系统停掉、进程被杀)。
     * 打分和运行环境出错一样不算 Agent 的错;学东西、技能试用都不当成做不成(只有 [GaveUp]、[StepLimit]、[TokenLimit] 算)。
     */
    Interrupted,
}

