package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.net.ProxyFailure

/**
 * 程序生成的任务失败、停止原因(移植 Mika 3442bc68c):结构化的码加参数,界面按码取当前语言的文案
 * (app 的 `task/TaskFailureCopy.kt`)。core 不替界面选语言;[FailureTexts] 是界面装进来的翻译,
 * 没装(命令行评测、单测)时用 [FailureTexts.fallback] 的中文。
 * 参数里的服务端原话、模型名、服务商名原样带着,不翻译。模型自己写的放弃理由不带码,原样显示。
 */
sealed interface FailureCode {
    data class StepLimit(val maxSteps: Int) : FailureCode
    /** 收尾时进度已完成,模型却没给出结果。 */
    data object CloseoutNoResult : FailureCode
    data class NoNewData(val limit: Int) : FailureCode
    /** 步数到了上限、问过是否继续,收尾也没给出结果。 */
    data object CloseoutBudget : FailureCode
    /** 等用户超时,收尾也没给出交代。 */
    data object UserAbsent : FailureCode
    /** 任务做到时长上限。 */
    data object HardLimit : FailureCode
    /** 本任务的 Token 上限到了,收尾也没给出交代。 */
    data object TaskTokenLimit : FailureCode
    /** 已挂单 / 状态不再变化,收尾没写出小结。 */
    data object Settled : FailureCode
    /** 分段办的事前一段没办成。 */
    data object SegmentFailed : FailureCode
    /** 操作保护叫停,模型没写出小结。 */
    data object CloseoutGuard : FailureCode
    /** 到了运行上限,模型没写出小结。 */
    data object HostLimit : FailureCode
    data object NoAnswer : FailureCode
    data object ToolCallAsText : FailureCode
    /** 不是 [ModelError] 的异常(晃儿自己出的问题);[detail] 是异常原话。 */
    data class Internal(val detail: String) : FailureCode
    /** 守卫叫停;[code] 是守卫的码(原样显示),[why] 是说明,[target] 是反复操作的那个位置(只有 [GuardWhy.SameSpot] 用)。 */
    data class GuardStop(val code: String, val why: GuardWhy, val target: String? = null) : FailureCode

    data object ModelAuth : FailureCode
    data object IllegalHeader : FailureCode
    data object QuotaExceeded : FailureCode
    data class TaskBudget(val limit: Long) : FailureCode
    data class DailyBudget(val provider: String, val limit: Long) : FailureCode
    data object ProactiveBudget : FailureCode
    /** 闲晃服务端或网关给用户看的原话(按使用规则拒绝、闲晃网关的限流说法),原样显示。 */
    data class ServiceSaid(val text: String) : FailureCode
    /** [detail] 是服务端原话(已去掉末尾句号),没有为空;[model] 不知道为空。 */
    data class ModelNotFound(val model: String, val detail: String) : FailureCode
    data class ModelNotAvailable(val model: String) : FailureCode
    data class ToolsUnsupported(val model: String) : FailureCode
    data object ContextTooLong : FailureCode
    data object ContentRefused : FailureCode
    data object ContentBlocked : FailureCode
    /**
     * 回复读不懂:[detail] 是说明原话(没有为空);[gateway] 是服务端 error.message 原话(已去末尾句号);
     * [official] 是闲晃内置模型(不叫用户查 Base URL);[inStream] 是流式回复途中坏的。
     */
    data class BadResponse(val detail: String, val inStream: Boolean, val official: Boolean, val gateway: String?) : FailureCode
    data object ModelRateLimited : FailureCode
    /** [offline]:手机没联网;[official]:闲晃内置模型(不叫用户查 Base URL)。 */
    data class Network(val offline: Boolean, val official: Boolean) : FailureCode
    data object ProxyUnreachable : FailureCode
    data object ProxyAuthFailed : FailureCode
    data class Server(val status: Int) : FailureCode
    data object StreamCut : FailureCode
    data object ChatGptLimitReached : FailureCode
    data class ChatGptNotEligible(val detail: String) : FailureCode
    data class SignInExpired(val account: String) : FailureCode
    data class AccountPlanNotAllowed(val account: String, val detail: String) : FailureCode

