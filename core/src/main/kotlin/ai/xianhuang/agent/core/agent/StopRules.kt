package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.net.ProxyFailure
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
        is Outcome.Failure -> TaskState.Failed(outcome.message, FailKind.GaveUp)
        else -> stop?.let(::guard)
    }

    /** 步数用完后的最后一轮调了工具(只给了 end_not_done):放弃按它结束,否则算步数用完。 */
    fun afterFinalTurn(outcome: Outcome?, maxSteps: Int): TaskState = when (outcome) {
        is Outcome.Failure -> TaskState.Failed(outcome.message, FailKind.GaveUp)
        else -> stepLimit(maxSteps)
    }

    /** 收尾请求本身失败或仍没交出结果时,按触发收尾的原因落结局,不谎报步数用完。 */
    fun closeoutFailed(reason: Closeout, maxSteps: Int): TaskState.Failed = when (reason) {
        Closeout.StepLimit -> stepLimit(maxSteps)
        Closeout.Completed -> TaskState.Failed("任务进度已经完成,但模型没有给出结果。", FailKind.Model)
        Closeout.NoNewData -> TaskState.Failed("连续 ${NewDataTracker.LIMIT} 次没有读到新数据,任务已停止。", FailKind.Guard)
        Closeout.Budget -> TaskState.Failed("步数到了上限,已问过是否继续,任务已收尾,但模型没有给出结果。", FailKind.Guard)
        Closeout.UserAbsent -> TaskState.Failed(USER_ABSENT, FailKind.GaveUp)
        Closeout.HardLimit -> TaskState.Failed("任务做了太久,已到时长上限,停在当前一步收尾。", FailKind.Guard)
        Closeout.TokenLimit -> TaskState.Failed(TOKEN_LIMIT, FailKind.TokenLimit)
        Closeout.Settled -> TaskState.Failed(SETTLED, FailKind.Model)
        Closeout.SegmentFailed -> TaskState.Failed(SEGMENT_FAILED, FailKind.GaveUp)
    }

    /** 路书分段取:前一段没办成、收尾也没给出交代时的结局。 */
    const val SEGMENT_FAILED = "这件事分几段办,前面一段没办成,晃儿停在这里没有接着办后面的。"

    /** 已挂单 / 状态不再变化、结果卡已出,收尾的那一问却没给出交代时的结局。 */
    const val SETTLED = "订单已经提交,当前状态已放在结果卡上;晃儿没能写出小结。可以在卡片上刷新状态或取消。"

    /** 本任务的 Token 上限到了、收尾也没给出交代时的结局。 */
    const val TOKEN_LIMIT = "本任务用的 Token 已到设置里定的上限,任务没有完成。可以在 设置 › 干活时 调高或改成不限。"

    /** 等用户超时、收尾也没给出交代时的结局。 */
    const val USER_ABSENT = "等你回答或接手超过时限没有回应,任务已结束,可以随时让晃儿接着做。"

    fun stepLimit(maxSteps: Int) = TaskState.Failed("已达到 $maxSteps 步上限,任务没有完成。", FailKind.StepLimit)

    /** 提醒过一次,模型仍然回了空话(或又被输出上限截断)。 */
    fun noAnswer() = TaskState.Failed("模型停止了操作,没有给出回答。", FailKind.Model)

    /** 退回过一次,模型的工具调用又以文字形式回来了(见 [LeakedToolCall]):不把原样的标记当回答交出。 */
    fun toolCallAsText() = TaskState.Failed("模型的工具调用没有被服务端识别,原样作为文字返回了,没能执行。", FailKind.Model)

    /** 模型调用失败(重试过仍不行,或重试也没用)。 */
    fun modelFailed(e: Throwable): TaskState.Failed = when (e) {
        // 用户自己设的 Token 上限拦下的:不是模型出错
        is ModelError.TaskBudgetExceeded, is ModelError.DailyBudgetExceeded -> TaskState.Failed(userReason(e as ModelError), FailKind.TokenLimit)
        is ModelError.ProactiveBudgetExceeded -> TaskState.Failed(userReason(e), FailKind.TokenLimit)
        is ModelError -> TaskState.Failed(userReason(e), FailKind.Model)
        else -> TaskState.Failed(internalReason(e), FailKind.Model)
    }

    /** 不是 [ModelError] 的异常:晃儿自己出的问题,不是手机设置的事;说清楚、建议重试或反馈。 */
    fun internalReason(e: Throwable): String =
        "晃儿这边出了问题(${e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName}),不是手机设置的原因。请稍后重试;一直不行可以在闲晃「关于 › 反馈问题」里反馈。"

    fun guard(v: GuardVerdict): TaskState.Failed {
        val treeBlind = v.evidence["treeBlind"] == kotlinx.serialization.json.JsonPrimitive(true)
        val where = (v.evidence["target"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        val why = when (v.code) {
            "repeating_action" -> "同一个操作反复执行仍没有效果"
            "same_spot" -> "在同一个页面上反复操作${where?.let { "「$it」" } ?: "同一个位置"},每次做完界面都回到原样,这一步一直没成"
            "state_cycle" -> "一直在同样几个界面之间来回,没有进展"
            "same_state" -> "反复回到同一个界面,没有进展"
            "no_progress" -> if (treeBlind) "控件树读不到操作位置,连续操作后画面仍无可见变化,无法确认操作是否生效,已停止重试"
                else "操作多次后画面一直没有变化"
            "read_loop" -> "页面没有变化,反复读也读不出要找的内容"
            "fine_adjust" -> "在同一个滚轮或步进控件上一格一格调了很多下,数值还没调到位,这样调不完"
            "make_undo" -> "同一样东西建了又删、删了又建好几遍,每次建出来都不是要的样子,这样做不成"
            "dispatch_blocked" -> "App 的窗口在晃儿的屏上读不到,点按和输入一直发不出去,重新打开也没好"
            "accessibility_off" -> "闲晃的无障碍服务一直连不上,点按和输入发不出去。请到系统设置里看一下闲晃的无障碍开关是否还开着,再试一次"
            "too_many_failures" -> "操作连续失败"
            "sandbox_loop" -> "同一条命令原样重复仍然失败"
            else -> "触发了操作保护"
        }
        return TaskState.Failed("已安全停止(${v.code}):$why。", FailKind.Guard)
    }
}

internal fun userReason(e: ModelError): String = when (e) {
    is ModelError.Auth -> "模型服务拒绝了请求:API Key 无效或没有权限。请在闲晃的 设置 › 模型 里检查 API Key 是否填写正确、是否有权使用该模型。"
    is ModelError.IllegalHeader -> "API Key 含有无法使用的字符。请在闲晃的 设置 › 模型 里只粘贴密钥本身，不要带说明文字、换行或表情。"
    is ModelError.QuotaExceeded -> "模型账户额度已用完,请检查服务商账户的余额或套餐。"
    is ModelError.TaskBudgetExceeded -> "本任务用的 Token 已到设置里定的上限(${e.limit}),任务没有完成。可以在 设置 › 干活时 调高或改成不限。"
    is ModelError.DailyBudgetExceeded ->
        "服务商「${e.providerName}」今天用的 Token 已到你定的每日上限(${e.limit}),任务没有完成。明天(本地日期)自动恢复,也可以在 设置 › 模型 › ${e.providerName} 调高或改成不限。"
    // 主动能力的调用不在任务里发,正常不会走到这里;万一走到,只如实说明,不提示用户去改什么
    is ModelError.ProactiveBudgetExceeded -> "主动能力已达到今天的预算上限。本地日期变更后会自动恢复。"
    is ModelError.PolicyRefused -> policyReason(e)
    is ModelError.ModelNotFound -> {
        // 404 不一定是模型名不对(地址不对,或网关、中转服务说的别的情况):有原话时照原话说,不断定模型不存在
        val check = if (e.model.isEmpty()) "请到设置 › 模型检查模型名和 Base URL 是否正确。"
            else "去设置 › 模型,检查模型名(要填完整的模型 ID,比如 Gemini 的模型名类似 gemini-flash-latest)或改用对应的预设。"
        when {
            e.detail.isNotEmpty() ->
                (if (e.model.isEmpty()) "" else "调用模型「${e.model}」时") +
                    "服务端回复：${quoted(e.detail)}。可能是模型名不对，或者服务那边暂时不可用。$check"
            e.model.isEmpty() -> "找不到该模型,$check"
            else -> "模型「${e.model}」在这个服务商那里不存在。$check"
        }
    }
    is ModelError.ModelNotAvailable ->
        "模型「${e.model.ifEmpty { "当前模型" }}」这个账号没开通或没权限用。去设置 › 模型换一个模型，或到服务商后台开通。"
    is ModelError.ToolsUnsupported ->
        "模型「${e.model.ifEmpty { "当前模型" }}」不支持调用工具,Huanger 干活要靠工具。去设置 › 模型换一个会调用工具的模型。"
    is ModelError.ContextTooLong -> "对话内容超出了模型的上下文长度,请换用上下文更长的模型,或把任务拆小一些。"
    is ModelError.ContentRefused -> "模型拒绝处理该内容,请调整任务描述或换一个模型。"
    // 内容审核拦截不是接口配置问题:不叫用户查 Base URL;带截图时已去掉截图重发过一次,仍被拦(或没有可去的)才到这里
    is ModelError.ContentBlocked -> "这一步被模型服务的内容审核拦下了(多半是屏幕或对话里的内容触发了审核),不是设置的问题。" +
        "换种发法也没能过去,任务停在这里。可以换个说法或换个页面再让晃儿试,或者在设置 › 模型 里换一个模型。"
    is ModelError.BadResponse -> when {
        ModelError.saysContentBlocked(e.message.orEmpty()) -> userReason(ModelError.ContentBlocked())
        // 内置(官方)模型:地址和接口类型不是用户填的,优先照服务端 error.message 原话说,无原话时说明是服务响应异常,绝不叫用户查 Base URL
        e.official && e.gatewayDetail != null ->
            "闲晃服务端拒绝了这次请求：${quoted(e.gatewayDetail)}。这不是你的设置问题，请稍后再试；一直不行可以在「关于 › 反馈问题」里反馈。"
        e.official -> {
            val detail = e.message.orEmpty().removePrefix("模型返回了无法解析的内容: ").removePrefix("模型返回了无法解析的内容").trim()
            val suffix = if (detail.isEmpty()) "" else "（${detail.take(120)}）"
            "闲晃模型服务返回了异常响应$suffix。这不是你的设置问题，请稍后再试；一直不行可以在「关于 › 反馈问题」里反馈。"
        }
        // 自定义模型:优先展示服务端 error.message,并保留检查 Base URL 和接口类型的提示
        e.gatewayDetail != null -> "模型服务拒绝了请求：${quoted(e.gatewayDetail)}。请检查 Base URL 和接口类型是否匹配。"
        else -> "${e.message}。请检查 Base URL 和接口类型是否匹配。"
    }
    is ModelError.RateLimited ->
        // 闲晃网关的原话(操作太快、同时进行的事情太多)直接说;别家服务商的限流照旧提示查调用频率
        if (e.detail.isNotEmpty()) e.detail
        else "模型服务限流,重试后仍然请求太频繁。请稍后再试,或检查账户的调用频率限制。"
    // 0.7.2.2:断网时照实说手机没联网、联网后能接着做;Base URL 只在用户自己填的模型(自定义服务商)那里提
    is ModelError.Network -> when {
        e.offline -> "手机现在没联网(或网络不通),连不上模型服务,重试了几次还是不行。联网后点「从断点继续」就能接着做。" +
            if (e.official) "" else "如果网络是好的,再到设置 › 模型 检查 Base URL 是否正确。"
        e.official -> "网络不太好,连模型服务一直没回应,重试了几次还是不行。网络恢复后点「从断点继续」就能接着做。"
        else -> "连不上模型服务,重试了几次还是不行。请检查手机网络;网络正常的话,到设置 › 模型 检查 Base URL 是否正确。网络恢复后点「从断点继续」就能接着做。"
    }
    is ModelError.Proxy -> when (e.failure) {
        ProxyFailure.Unreachable ->
            "连不上网络代理,或代理没有转发这个请求,重试后仍然不通。请检查代理是否开着、设置 › 网络代理 里的地址和端口是否正确;不需要代理时把它清空。"
        ProxyFailure.AuthFailed -> "网络代理拒绝了账号或密码(HTTP 407)。请在设置 › 网络代理 里检查代理地址中的用户名和密码。"
    }
    is ModelError.Server -> "模型服务出错(HTTP ${e.status}),已自动重试仍不行,是服务那边的问题,请稍后再试。"
    is ModelError.StreamCut ->
        "模型的回复还没传完,连接就在上游被断开了,重试后仍然如此。常见原因是网络不稳,或中转服务、网关的空闲超时太短(模型长时间思考时容易碰上)。请稍后再试。"
    is ModelError.ChatGptLimitReached ->
        "ChatGPT 额度用完了,稍后再试。用量可以在 ChatGPT 设置 › 用量(chatgpt.com/settings/usage)查看;Plus 每 5 小时的额度和其他用 ChatGPT 登录的 App 共用。也可以先换一个模型。"
    is ModelError.ChatGptNotEligible ->
        "这个账号不能在其他 App 里用 ChatGPT 额度(需要 Plus 或 Pro,并且所在地区和账号设置允许)。${if (e.detail.isEmpty()) "" else "服务端说明:${quoted(e.detail)}。"}可以换一个模型。"
    is ModelError.SignInExpired -> "${e.account} 登录已失效,请在设置 › 模型里重新用 ${e.account} 登录。"
    is ModelError.AccountPlanNotAllowed ->
        "你的 ${e.account} 订阅档位不能用这个接口(HTTP 403)。${if (e.detail.isEmpty()) "" else "服务端说明:${quoted(e.detail)}。"}可以改用 ${e.account} 的 API Key,或在设置 › 模型里换一个模型。"
}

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

/** 引在句中的服务端原话:去掉末尾一个句号(原话自带的),由引它的句子补上自己的「。」;省略号(截短的「…」、「...」)不动。 */
private fun quoted(detail: String): String =
    when {
        detail.endsWith("..") -> detail
        detail.endsWith(".") || detail.endsWith("。") -> detail.dropLast(1)
        else -> detail
    }
