package ai.xianhuang.agent.account

import android.app.Activity
import android.content.Context
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr

/**
 * 本机号码一键登录（开源版桩）。
 * 公司版用阿里云号码认证 SDK（闭源、不可再分发），开源版不带该 SDK：
 * [check] 永远返回 [Reason.Closed]，界面改用验证码登录。纯判定函数与公司版一致，单测照旧可跑。
 */
object OneKeyLogin {
    enum class Reason { Closed, NoSim, NoMobileData, Cancelled, Failed }

    sealed interface Outcome {
        data class Token(val token: String) : Outcome
        data class Fail(val reason: Reason) : Outcome
    }

    fun gate(hasSecret: Boolean, backendOn: Boolean, hasSim: Boolean?, mobileData: Boolean?, sdkEnv: () -> Boolean): Reason? = when {
        !hasSecret || !backendOn -> Reason.Closed
        sdkEnv() -> null
        hasSim == false -> Reason.NoSim
        mobileData == false -> Reason.NoMobileData
        else -> Reason.Failed
    }

    // 号码认证 SDK 的结果码（照 com.mobile.auth.gatewayauth.ResultCode）
    fun outcomeOf(code: String?, token: String?): Outcome? = when (code) {
        "600000" -> if (token.isNullOrBlank()) Outcome.Fail(Reason.Failed) else Outcome.Token(token)
        "600001", "600024", "700002", "700003", "700004" -> null
        "700000", "700001", "700005", "700006" -> Outcome.Fail(Reason.Cancelled)
        "600007" -> Outcome.Fail(Reason.NoSim)
        "600008" -> Outcome.Fail(Reason.NoMobileData)
        else -> Outcome.Fail(Reason.Failed)
    }

    fun tipRes(reason: Reason): Int = when (reason) {
        Reason.Closed -> R.string.onekey_closed
        Reason.NoSim -> R.string.onekey_no_sim
        Reason.NoMobileData -> R.string.onekey_no_data
        Reason.Cancelled -> R.string.onekey_cancelled
        Reason.Failed -> R.string.onekey_failed
    }

    fun tip(reason: Reason): String = tr(tipRes(reason))

    fun serverNote(e: Throwable): String? {
        if (isDetour(e)) return null
        return (e as? HuangerError)?.message?.takeIf { it.isNotBlank() }
    }

    fun isDetour(e: Throwable): Boolean = (e as? HuangerError)?.let { it.needsInvite || it.needsKickConfirm } == true

    @Suppress("UNUSED_PARAMETER")
    suspend fun check(context: Context): Reason? = Reason.Closed

    @Suppress("UNUSED_PARAMETER")
    suspend fun authorize(activity: Activity): Outcome = Outcome.Fail(Reason.Closed)
}
