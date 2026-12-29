package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.net.ProxyFailure
import ai.xianhuang.agent.core.prompt.Feedback

/**
 * 工具执行时抛出的异常是哪一类,决定给模型(再由它转给用户)的说法:
 * 一时的故障说重试;闲晃服务端拒了照服务端原话;真缺系统权限才说去设置、说清哪一项;其余都是晃儿自己出的问题,
 * 不让用户去翻手机设置。
 */
internal enum class ToolErrorKind(val wire: String) {
    /** 网络、超时、服务一时不可用:再试一次可能就好。 */
    Retryable("retryable"),
    /** 闲晃服务端按规则拒了(服务暂停、要升级、额度用完……):照原话说,重试没用。 */
    Refused("refused"),
    /** 系统明确拒绝了某项权限([SecurityException]):这时才让用户去设置里开那一项。 */
    Permission("permission"),
    /** 手机操作此刻接不上([PhoneNotReady]):照 phone_unavailable 说清要开哪一项,用户弄好后再试。 */
    PhoneUnavailable("phone_unavailable"),
    /** 晃儿自己的内部错误:不是手机设置的问题。 */
    Internal("internal"),
}

/**
 * 手机操作此刻接不上(内置助手没起、无障碍关着、系统版本太低……);[hint] 是怎么弄好的那句话。
 * 宿主在工具执行中途接不上手机时抛它(比价工具开副屏前接手机):按 phone_unavailable 交回,和 phone_launch_app 的说法一样,
 * 不当成晃儿内部错误(0.6.14 RC1 K12s s1_fail:无线调试没开时比价报「internal error in 晃儿」,正好和事实相反)。
 */
/** [code]:不是「助手 / 无障碍没开」而是别的具体原因时的失败码(主屏被别的任务占着:[HomeScreenFailures.MAIN_SCREEN_BUSY]),说明按码取。 */
open class PhoneNotReady(val hint: String, val declined: Boolean = false, val code: String? = null) : Exception(hint) {
    companion object {
        /** 主屏正被另一个任务占着(见 [HomeScreenFailures.MAIN_SCREEN_BUSY])。 */
        const val MAIN_SCREEN_BUSY = "main_screen_busy"
    }
}

internal object ToolErrors {
    fun kind(e: Throwable): ToolErrorKind = when (e) {
        is ModelError.PolicyRefused -> ToolErrorKind.Refused
        is ModelError.RateLimited, is ModelError.Network, is ModelError.StreamCut -> ToolErrorKind.Retryable
        is ModelError.Server -> ToolErrorKind.Retryable
        is ModelError.Proxy -> if (e.failure == ProxyFailure.Unreachable) ToolErrorKind.Retryable else ToolErrorKind.Internal
        is java.io.IOException -> ToolErrorKind.Retryable
        is SecurityException -> ToolErrorKind.Permission
        is PhoneNotReady -> ToolErrorKind.PhoneUnavailable
        else -> ToolErrorKind.Internal
    }

    /** 系统报错里点名的权限(`android.permission.XXX` 去掉前缀);没点名为 null。 */
    fun permission(e: Throwable): String? =
        PERMISSION.find(e.message.orEmpty())?.groupValues?.get(1)

    const val PHONE_UNAVAILABLE = "phone_unavailable"
    const val PHONE_DECLINED = "phone_declined"

    private val PERMISSION = Regex("""android\.permission\.([A-Z_]+)""")

    /** 工具 [tool] 抛了 [e]:按类别给的失败结果,`error` 仍是 operation_failed,`category` 写类别。 */
    fun failure(tool: String, e: Throwable): ToolExecution {
        val error = e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName.orEmpty()
        val kind = kind(e)
        if (e is PhoneNotReady && e.declined) {
            // 用户在询问卡上点了「这次不用」(0.7.2.7):不再追问开没开通,改走别的路
            val base = fail(PHONE_DECLINED, FAILURE_MESSAGES.getValue(PHONE_DECLINED))
            return base.with(content = kotlinx.serialization.json.JsonObject(base.content + ("category" to kotlinx.serialization.json.JsonPrimitive(kind.wire))))
        }
        if (e is PhoneNotReady) {
            // 和动作里接不上手机时同一个码、同一段说明(见 ScreenContext 的 ActionResult.Failed),后面附上怎么弄好
            val message = FAILURE_MESSAGES.getValue(PHONE_UNAVAILABLE).let { m -> e.hint.takeIf { it.isNotBlank() }?.let { "$m $it" } ?: m }
            val base = fail(PHONE_UNAVAILABLE, message)
            return base.with(content = kotlinx.serialization.json.JsonObject(base.content + ("category" to kotlinx.serialization.json.JsonPrimitive(kind.wire))))
        }
        val message = when (kind) {
            ToolErrorKind.Retryable -> Feedback.format("operation_failed.retryable", "tool" to tool, "error" to error)
            ToolErrorKind.Refused -> Feedback.format("operation_failed.refused", "tool" to tool,
                "error" to ((e as? ModelError.PolicyRefused)?.detail?.takeIf { it.isNotBlank() } ?: error))
            ToolErrorKind.Permission -> Feedback.format("operation_failed.permission", "tool" to tool, "error" to error,
                "permission" to (permission(e) ?: "unnamed"))
            ToolErrorKind.Internal, ToolErrorKind.PhoneUnavailable -> Feedback.format("operation_failed", "tool" to tool, "error" to error)
        }
        val base = fail("operation_failed", message, recoverable = kind != ToolErrorKind.Refused)
        return base.with(content = kotlinx.serialization.json.JsonObject(base.content + ("category" to kotlinx.serialization.json.JsonPrimitive(kind.wire))))
    }
}
