package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.HuangerError

/**
 * 登录没成功时登录页上常驻的那句说明(0.7.0.3):以前只弹一下 toast,部分机型一闪而过或不显示,
 * 点「继续登录」被服务端拦下(如「这台手机一个月内已登录过 3 个账号」)后页面停在登录页像没反应。
 * 纯函数,单测见 LoginErrorCopyTest。
 */
internal object LoginErrorCopy {
    const val TICKET_EXPIRED = "确认超时了，请重新获取验证码登录"
    const val DEVICE_ACCOUNTS_LIMIT_FALLBACK = "这台手机一个月内已经登录过太多账号，暂时不能再换账号登录。请用之前登录过的账号，或换一台手机登录"
    const val DEVICE_LIMIT_FALLBACK = "这个账号已经在多台设备上用过了，登录失败。请在原来的手机上进「账号页 › 我的设备」申请解绑旧设备"
    const val GENERIC = "登录没有成功，请稍后再试"

    /** 要不要在页面上写一句(邀请码、挤下线确认走自己的页面/弹窗,不写)。 */
    fun note(e: Throwable): String? {
        val h = e as? HuangerError
        if (h != null && (h.needsInvite || h.needsKickConfirm)) return null
        return when (h?.code) {
            "ticket_expired" -> TICKET_EXPIRED
            "device_accounts_limit" -> h.message?.takeIf { it.isNotBlank() && !it.startsWith("HTTP ") } ?: DEVICE_ACCOUNTS_LIMIT_FALLBACK
            "device_limit" -> h.message?.takeIf { it.isNotBlank() && !it.startsWith("HTTP ") } ?: DEVICE_LIMIT_FALLBACK
            else -> e.message?.takeIf { it.isNotBlank() } ?: GENERIC
        }
    }
}
