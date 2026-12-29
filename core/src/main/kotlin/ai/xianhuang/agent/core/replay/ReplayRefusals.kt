package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.access.AppAccessDenied
import ai.xianhuang.agent.core.action.BlockedAppRefusals
import ai.xianhuang.agent.core.action.CallRefusals
import ai.xianhuang.agent.core.action.Refusals

/**
 * 回放的一步被执行入口拒了([ai.xianhuang.agent.core.action.ActionOutcome.Refused])之后怎么办,按拒绝码登记(P8)。
 *
 * 回放从不替用户拿主意:被拒的这一步不做,除「已经是要的样子」外都停下交还模型(带上已做到第几步和拒绝码)。
 * 没登记的码也按「对不上,交还模型」处理,不抛异常(0.7.3.6 之前是 `error("unexpected refusal …")`,整个任务跟着崩)。
 * 执行入口能给出的拒绝码由 `ReplayRefusalsTest` 逐个核对都在这里登记了:执行入口新加一个拒绝码而这里没登记,测试不过。
 */
internal object ReplayRefusals {
    sealed interface Handling {
        /** 停下交还模型;[why] 写进交还说明,[withCode] 时把拒绝码一并告诉模型。 */
        data class HandBack(val why: String, val withCode: Boolean) : Handling
        /** 停在这一步之前,交还模型走正常的确认流程。 */
        data object Confirm : Handling
        /** 这一步要的样子已经是了(开关已经是用户要的状态):算做到,接着下一步。 */
        data object AlreadyDone : Handling
    }

    /** 没登记的拒绝码:交还说明只说被拒了,拒绝码照给模型。 */
    val UNREGISTERED: Handling = Handling.HandBack("the action was refused", withCode = true)

    private fun back(why: String, withCode: Boolean = true) = Handling.HandBack(why, withCode)

    /** 拒绝码 → 怎么办。 */
    val TABLE: Map<String, Handling> = buildMap {
        put("guard_stopped", back("the action guard raised a warning", withCode = false))
        put("guard_warning", back("the action guard raised a warning", withCode = false))
        put("confirmation_required", Handling.Confirm)
        put("confirmation_mismatch", Handling.Confirm)
        // 确认点上新冒出一笔费用:和要确认的一步一样停在它之前
        put(Refusals.NEW_FEE, Handling.Confirm)
        put("target_unresolved", back("cannot tell which element the tap would hit", withCode = false))
        put(Refusals.TARGET_COVERED, back("the target is covered by a dialog"))
        put(Refusals.OWN_APP, back("it acts on Huanger itself", withCode = false))
        // 拨系统开关用户没同意:不拨
        Refusals.SETTING_CODES.forEach { put(it, back("the user did not agree to switch this setting")) }
        // 开关已经是用户要的样子:这一步本来就是拨它,不拨也算做到了
        put(Refusals.SETTING_ALREADY, Handling.AlreadyDone)
        // 先问用户关卡拒了(不允许 / 没确认 / 无人值守问不到人 / 付款保护关着 / 授权没落到系统框 / 先用密码箱)
        Refusals.ASK_FIRST_CODES.forEach { put(it, back("this step needs the user's say-so first and did not get it")) }
        // #217:非 Ui / 无人值守来源回放到付款步,这轮永远等不来同意
        put("approval_unavailable", back("this run cannot get approval for a payment step"))
        // 防重复下单、预算、同类动作上限、城市拿不准、用户交回后屏变了
        Refusals.HANDED_TO_MODEL.forEach { put(it, back("this purchase or action was held back by a safety rule")) }
        put(Refusals.PAYMENT_AUTH, back("this payment step needs the user to authenticate it by hand"))
        put(Refusals.CAPTCHA_HANDBACK, back("a verification step is on screen and the user has to handle it"))
        put(Refusals.LOOK_ONLY, back("the user asked only to look, not to change anything"))
        put(Refusals.READ_ONLY_SWITCH, back("this task only reads, so the switch was not changed"))
        put(Refusals.PURCHASE_BANNED, back("the user did not ask to buy anything"))
        put(Refusals.NOT_ASKED, back("the user did not ask for this action"))
        // 应用访问(安全中心)挡下、或用户刚在卡上答了开不开
        APP_ACCESS_CODES.forEach { put(it, back("the app is not allowed in App access")) }
        // 电话守卫:号码对不上、拨不出去
        CallRefusals.CODES.forEach { put(it, back("the call guard did not place this call")) }
    }

    /** 应用访问的拒绝码(执行入口接住 [AppAccessDenied] 后原样交回,或换成用户在卡上的回答)。 */
    val APP_ACCESS_CODES: Set<String> get() = setOf(
        "app_blocked", AppAccessDenied.NOT_ALLOWED, "app_access_protected", "app_access_unavailable", "app_access_unverified",
        BlockedAppRefusals.ALLOWED, BlockedAppRefusals.DECLINED,
    )

    fun registered(code: String): Boolean = code in TABLE

    fun of(code: String): Handling = TABLE[code] ?: UNREGISTERED
}
