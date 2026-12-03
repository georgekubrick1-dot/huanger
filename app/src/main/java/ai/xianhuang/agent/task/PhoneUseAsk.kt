package ai.xianhuang.agent.task

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.inquiry.Inquiry
import ai.xianhuang.agent.core.inquiry.InquiryAction
import ai.xianhuang.agent.i18n.tr

/**
 * 首次用到手机操作时的询问卡(0.7.2.7):任务要用副屏或手机操作工具、而手机操作权限(无障碍、无线调试)还没开时,
 * 先停住问一句。正文讲清两项权限分别干什么、WiFi 只是系统授权时需要,再列安全中心的四类保障(文案取安全中心页面现有的)。
 * 主按钮「去开通手机操作」跳手机操作权限引导页,开通回来任务接着做;次按钮「这次不用」本任务按不操作手机继续。
 * 不记住拒绝:只要没开通,下一个任务需要时还会问(同一个任务里选过「这次不用」不再问)。
 */
object PhoneUseAsk {
    fun text(): String = buildString {
        appendLine(tr(R.string.phone_ask_title))
        appendLine("· " + tr(R.string.phone_ask_a11y))
        appendLine("· " + tr(R.string.phone_ask_adb))
        appendLine(tr(R.string.phone_ask_wifi))
        appendLine()
        appendLine(tr(R.string.phone_ask_safety))
        appendLine("· " + tr(R.string.safety_mod_pay) + "：" + tr(R.string.safety_pay_line))
        appendLine("· " + tr(R.string.safety_mod_op) + "：" + tr(R.string.safety_mod_op_note))
        appendLine("· " + tr(R.string.safety_mod_data) + "：" + tr(R.string.safety_mod_data_note))
        append("· " + tr(R.string.safety_mod_app) + "：" + tr(R.string.safety_mod_app_note))
    }

    val open: String get() = tr(R.string.phone_ask_open)
    val skip: String get() = tr(R.string.phone_ask_skip)

    fun inquiry(): Inquiry = Inquiry(listOf(
        InquiryAction(open, InquiryAction.NAVIGATE, InquiryAction.PHONE_SETUP, reply = open),
        InquiryAction(skip, InquiryAction.REPLY),
    ))

    /** 去开通后最多等多久(用户在引导页上配对、开无障碍);等不到照常报手机操作没就绪。 */
    const val SETUP_WAIT_MS = 15 * 60_000L
    const val POLL_MS = 1_000L
}
