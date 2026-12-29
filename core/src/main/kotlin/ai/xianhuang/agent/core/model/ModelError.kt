package ai.xianhuang.agent.core.model

import ai.xianhuang.agent.core.net.ProxyFailure

sealed class ModelError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Auth : ModelError("登录已失效，请重新登录闲晃账号")
    /**
     * 请求头的值含有 OkHttp 拒绝的字符(换行、其它控制字符、非 ASCII)。在调用 `header()` 之前抛出,
     * 避免构造 Request 时 [IllegalArgumentException] 把进程打掉。消息里不带头的原文,免得把 Key 打进日志。
     * [header] 只是头的名字。(移植上游 Mika #660)
     */
    class IllegalHeader(val header: String) : ModelError("请求头含有无法使用的字符")
    /** 服务商账户的额度、余额用完(别家 402、insufficient_quota)。闲晃自己的每日上限是 [PolicyRefused] quota_exceeded,点数是 out_of_credits。 */
    class QuotaExceeded : ModelError("模型账户额度已用完")
    /** 本任务已报告的 Token 用到了用户设的上限(见 RunUsageTally):这次请求没有发出。 */
    class TaskBudgetExceeded(val limit: Long, val used: Long) : ModelError("本任务的 Token 用量已到上限")
    /** 这家服务商本地今天已报告的 Token 用到了用户设的每日上限:这次请求没有发出。[providerName] 只用来告诉用户是哪一家。 */
    class DailyBudgetExceeded(val providerName: String, val limit: Long, val used: Long) : ModelError("这家服务商今天的 Token 用量已到上限")
    /**
     * 主动能力今天(本地日历日,各服务商合计)的已报告用量达到它自己的预算;不发请求。
     * [byCalls] 为真时到的是请求次数的上限,[limit]、[used] 是次数;否则是 Token。
     * 只会出现在主动能力的后台调用里,调用方应安静停下,不当作用户任务的失败去提示。见 [ai.xianhuang.agent.core.usage.ProactiveBudget]。
     */
    class ProactiveBudgetExceeded(val limit: Long, val used: Long, val byCalls: Boolean = false) : ModelError("主动能力今日的预算已用完")
    /**
     * 限流,过一会儿再试可能就好(照常重试)。[detail] 是闲晃网关给用户看的原话(429 rate_limited「操作太快了…」、
     * too_many_concurrent「同时进行的事情太多了…」),重试仍不行时照原话说;别家服务商的限流为空。
     */
    class RateLimited(val retryAfterMs: Long?, val detail: String = "") : ModelError(detail.ifEmpty { "请求太频繁,请稍后再试" })
    class ContextTooLong : ModelError("对话内容超出模型上下文长度")
    /**
     * 闲晃网关按使用规则拒了这次请求(账号被暂停、设备超限、这一小时步数到顶、服务暂停……):[code] 是网关的错误码
     * (见 [POLICY_CODES]),[detail] 是网关给用户看的原话。重试没用,按原话告诉用户(旧原话里不存在的入口、缺的恢复时间由 [stepsLimitWording] 等补正)。
     */
    class PolicyRefused(val code: String, val detail: String) : ModelError(detail.ifEmpty { "闲晃暂时拒绝了这次请求" }) {
        companion object {
            // quota_exceeded:当天次数或额度用完(含风控降额),重试没用,照服务端原话说,不说成「限流」
            // out_of_credits(402):闲晃点数用完,不是服务商账户欠费,同样照原话说
            // upgrade_required(403/426):后台设了最低版本,这个版本太旧,要升级闲晃才行,不是 Key 或权限的问题
            val POLICY_CODES = setOf("banned", "device_limit", "device_accounts_limit", "steps_limit", "service_paused", "quota_exceeded", "out_of_credits", "upgrade_required")

            /** 闲晃网关一时的拒绝(稍后再试可能就好):照常重试,最后仍不行时照原话说。 */
            val TRANSIENT_CODES = setOf("rate_limited", "too_many_concurrent")

            /** 429 quota_exceeded(后端 MODEL_DAILY_LIMIT):今天调模型的次数到上限。和点数(402 out_of_credits)是两回事,要说清楚。 */
            const val DAILY_REQUESTS_REACHED = "今天的请求次数到上限了（不是点数不够），明天 0 点恢复"

            /** 429 quota_exceeded(后端 MODEL_COST_LIMIT,含风控降额):今天的用量到上限。同样不是点数。 */
            const val DAILY_USAGE_REACHED = "今天的用量到上限了（不是点数不够），明天 0 点恢复"

            /**
             * quota_exceeded 给用户看的话。服务端旧文案「今天的使用次数已用完」「今天的使用额度已用完」让还有点数的用户以为点数没了,
             * 这里换成能和点数区分的说法;说「额度」的是用量上限,其余(含没有原话)按请求次数说。别的原话(以后服务端改好的)照旧。
             */
            /**
             * steps_limit(这一小时手机操作步数到上限)给用户看的话。服务端新文案自带「约 N 分钟后恢复」照原话;
             * 旧文案让用户去「设置 › 账号」申请(App 里没有这个入口)、也不说何时恢复,换成按 [retryAfterSec] 算出的分钟数,
             * 不知道剩多久时只说过一会儿自动恢复。
             */
            fun stepsLimitWording(detail: String, retryAfterSec: Long?): String = when {
                detail.isNotBlank() && !detail.contains("设置 › 账号") && !detail.contains("设置›账号") -> detail
                retryAfterSec == null -> "这一小时操作手机的步数用完了，过一会儿会自动恢复"
                retryAfterSec <= 60 -> "这一小时操作手机的步数用完了，1 分钟内恢复"
                else -> "这一小时操作手机的步数用完了，约 ${(retryAfterSec + 59) / 60} 分钟后恢复"
            }

            /** device_limit:旧文案指向不存在的「设置 › 账号」,改成真实入口(侧栏会员卡 → 账号页「我的设备」)。 */
            const val DEVICE_LIMIT_REACHED = "这个账号绑定的设备数到上限了。换了手机，请点侧栏顶上的会员卡进入账号页，在「我的设备」里申请解绑旧设备"

            fun deviceLimitWording(detail: String): String =
                if (detail.isBlank() || detail.contains("设置 › 账号") || detail.contains("设置›账号")) DEVICE_LIMIT_REACHED else detail

            fun dailyLimitWording(detail: String): String = when {
                detail.contains("不是点数") -> detail
                detail.contains("额度") -> DAILY_USAGE_REACHED
                detail.isBlank() || detail.contains("次数") || detail.contains("用完") -> DAILY_REQUESTS_REACHED
                else -> detail
            }
        }
    }
    /**
     * 服务商那里没有这个模型(或地址不对,请求的接口不存在);[model] 是请求的模型名,不知道时为空。
     * [detail] 是服务端 JSON 报错里的原话(截短),没有为空:网关、中转服务还会用 404 说别的情况(比如它的上游模型这会儿都不可用),
     * 看原话才分得出是哪一种。
     */
    class ModelNotFound(val model: String = "", val detail: String = "") :
        ModelError(if (model.isEmpty()) "找不到该模型" else "找不到模型「$model」")
    /**
     * 服务商有这个模型,这个账号却用不了(没开通、没权限、没买);[detail] 是服务端的原话(截短),没有为空。
     * 换一个模型或到服务商后台开通才行,重试没用。见 [ModelAccessErrors]。
     */
    class ModelNotAvailable(val model: String = "", val detail: String = "") :
        ModelError(if (model.isEmpty()) "这个账号用不了该模型(没开通或没权限)" else "这个账号用不了模型「$model」(没开通或没权限)")
    /** 服务端明说这个模型不支持调用工具(带工具的请求被拒)。Huanger 干活靠工具,它当不了主模型。 */
    class ToolsUnsupported(val model: String = "") :
        ModelError(if (model.isEmpty()) "该模型不支持调用工具" else "模型「$model」不支持调用工具")
    /**
     * 请求没发出去或没收到回复。[official]:连的是闲晃自己的模型服务(地址不是用户填的),给用户的话里不提 Base URL。
     */
    class Network(cause: Throwable? = null, val detail: String = "", val official: Boolean = false) :
        ModelError(detail.ifEmpty { "网络连接失败" }, cause) {
        /** 原因链里是找不到主机、连不上、没有路由:多半是手机没联网(或网络不通),不是服务那边慢。 */
        val offline: Boolean get() = generateSequence(cause) { it.cause }.take(8).any {
            it is java.net.UnknownHostException || it is java.net.ConnectException || it is java.net.NoRouteToHostException ||
                (it is java.io.IOException && ai.xianhuang.agent.core.net.FriendlyNetworkErrors.classify(it) == ai.xianhuang.agent.core.net.NetworkTrouble.Offline)
        }
        fun asOfficial(): Network = if (official) this else Network(cause, detail, official = true)
    }
    /**
     * 走网络代理时代理那一段出的错(连不上代理,或代理拒了账号密码),不是服务商的问题。见 [ai.xianhuang.agent.core.net.NetProxy]。
     */
    class Proxy(val failure: ProxyFailure, cause: Throwable? = null) : ModelError(
        when (failure) {
            ProxyFailure.Unreachable -> "连不上网络代理"
            ProxyFailure.AuthFailed -> "网络代理拒绝了账号或密码"
        },
        cause,
    )
    /**
     * 流式回复还没收尾(没有结束标记,也没有结束原因)连接就关了:多半是途中的网关、代理空闲超时或网络切换把连接掐断。
     * 回复不完整、不能用,重发同一个请求通常就好;和接口配置无关。
     */
    class StreamCut : ModelError("回复还没传完,连接就被断开了")
    class Server(val status: Int) : ModelError("模型服务出错(HTTP $status)")
    class ContentRefused : ModelError("模型拒绝处理该内容")
    /**
     * 模型服务的内容审核把这一次的输入或输出拦下了(阿里云百炼的 data_inspection_failed「Output data may contain inappropriate content」、
     * OpenAI 兼容接口的 content_filter 报错一类):不是接口配置的问题,换种发法(去掉触发的截图)可能就过,见 ModelCaller。
     */
    class ContentBlocked(val detail: String = "") : ModelError("这一步被模型服务的内容审核拦下了")
    /** ChatGPT 套餐给其他 App 用的额度到了上限:不重试,等额度恢复或换模型。 */
    class ChatGptLimitReached : ModelError("ChatGPT 额度用完了")
    /** 这个 ChatGPT 账号不能在其他 App 里用套餐额度(套餐不符、地区或账号策略不允许):不重试。 */
    class ChatGptNotEligible(val detail: String = "") :
        ModelError(if (detail.isEmpty()) "这个账号不能在其他 App 里用 ChatGPT 额度" else "这个账号不能在其他 App 里用 ChatGPT 额度: $detail")
    /** 登录已失效(换新令牌被拒,或用户在账号里断开了这个 App),要重新登录。[account] 是哪一家的登录(界面上的名字)。 */
    class SignInExpired(val account: String = "ChatGPT") : ModelError("登录已失效,请重新登录")
    /**
     * 用账号登录的(如 xAI)接口回 HTTP 403:登录是成功的,这个订阅档位却不能调这个接口。不重试;
     * 改用这家的 API Key 才行。[account] 是哪一家,[detail] 是服务端的原话(截短),没有为空。
     */
    class AccountPlanNotAllowed(val account: String, val detail: String = "") :
        ModelError("你的${account}订阅档位不能用这个接口")
    /**
     * [gatewayDetail]:闲晃官方网关(内置模型)回 4xx 时 `error.message` 的原话(带上第一条 details);不是官方网关或没有原话为 null。
     * [official]:是否为闲晃内置(官方)模型;内置模型的地址和接口类型不是用户填的,无论有没有原话都不叫用户去查 Base URL。
     * [inStream] 为真的是流式回复途中坏了(帧不是合法 JSON、成功响应却没有内容、工具调用流缺名称或编号):
     * 中转或服务商偶发的坏帧、空流,和 [StreamCut] 一样是一时的,重发同一个请求通常就好(见 [streamFault])。
     * 整份回复的格式不符(非流式、或根本不是事件流)是确定性的,不重试。
     */
    class BadResponse(
        val detail: String = "",
        cause: Throwable? = null,
        val gatewayDetail: String? = null,
        val official: Boolean = false,
        val inStream: Boolean = false,
    ) : ModelError(if (detail.isEmpty()) "模型返回了无法解析的内容" else "模型返回了无法解析的内容: $detail", cause) {
        /** 同一个错误,记为流式途中出的。 */
        fun inStream(): BadResponse = if (inStream) this else BadResponse(detail, cause, gatewayDetail, official, inStream = true)
    }

    companion object {
        /** 内容审核拦截的报错码、原话(各家写法不同;只认明确的码和整句,不认单个「inappropriate」)。 */
        private val CONTENT_BLOCKED = Regex(
            "data_inspection_failed|DataInspectionFailed|content_policy_violation|\"content_filter\"|" +
                "(?:input|output) data may contain inappropriate content",
            RegexOption.IGNORE_CASE,
        )

        /**
         * 这一次流式回复本身坏了:途中断开([StreamCut]),或途中收到读不懂的内容([BadResponse.inStream])。
         * 重试把这两种当同一类。
         */
        fun streamFault(e: Throwable): Boolean = e is StreamCut || (e is BadResponse && e.inStream)

        /** 报错原文说的是内容审核拦下了。 */
        fun saysContentBlocked(text: String): Boolean = CONTENT_BLOCKED.containsMatchIn(text)

        /**
         * 各适配器解析报错时认不出、落成 [BadResponse] 的内容审核拦截,改认成 [ContentBlocked];别的原样返回。
         * 在 ModelCaller 一处做,不必每个适配器(HTTP 报错、流里的 error 帧)各认一遍。
         */
        fun classify(e: ModelError): ModelError =
            if (e is BadResponse && saysContentBlocked(e.message.orEmpty())) ContentBlocked(e.message.orEmpty().take(200)) else e
    }
}