    /** 运行记录里取消、异常中断的结束说明。 */
    data object Cancelled : FailureCode
    data object Aborted : FailureCode

    companion object {
        /** 模型错误对应的失败码。 */
        fun of(e: ModelError): FailureCode = when (e) {
            is ModelError.Auth -> ModelAuth
            is ModelError.IllegalHeader -> IllegalHeader
            is ModelError.QuotaExceeded -> QuotaExceeded
            is ModelError.TaskBudgetExceeded -> TaskBudget(e.limit)
            is ModelError.DailyBudgetExceeded -> DailyBudget(e.providerName, e.limit)
            is ModelError.ProactiveBudgetExceeded -> ProactiveBudget
            is ModelError.PolicyRefused -> ServiceSaid(policyReason(e))
            is ModelError.ModelNotFound -> ModelNotFound(e.model, if (e.detail.isEmpty()) "" else quoted(e.detail))
            is ModelError.ModelNotAvailable -> ModelNotAvailable(e.model)
            is ModelError.ToolsUnsupported -> ToolsUnsupported(e.model)
            is ModelError.ContextTooLong -> ContextTooLong
            is ModelError.ContentRefused -> ContentRefused
            is ModelError.ContentBlocked -> ContentBlocked
            is ModelError.BadResponse ->
                if (ModelError.saysContentBlocked(e.message.orEmpty())) ContentBlocked
                else BadResponse(e.detail, e.inStream, e.official, e.gatewayDetail?.let(::quoted))
            // 闲晃网关的原话(操作太快、同时进行的事情太多)直接说;别家服务商的限流按码给说法
            is ModelError.RateLimited -> if (e.detail.isNotEmpty()) ServiceSaid(e.detail) else ModelRateLimited
            is ModelError.Network -> Network(e.offline, e.official)
            is ModelError.Proxy -> when (e.failure) {
                ProxyFailure.Unreachable -> ProxyUnreachable
                ProxyFailure.AuthFailed -> ProxyAuthFailed
            }
            is ModelError.Server -> Server(e.status)
            is ModelError.StreamCut -> StreamCut
            is ModelError.ChatGptLimitReached -> ChatGptLimitReached
            is ModelError.ChatGptNotEligible -> ChatGptNotEligible(if (e.detail.isEmpty()) "" else quoted(e.detail))
            is ModelError.SignInExpired -> SignInExpired(e.account)
            is ModelError.AccountPlanNotAllowed -> AccountPlanNotAllowed(e.account, if (e.detail.isEmpty()) "" else quoted(e.detail))
        }
    }
}

/** 守卫叫停的说明。 */
enum class GuardWhy {
    RepeatingAction, SameSpot, StateCycle, SameState, NoProgressBlind, NoProgress, ReadLoop,
    FineAdjust, MakeUndo, DispatchBlocked, AccessibilityOff, TooManyFailures, SandboxLoop, Other,
}

/** 失败码 → 文字。界面启动时装上 [localized](按界面语言取资源);没装时用中文 [fallback]。 */
object FailureTexts {
    @Volatile var localized: ((FailureCode) -> String)? = null

    fun text(code: FailureCode): String = localized?.invoke(code) ?: fallback(code)

    /** 带码的失败结局,说明按当前语言给出。 */
    fun failed(code: FailureCode, kind: FailKind): TaskState.Failed = TaskState.Failed(text(code), kind, code)

