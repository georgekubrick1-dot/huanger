package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.guard.GuardVerdict
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.tool.Outcome

/**
 * 停止规则:任务什么时候、以什么结局结束(放弃、守卫叫停、模型出错、没给出回答、步数用完)。办完不在这里:
 * 不带工具调用的回复就是回答,由循环核对后交出。纯函数;结局里给用户看的说明不发给模型。
 */
internal object StopRules {
    /** 一个动作执行完之后:放弃了就按它结束;否则守卫([stop],屏幕守卫或不动屏幕的工具的守卫)叫停了就停。都没有为 null,接着做。 */
    fun afterAction(outcome: Outcome?, stop: GuardVerdict?): TaskState? = when (outcome) {
        is Outcome.Failure -> gaveUp(outcome)
        else -> stop?.let(::guard)
    }

    /** 步数用完后的最后一轮调了工具(只给了 end_not_done):放弃按它结束,否则算步数用完。 */
    fun afterFinalTurn(outcome: Outcome?, maxSteps: Int): TaskState = when (outcome) {
        is Outcome.Failure -> gaveUp(outcome)
        else -> stepLimit(maxSteps)
    }

    /** 模型调 end_not_done 放弃:说的是设备、App 用不了的(subtype)记成环境受阻(P1),别的照旧是放弃。 */
    private fun gaveUp(o: Outcome.Failure) = TaskState.Failed(o.message, FailKind.GaveUp, stop = StopKind.ofSubtype(o.subtype))

    /** 这几种收尾是如实停下(P1):分段没办成、守卫叫停、等用户超时没人理。其余收尾为 null。 */
    fun honestStop(reason: Closeout): StopKind? = when (reason) {
        Closeout.SegmentFailed -> StopKind.SegmentFailed
        Closeout.Guard -> StopKind.Guard
        Closeout.UserAbsent -> StopKind.UserAbsent
        else -> null
    }

    /**
     * 如实停下的收尾([honestStop])结局固定(P1,R1-05):不管模型收尾时是回了一段文字、调了 end_not_done 还是什么都没交,
     * 都记受阻没办成;回的那段文字照样给用户看(作为失败说明)。用户中途停下的(Cancelled)不改。别的收尾原样返回。
     */
    fun settleCloseout(reason: Closeout, end: TaskState): TaskState {
        val stop = honestStop(reason) ?: return end
        return when (end) {
            is TaskState.Failed -> end.copy(stop = end.stop ?: stop)
            is TaskState.Succeeded -> closeoutFailed(reason, 0).let { f ->
                TaskState.Failed(end.answer.ifBlank { f.reason }, f.kind, if (end.answer.isBlank()) f.code else null, stop = stop, unlearnable = end.unlearnable)
            }
            else -> end
        }
    }

    /**
     * 前面一段点名的 App 本机没装、这次什么都没碰就收尾了([seg],见 [AgentLoopSegmentGuard.unreachable]):
     * 和模型写了 `<segment_done ok="no">` 是同一种停法,结局固定为分段没办成(0.7.3.8 线 α 第 2 条,R1 问题 2)。
     * 模型回的一段说明(办成)或 end_not_done(放弃)都改记受阻没办成,原话照样给用户看,不弹恢复卡。
     * 已经有停法的(用户说算了、等用户超时、守卫叫停)、用户中途停下的、模型出错或上限用完的不改;[seg] 为 null 原样返回。
     */
    fun settleUnreachable(seg: TaskSegment?, end: TaskState): TaskState {
        if (seg == null) return end
        return when {
            end is TaskState.Succeeded && end.stop == null -> closeoutFailed(Closeout.SegmentFailed, 0).let { f ->
                TaskState.Failed(end.answer.ifBlank { f.reason }, f.kind, if (end.answer.isBlank()) f.code else null, stop = StopKind.SegmentFailed,
                    unlearnable = end.unlearnable)
            }
            end is TaskState.Failed && end.stop == null && end.kind == FailKind.GaveUp -> end.copy(stop = StopKind.SegmentFailed)
            else -> end
        }
    }

    /** 收尾请求本身失败或仍没交出结果时,按触发收尾的原因落结局,不谎报步数用完。 */
    fun closeoutFailed(reason: Closeout, maxSteps: Int): TaskState.Failed = when (reason) {
        Closeout.StepLimit -> stepLimit(maxSteps)
        Closeout.Completed -> FailureTexts.failed(FailureCode.CloseoutNoResult, FailKind.Model)
        Closeout.NoNewData -> FailureTexts.failed(FailureCode.NoNewData(NewDataTracker.LIMIT), FailKind.Guard)
        Closeout.Budget -> FailureTexts.failed(FailureCode.CloseoutBudget, FailKind.Guard)
        Closeout.UserAbsent -> FailureTexts.failed(FailureCode.UserAbsent, FailKind.GaveUp).copy(stop = StopKind.UserAbsent)
        Closeout.HardLimit -> FailureTexts.failed(FailureCode.HardLimit, FailKind.Guard)
        Closeout.TokenLimit -> FailureTexts.failed(FailureCode.TaskTokenLimit, FailKind.TokenLimit)
        Closeout.Settled -> FailureTexts.failed(FailureCode.Settled, FailKind.Model)
        Closeout.SegmentFailed -> FailureTexts.failed(FailureCode.SegmentFailed, FailKind.GaveUp).copy(stop = StopKind.SegmentFailed)
        Closeout.Guard -> FailureTexts.failed(FailureCode.CloseoutGuard, FailKind.Guard).copy(stop = StopKind.Guard)
        Closeout.HostLimit -> FailureTexts.failed(FailureCode.HostLimit, FailKind.StepLimit)
    }

