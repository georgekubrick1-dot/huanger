package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import androidx.annotation.StringRes

/**
 * 接管卡片、通知、胶囊的标题。前台是系统权限框时按权限种类写(「需要授权位置权限」),不按模型给的原因写
 * (0.6.14 OPPO S7:定位授权框被写成「需要你处理:风控验证」);其余照原因写「需要你处理:登录」一类。
 */
object TakeoverCopy {
    @StringRes
    fun permissionTitle(kind: String?): Int? = when (kind) {
        null -> null
        "location" -> R.string.takeover_permission_location
        "camera" -> R.string.takeover_permission_camera
        "microphone" -> R.string.takeover_permission_microphone
        "contacts" -> R.string.takeover_permission_contacts
        "photos" -> R.string.takeover_permission_photos
        "notifications" -> R.string.takeover_permission_notifications
        "phone" -> R.string.takeover_permission_phone
        "sms" -> R.string.takeover_permission_sms
        "calendar" -> R.string.takeover_permission_calendar
        "nearby" -> R.string.takeover_permission_nearby
        else -> R.string.takeover_permission_any
    }

    /**
     * 交到用户手上之后接管卡上的那句。挪到主屏了(副屏模式)才说「已把这个 App 放到主屏」;
     * 前台模式 App 本来就在主屏,[inPlace] 为 true,说「你来操作吧,好了点…」;
     * 交出去的是网页([web],网页接管页拿到主屏)说「网页已放到主屏」(0.6.14 RC1 vivo Y37:以前也说「这个 App」)。
     */
    @StringRes
    fun cardHandedOverHint(inPlace: Boolean, web: Boolean = false, paid: Boolean = false): Int = when {
        // 付款接管(0.7.1 待修清单第 4 节):按钮是「已付款」,提示语也说「已付款」,不说「已完成，交回」
        web -> if (paid) R.string.takeover_card_handed_over_web_paid else R.string.takeover_card_handed_over_web
        inPlace -> if (paid) R.string.takeover_card_handed_over_in_place_paid else R.string.takeover_card_handed_over_in_place
        else -> if (paid) R.string.takeover_card_handed_over_hint_paid else R.string.takeover_card_handed_over_hint
    }

    /** 同上,通知正文那句(按钮是「处理好了」「我自己做完了」)。 */
    @StringRes
    fun noticeHandedOverHint(inPlace: Boolean, web: Boolean = false, paid: Boolean = false): Int = when {
        // 付款接管:通知按钮是「已付款」(见 TaskService.takeoverActions),正文同名
        web -> if (paid) R.string.takeover_handed_over_web_paid else R.string.takeover_handed_over_web
        inPlace -> if (paid) R.string.takeover_handed_over_in_place_paid else R.string.takeover_handed_over_in_place
        else -> if (paid) R.string.takeover_handed_over_hint_paid else R.string.takeover_handed_over_hint
    }

    /** 卡片/通知标题:权限框按种类写,否则「需要你处理:<原因>」,原因认不出时「需要你处理」。 */
    fun title(reason: String, permission: String?): String {
        permissionTitle(permission)?.let { return tr(it) }
        val label = takeoverReasonLabel(reason) ?: return tr(R.string.takeover_title)
        return tr(R.string.takeover_title_reason, tr(label))
    }

    /** 胶囊上「需要你:…」后面那一截:权限框写权限标题本身(不再套「需要你」),否则是原因的名字;都没有为 null。 */
    fun capsuleNeed(reason: String, permission: String?, reasonLabel: (String) -> String?): String? =
        permissionTitle(permission)?.let(::tr) ?: reasonLabel(reason)
}