    /** 没装界面翻译时的中文说法(命令行评测、单测按它认)。 */
    fun fallback(code: FailureCode): String = when (code) {
        is FailureCode.StepLimit -> "已达到 ${code.maxSteps} 步上限,任务没有完成。"
        FailureCode.CloseoutNoResult -> "任务进度已经完成,但模型没有给出结果。"
        is FailureCode.NoNewData -> "连续 ${code.limit} 次没有读到新数据,任务已停止。"
        FailureCode.CloseoutBudget -> "步数到了上限,已问过是否继续,任务已收尾,但模型没有给出结果。"
        FailureCode.UserAbsent -> "等你回答或接手超过时限没有回应,任务已结束,可以随时让晃儿接着做。"
        FailureCode.HardLimit -> "任务做了太久,已到时长上限,停在当前一步收尾。"
        FailureCode.TaskTokenLimit -> "本任务用的 Token 已到设置里定的上限,任务没有完成。可以在 设置 › 任务运行 调高或改成不限。"
        FailureCode.Settled -> "订单已经提交,当前状态已放在结果卡上;晃儿没能写出小结。可以在卡片上刷新状态或取消。"
        FailureCode.SegmentFailed -> "这件事分几段办,前面一段没办成,晃儿停在这里没有接着办后面的。"
        FailureCode.CloseoutGuard -> "已安全停止:操作保护叫停,模型没有写出小结。"
        FailureCode.HostLimit -> "任务到了运行上限,已停下收尾,模型没有写出小结。"
        FailureCode.NoAnswer -> "模型停止了操作,没有给出回答。"
        FailureCode.ToolCallAsText -> "模型的工具调用没有被服务端识别,原样作为文字返回了,没能执行。"
        is FailureCode.Internal ->
            "晃儿这边出了问题(${code.detail}),不是手机设置的原因。请稍后重试;一直不行可以在闲晃「关于闲晃 › 反馈问题」里反馈。"
        is FailureCode.GuardStop -> "已安全停止(${code.code}):${guardWhy(code.why, code.target)}。"
        FailureCode.ModelAuth -> "模型服务拒绝了请求:API Key 无效或没有权限。请在闲晃的 设置 › 模型 里检查 API Key 是否填写正确、是否有权使用该模型。"
        FailureCode.IllegalHeader -> "API Key 含有无法使用的字符。请在闲晃的 设置 › 模型 里只粘贴密钥本身，不要带说明文字、换行或表情。"
        FailureCode.QuotaExceeded -> "模型账户额度已用完,请检查服务商账户的余额或套餐。"
        is FailureCode.TaskBudget -> "本任务用的 Token 已到设置里定的上限(${code.limit}),任务没有完成。可以在 设置 › 任务运行 调高或改成不限。"
        is FailureCode.DailyBudget ->
            "服务商「${code.provider}」今天用的 Token 已到你定的每日上限(${code.limit}),任务没有完成。明天(本地日期)自动恢复,也可以在 设置 › 模型 › ${code.provider} 调高或改成不限。"
        // 主动能力的调用不在任务里发,正常不会走到这里;万一走到,只如实说明,不提示用户去改什么
        FailureCode.ProactiveBudget -> "主动能力已达到今天的预算上限。本地日期变更后会自动恢复。"
        is FailureCode.ServiceSaid -> code.text
        is FailureCode.ModelNotFound -> {
            // 404 不一定是模型名不对(地址不对,或网关、中转服务说的别的情况):有原话时照原话说,不断定模型不存在
            val check = if (code.model.isEmpty()) "请到设置 › 模型检查模型名和 Base URL 是否正确。"
                else "去设置 › 模型,检查模型名(要填完整的模型 ID,比如 Gemini 的模型名类似 gemini-flash-latest)或改用对应的预设。"
            when {
                code.detail.isNotEmpty() ->
                    (if (code.model.isEmpty()) "" else "调用模型「${code.model}」时") +
                        "服务端回复：${code.detail}。可能是模型名不对，或者服务那边暂时不可用。$check"
                code.model.isEmpty() -> "找不到该模型,$check"
                else -> "模型「${code.model}」在这个服务商那里不存在。$check"
            }
        }
        is FailureCode.ModelNotAvailable ->
            "模型「${code.model.ifEmpty { "当前模型" }}」这个账号没开通或没权限用。去设置 › 模型换一个模型，或到服务商后台开通。"
        is FailureCode.ToolsUnsupported ->
            "模型「${code.model.ifEmpty { "当前模型" }}」不支持调用工具,晃儿干活要靠工具。去设置 › 模型换一个会调用工具的模型。"
        FailureCode.ContextTooLong -> "对话内容超出了模型的上下文长度,请换用上下文更长的模型,或把任务拆小一些。"
        FailureCode.ContentRefused -> "模型拒绝处理该内容,请调整任务描述或换一个模型。"
        // 内容审核拦截不是接口配置问题:不叫用户查 Base URL;带截图时已去掉截图重发过一次,仍被拦(或没有可去的)才到这里
        FailureCode.ContentBlocked -> "这一步被模型服务的内容审核拦下了(多半是屏幕或对话里的内容触发了审核),不是设置的问题。" +
            "换种发法也没能过去,任务停在这里。可以换个说法或换个页面再让晃儿试,或者在设置 › 模型 里换一个模型。"
        is FailureCode.BadResponse -> {
            val head = if (code.detail.isEmpty()) "模型返回了无法解析的内容" else "模型返回了无法解析的内容: ${code.detail}"
            when {
                // 内置(官方)模型:地址和接口类型不是用户填的,优先照服务端原话说,绝不叫用户查 Base URL
                code.official && code.gateway != null ->
                    "闲晃服务端拒绝了这次请求：${code.gateway}。这不是你的设置问题，请稍后再试；一直不行可以在「关于闲晃 › 反馈问题」里反馈。"
                code.official -> {
                    val suffix = if (code.detail.isEmpty()) "" else "（${code.detail.take(120)}）"
                    "闲晃模型服务返回了异常响应$suffix。这不是你的设置问题，请稍后再试；一直不行可以在「关于闲晃 › 反馈问题」里反馈。"
                }
                // 自定义模型:优先展示服务端 error.message,并保留检查 Base URL 和接口类型的提示
                code.gateway != null -> "模型服务拒绝了请求：${code.gateway}。请检查 Base URL 和接口类型是否匹配。"
                // 流式回复途中坏了(坏帧、空流):已经重试过,多半是中转或服务商一时出错,不是地址配错
                code.inStream -> "$head。这是模型的流式回复途中出的错,重试后仍然如此,多半是中转服务或服务商暂时出错。请稍后再试,或换一个模型。"
                else -> "$head。请检查 Base URL 和接口类型是否匹配。"
            }
        }
        FailureCode.ModelRateLimited -> "模型服务限流,重试后仍然请求太频繁。请稍后再试,或检查账户的调用频率限制。"
        // 0.7.2.2:断网时照实说手机没联网、联网后能接着做;Base URL 只在用户自己填的模型(自定义服务商)那里提
        is FailureCode.Network -> when {
            code.offline -> "手机现在没联网(或网络不通),连不上模型服务,重试了几次还是不行。联网后点「从断点继续」就能接着做。" +
                if (code.official) "" else "如果网络是好的,再到设置 › 模型 检查 Base URL 是否正确。"
            code.official -> "网络不太好,连模型服务一直没回应,重试了几次还是不行。网络恢复后点「从断点继续」就能接着做。"
            else -> "连不上模型服务,重试了几次还是不行。请检查手机网络;网络正常的话,到设置 › 模型 检查 Base URL 是否正确。网络恢复后点「从断点继续」就能接着做。"
        }
        FailureCode.ProxyUnreachable ->
            "连不上网络代理,或代理没有转发这个请求,重试后仍然不通。请检查代理是否开着、设置 › 网络代理 里的地址和端口是否正确;不需要代理时把它清空。"
        FailureCode.ProxyAuthFailed -> "网络代理拒绝了账号或密码(HTTP 407)。请在设置 › 网络代理 里检查代理地址中的用户名和密码。"
        is FailureCode.Server -> "模型服务出错(HTTP ${code.status}),已自动重试仍不行,是服务那边的问题,请稍后再试。"
        FailureCode.StreamCut ->
            "模型的回复还没传完,连接就在上游被断开了,重试后仍然如此。常见原因是网络不稳,或中转服务、网关的空闲超时太短(模型长时间思考时容易碰上)。请稍后再试。"
        FailureCode.ChatGptLimitReached ->
            "ChatGPT 额度用完了,稍后再试。用量可以在 ChatGPT 设置 › 用量(chatgpt.com/settings/usage)查看;Plus 每 5 小时的额度和其他用 ChatGPT 登录的 App 共用。也可以先换一个模型。"
        is FailureCode.ChatGptNotEligible ->
            "这个账号不能在其他 App 里用 ChatGPT 额度(需要 Plus 或 Pro,并且所在地区和账号设置允许)。${if (code.detail.isEmpty()) "" else "服务端说明:${code.detail}。"}可以换一个模型。"
        is FailureCode.SignInExpired -> "${code.account} 登录已失效,请在设置 › 模型里重新用 ${code.account} 登录。"
        is FailureCode.AccountPlanNotAllowed ->
            "你的 ${code.account} 订阅档位不能用这个接口(HTTP 403)。${if (code.detail.isEmpty()) "" else "服务端说明:${code.detail}。"}可以改用 ${code.account} 的 API Key,或在设置 › 模型里换一个模型。"
        FailureCode.Cancelled -> "已取消"
        FailureCode.Aborted -> "任务异常中断"
    }