    fun stepLimit(maxSteps: Int) = FailureTexts.failed(FailureCode.StepLimit(maxSteps), FailKind.StepLimit)

    /** 提醒过一次,模型仍然回了空话(或又被输出上限截断)。 */
    fun noAnswer() = FailureTexts.failed(FailureCode.NoAnswer, FailKind.Model)

    /** 退回过一次,模型的工具调用又以文字形式回来了(见 [LeakedToolCall]):不把原样的标记当回答交出。 */
    fun toolCallAsText() = FailureTexts.failed(FailureCode.ToolCallAsText, FailKind.Model)

    /** 模型调用失败(重试过仍不行,或重试也没用)。 */
    fun modelFailed(e: Throwable): TaskState.Failed = when (e) {
        // 用户自己设的 Token 上限拦下的:不是模型出错
        is ModelError.TaskBudgetExceeded, is ModelError.DailyBudgetExceeded, is ModelError.ProactiveBudgetExceeded ->
            FailureTexts.failed(FailureCode.of(e as ModelError), FailKind.TokenLimit)
        is ModelError -> FailureTexts.failed(FailureCode.of(e), FailKind.Model)
        else -> FailureTexts.failed(internalCode(e), FailKind.Model)
    }

    /** 不是 [ModelError] 的异常:晃儿自己出的问题,不是手机设置的事;说清楚、建议重试或反馈。 */
    fun internalReason(e: Throwable): String = FailureTexts.text(internalCode(e))

    private fun internalCode(e: Throwable) =
        FailureCode.Internal(e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName.orEmpty())

    fun guard(v: GuardVerdict): TaskState.Failed {
        val treeBlind = v.evidence["treeBlind"] == kotlinx.serialization.json.JsonPrimitive(true)
        val where = (v.evidence["target"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        val why = when (v.code) {
            "repeating_action" -> GuardWhy.RepeatingAction
            "same_spot" -> GuardWhy.SameSpot
            "state_cycle" -> GuardWhy.StateCycle
            "same_state" -> GuardWhy.SameState
            "no_progress" -> if (treeBlind) GuardWhy.NoProgressBlind else GuardWhy.NoProgress
            "read_loop" -> GuardWhy.ReadLoop
            "fine_adjust" -> GuardWhy.FineAdjust
            "make_undo" -> GuardWhy.MakeUndo
            "dispatch_blocked" -> GuardWhy.DispatchBlocked
            "accessibility_off" -> GuardWhy.AccessibilityOff
            "too_many_failures" -> GuardWhy.TooManyFailures
            "sandbox_loop" -> GuardWhy.SandboxLoop
            else -> GuardWhy.Other
        }
        return FailureTexts.failed(FailureCode.GuardStop(v.code, why, where.takeIf { why == GuardWhy.SameSpot }), FailKind.Guard)
    }
}

/** 模型错误给用户看的说明(按界面语言,见 [FailureTexts])。 */
internal fun userReason(e: ModelError): String = FailureTexts.text(FailureCode.of(e))

/**
 * 闲晃服务端按规则拒的:有原话照原话说(重试没用);没有原话时按错误码给一句真实原因,
 * 要升级的说去升级闲晃,服务暂停的说稍后再试,都不让用户去翻手机设置。
 */
internal fun policyReason(e: ModelError.PolicyRefused): String =
    (when (e.code) {
        "quota_exceeded" -> ModelError.PolicyRefused.dailyLimitWording(e.detail)
        "steps_limit" -> if (e.detail.isBlank()) "" else ModelError.PolicyRefused.stepsLimitWording(e.detail, null)
        "device_limit" -> if (e.detail.isBlank()) "" else ModelError.PolicyRefused.deviceLimitWording(e.detail)
        else -> e.detail
    }).ifBlank {
    when (e.code) {
        "upgrade_required" -> "闲晃需要升级到新版本才能继续用,请到「关于」里检查更新后再试。"
        "service_paused" -> "闲晃服务暂时暂停,请稍后再试。"
        "out_of_credits" -> "闲晃的点数用完了,明天再来。"
        "steps_limit" -> ModelError.PolicyRefused.stepsLimitWording("", null)
        "device_limit" -> ModelError.PolicyRefused.DEVICE_LIMIT_REACHED
        "device_accounts_limit" -> "这台手机近期登录的账号太多了,暂时不能再换账号。"
        "banned" -> "这个账号已被暂停使用,可以到闲晃的 设置 › 账号 里申诉。"
        else -> "闲晃服务拒绝了这次请求(${e.code}),请稍后再试。"
    }
}
