package ai.xianhuang.agent.task

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.agent.FailureCode
import ai.xianhuang.agent.core.agent.GuardWhy
import ai.xianhuang.agent.i18n.tr

/**
 * 失败码 → 当前界面语言的文案(移植 Mika 3442bc68c);core 的失败、停止原因都从这里取字
 * (启动时装进 [ai.xianhuang.agent.core.agent.FailureTexts])。
 * 不带码的失败(模型自己说的放弃理由、旧记录里存的文字)原样显示;闲晃服务端的原话([FailureCode.ServiceSaid])也原样显示。
 */
internal fun failureText(code: FailureCode): String = when (code) {
    is FailureCode.StepLimit -> tr(R.string.task_fail_step_limit, code.maxSteps)
    FailureCode.CloseoutNoResult -> tr(R.string.task_fail_closeout_no_result)
    is FailureCode.NoNewData -> tr(R.string.task_fail_no_new_data, code.limit)
    FailureCode.CloseoutBudget -> tr(R.string.task_fail_closeout_budget)
    FailureCode.UserAbsent -> tr(R.string.task_fail_user_absent)
    FailureCode.HardLimit -> tr(R.string.task_fail_hard_limit)
    FailureCode.TaskTokenLimit -> tr(R.string.task_fail_task_token_limit)
    FailureCode.Settled -> tr(R.string.task_fail_settled)
    FailureCode.SegmentFailed -> tr(R.string.task_fail_segment_failed)
    FailureCode.CloseoutGuard -> tr(R.string.task_fail_closeout_guard)
    FailureCode.HostLimit -> tr(R.string.task_fail_host_limit)
    FailureCode.NoAnswer -> tr(R.string.task_fail_no_answer)
    FailureCode.ToolCallAsText -> tr(R.string.task_fail_tool_call_as_text)
    is FailureCode.Internal -> tr(R.string.task_fail_internal, code.detail)
    is FailureCode.GuardStop -> tr(R.string.task_fail_guard_stop, code.code, guardWhy(code.why, code.target))
    FailureCode.ModelAuth -> tr(R.string.task_fail_auth)
    FailureCode.IllegalHeader -> tr(R.string.task_fail_illegal_header)
    FailureCode.QuotaExceeded -> tr(R.string.task_fail_quota)
    is FailureCode.TaskBudget -> tr(R.string.task_fail_task_budget, code.limit)
    is FailureCode.DailyBudget -> tr(R.string.task_fail_daily_budget, code.provider, code.limit)
    FailureCode.ProactiveBudget -> tr(R.string.task_fail_proactive_budget)
    is FailureCode.ServiceSaid -> code.text
    is FailureCode.ModelNotFound -> {
        val check = tr(if (code.model.isEmpty()) R.string.task_fail_check_generic else R.string.task_fail_check_named)
        when {
            code.detail.isNotEmpty() && code.model.isNotEmpty() -> tr(R.string.task_fail_not_found_said_named, code.model, code.detail, check)
            code.detail.isNotEmpty() -> tr(R.string.task_fail_not_found_said, code.detail, check)
            code.model.isEmpty() -> tr(R.string.task_fail_not_found_generic, check)
            else -> tr(R.string.task_fail_not_found_named, code.model, check)
        }
    }
    is FailureCode.ModelNotAvailable -> tr(R.string.task_fail_not_available, code.model.ifEmpty { tr(R.string.task_fail_current_model) })
    is FailureCode.ToolsUnsupported -> tr(R.string.task_fail_tools_unsupported, code.model.ifEmpty { tr(R.string.task_fail_current_model) })
    FailureCode.ContextTooLong -> tr(R.string.task_fail_context_too_long)
    FailureCode.ContentRefused -> tr(R.string.task_fail_content_refused)
    FailureCode.ContentBlocked -> tr(R.string.task_fail_content_blocked)
    is FailureCode.BadResponse -> when {
        code.official && code.gateway != null -> tr(R.string.task_fail_official_rejected, code.gateway)
        code.official ->
            if (code.detail.isEmpty()) tr(R.string.task_fail_official_bad_response)
            else tr(R.string.task_fail_official_bad_response_detail, code.detail.take(120))
        code.gateway != null -> tr(R.string.task_fail_gateway_rejected, code.gateway)
        else -> {
            val head = if (code.detail.isEmpty()) tr(R.string.task_fail_bad_response_head)
                else tr(R.string.task_fail_bad_response_head_detail, code.detail)
            tr(if (code.inStream) R.string.task_fail_bad_response_stream else R.string.task_fail_bad_response_config, head)
        }
    }
    FailureCode.ModelRateLimited -> tr(R.string.task_fail_rate_limited)
    is FailureCode.Network -> tr(
        when {
            code.offline && code.official -> R.string.task_fail_network_offline_official
            code.offline -> R.string.task_fail_network_offline
            code.official -> R.string.task_fail_network_official
            else -> R.string.task_fail_network
        },
    )
    FailureCode.ProxyUnreachable -> tr(R.string.task_fail_proxy_unreachable)
    FailureCode.ProxyAuthFailed -> tr(R.string.task_fail_proxy_auth)
    is FailureCode.Server -> tr(R.string.task_fail_server, code.status)
    FailureCode.StreamCut -> tr(R.string.task_fail_stream_cut)
    FailureCode.ChatGptLimitReached -> tr(R.string.task_fail_chatgpt_limit)
    is FailureCode.ChatGptNotEligible ->
        if (code.detail.isEmpty()) tr(R.string.task_fail_chatgpt_not_eligible) else tr(R.string.task_fail_chatgpt_not_eligible_detail, code.detail)
    is FailureCode.SignInExpired -> tr(R.string.task_fail_sign_in_expired, code.account)
    is FailureCode.AccountPlanNotAllowed ->
        if (code.detail.isEmpty()) tr(R.string.task_fail_plan_not_allowed, code.account)
        else tr(R.string.task_fail_plan_not_allowed_detail, code.account, code.detail)
    FailureCode.Cancelled -> tr(R.string.task_fail_cancelled)
    FailureCode.Aborted -> tr(R.string.task_fail_aborted)
}

private fun guardWhy(why: GuardWhy, target: String?): String = when (why) {
    GuardWhy.SameSpot ->
        if (target != null) tr(R.string.task_fail_guard_same_spot, target) else tr(R.string.task_fail_guard_same_spot_generic)
    else -> tr(
        when (why) {
            GuardWhy.RepeatingAction -> R.string.task_fail_guard_repeating
            GuardWhy.StateCycle -> R.string.task_fail_guard_state_cycle
            GuardWhy.SameState -> R.string.task_fail_guard_same_state
            GuardWhy.NoProgressBlind -> R.string.task_fail_guard_no_progress_blind
            GuardWhy.NoProgress -> R.string.task_fail_guard_no_progress
            GuardWhy.ReadLoop -> R.string.task_fail_guard_read_loop
            GuardWhy.FineAdjust -> R.string.task_fail_guard_fine_adjust
            GuardWhy.MakeUndo -> R.string.task_fail_guard_make_undo
            GuardWhy.DispatchBlocked -> R.string.task_fail_guard_dispatch_blocked
            GuardWhy.AccessibilityOff -> R.string.task_fail_guard_accessibility_off
            GuardWhy.TooManyFailures -> R.string.task_fail_guard_failures
            GuardWhy.SandboxLoop -> R.string.task_fail_guard_sandbox_loop
            GuardWhy.SameSpot, GuardWhy.Other -> R.string.task_fail_guard_other
        },
    )
}