    private fun guardWhy(why: GuardWhy, target: String?): String = when (why) {
        GuardWhy.RepeatingAction -> "同一个操作反复执行仍没有效果"
        GuardWhy.SameSpot -> "在同一个页面上反复操作${target?.let { "「$it」" } ?: "同一个位置"},每次做完界面都回到原样,这一步一直没成"
        GuardWhy.StateCycle -> "一直在同样几个界面之间来回,没有进展"
        GuardWhy.SameState -> "反复回到同一个界面,没有进展"
        GuardWhy.NoProgressBlind -> "控件树读不到操作位置,连续操作后画面仍无可见变化,无法确认操作是否生效,已停止重试"
        GuardWhy.NoProgress -> "操作多次后画面一直没有变化"
        GuardWhy.ReadLoop -> "页面没有变化,反复读也读不出要找的内容"
        GuardWhy.FineAdjust -> "在同一个滚轮或步进控件上一格一格调了很多下,数值还没调到位,这样调不完"
        GuardWhy.MakeUndo -> "同一样东西建了又删、删了又建好几遍,每次建出来都不是要的样子,这样做不成"
        GuardWhy.DispatchBlocked -> "App 的窗口在晃儿的屏上读不到,点按和输入一直发不出去,重新打开也没好"
        GuardWhy.AccessibilityOff -> "闲晃的无障碍服务一直连不上,点按和输入发不出去。请到系统设置里看一下闲晃的无障碍开关是否还开着,再试一次"
        GuardWhy.TooManyFailures -> "操作连续失败"
        GuardWhy.SandboxLoop -> "同一条命令原样重复仍然失败"
        GuardWhy.Other -> "触发了操作保护"
    }
}

/** 引在句中的服务端原话:去掉末尾一个句号(原话自带的),由引它的句子补上自己的「。」;省略号(截短的「…」、「...」)不动。 */
internal fun quoted(detail: String): String =
    when {
        detail.endsWith("..") -> detail
        detail.endsWith(".") || detail.endsWith("。") -> detail.dropLast(1)
        else -> detail
    }
