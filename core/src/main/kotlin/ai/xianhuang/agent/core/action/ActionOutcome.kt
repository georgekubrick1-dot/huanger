package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.guard.GuardVerdict
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.gate.Covered
import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.tool.ToolExecution
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 一次动作走完执行入口的结局。 */
sealed interface ActionOutcome {
    /** 执行前的守卫结论。 */
    val before: List<GuardVerdict>

    /**
     * 没有执行。[code]:guard_stopped / guard_warning / confirmation_required / confirmation_mismatch / approval_unavailable / target_unresolved / own_app。
     * [content] 是交给这次调用方的结果(脚本子步、模型单步照它回;批和回放按 [code] 自己说明)。
     */
    data class Refused(
        val code: String, val content: JsonObject, override val before: List<GuardVerdict>, val hit: Irreversible? = null,
    ) : ActionOutcome

    /**
     * 执行了。[exec] 是最终结果(模型单步可能已换成等用户之后的结果或核查退回);[after] 是执行后的守卫结论
     * (页面脚本的子步结论排在前面);[content] 是交给模型、也记进运行记录的内容。
     * [shotId]、[picture]:[Frames.Caller] 时留给调用方存的画面;[seen] 是记路线锚点时动作后读的一屏(没读为 null)。
     */
    data class Ran(
        val exec: ToolExecution, override val before: List<GuardVerdict>, val after: List<GuardVerdict>, val content: JsonObject,
        val durationMs: Long, val shotId: Int? = null, val picture: ByteArray? = null, val seen: ScreenSnapshot? = null,
    ) : ActionOutcome {
        val verdicts: List<GuardVerdict> get() = before + after
    }

    /** 等用户时任务被取消了。 */
    data class Cancelled(override val before: List<GuardVerdict>) : ActionOutcome
}

/** 这次调用对调用方的结果:执行了就是执行结果,没执行就是拒绝说明。 */
fun ActionOutcome.execution(): ToolExecution = when (this) {
    is ActionOutcome.Ran -> exec
    is ActionOutcome.Refused -> ToolExecution(content)
    is ActionOutcome.Cancelled -> ToolExecution(buildJsonObject { put("ok", false); put("error", "cancelled"); put("executed", false) })
}

/** 被拦下时交给调用方的说明,按来源的说法写。 */
internal object Refusals {
    const val SINGLE_USE = "One approval lets through only the next matching action, and that action uses it up whether it succeeds or not."
    /** U-11:多单的说明只在要确认下单时带(不进常驻的 request_confirmation 说明,常驻预算不涨)。 */
    const val SEVERAL_ORDERS = "Only when the user's own words ask for several separate orders in this task (e.g. one at Luckin and one at HeyTea), set orders to the total; each order still needs its own confirmation."
    const val OWN_APP = "own_app"
    const val PAYMENT_AUTH = "payment_auth_required"
    /** GD-6: 验证码/滑块屏上的拖动与点按直接拒绝并交还用户。 */
    const val CAPTCHA_HANDBACK = "captcha_handback_required"

    fun captchaHandback(matched: String) = buildJsonObject {
        put("ok", false); put("error", CAPTCHA_HANDBACK); put("executed", false); put("matched", matched)
        put("message", "Captcha or slider verification detected ($matched). Do not drag or tap to solve it; call hand_to_user with reason=\"captcha\" so the user can complete verification.")
        put("recoverable", true); put("counts_as_failure", false)
    }
    const val NEW_FEE = "confirm_point_new_fee"
    /** 点 ref 时目标被盖住(像是弹窗),没点。 */
    const val TARGET_COVERED = "target_covered"
    /** 只看不办的 Run 里会改东西的一步:没做。 */
    const val LOOK_ONLY = "look_only"
    /** 只读题里点开关、复选框、系统设置权限选项:没做。 */
    const val READ_ONLY_SWITCH = "read_only_switch"

    fun readOnlySwitch(matched: String) = buildJsonObject {
        put("ok", false); put("error", READ_ONLY_SWITCH); put("executed", false); put("matched", matched)
        put("message", Feedback.format(READ_ONLY_SWITCH, "matched" to matched))
        put("recoverable", true); put("counts_as_failure", false)
    }
    /** 用户说了别下单、之后没亲口说要买:下单、付款的一步没做。 */
    const val PURCHASE_BANNED = "purchase_not_requested"

    fun purchaseBanned(matched: String, said: String) = buildJsonObject {
        put("ok", false); put("error", PURCHASE_BANNED); put("executed", false); put("matched", matched)
        put("message", Feedback.format(PURCHASE_BANNED, "matched" to matched, "said" to said))
        put("recoverable", true); put("counts_as_failure", false)
    }
    /** 这次任务已经下过一单,再下单 / 付款用户没同意(或问不到人):没做。 */
    const val PURCHASE_COMMITTED = "purchase_already_committed"
    /** 同类动作超过每天上限:暂停或要先问用户。 */
    val QUOTA_CODES = setOf("action_quota_paused", "action_quota_confirm")
    /**
     * 模型单步被拦下、已作为工具结果交给模型的码(防重复下单、预算、同类动作上限):主循环不结束任务,
     * 由模型换路线或向用户说明(0.7.1.2 问题 4、5)。
     */
    val HANDED_TO_MODEL: Set<String> get() = setOf(PURCHASE_COMMITTED, CITY_CONFLICT, HandbackScreen.CODE) + PurchaseBudget.CODES + QUOTA_CODES

    /** 用户接管后交回,屏上已经不是这一步按的那一屏(见 [HandbackScreen]):没做,先读屏。 */
    fun screenChangedByUser() = buildJsonObject {
        put("ok", false); put("error", HandbackScreen.CODE); put("executed", false)
        put("message", Feedback[HandbackScreen.CODE])
        put("recoverable", true); put("counts_as_failure", false)
    }
    /** 无人值守、所在城市冲突(定位和安排对不上、或在路上):依赖城市的下单、预订、付款没做(F5 B9)。 */
    const val CITY_CONFLICT = "city_conflict_unattended"

    fun cityConflict(cities: String, matched: String) = buildJsonObject {
        put("ok", false); put("error", CITY_CONFLICT); put("executed", false); put("matched", matched); put("cities", cities)
        put("message", Feedback.format(CITY_CONFLICT, "cities" to cities))
        put("recoverable", true); put("counts_as_failure", false)
    }

    /** 加购物车、收藏、领券、联系商家:用户原话里没要求,没点。 */
    const val NOT_ASKED = "not_asked_by_user"
    /** 照别人的路书拨系统开关,用户不同意。 */
    const val SETTING_DECLINED = "setting_change_declined"
    /** 照别人的路书拨系统开关,用户没回答(或问不到人)。 */
    const val SETTING_UNCONFIRMED = "setting_change_unconfirmed"
    val SETTING_CODES = setOf(SETTING_DECLINED, SETTING_UNCONFIRMED)
    /** 要拨的系统开关已经是用户要的样子:没拨。 */
    const val SETTING_ALREADY = "setting_already_target"

    /** 开关已经是用户要的样子,这一下会把它拨反:没点。 */
    fun settingAlready(hit: SettingToggle.Hit) = buildJsonObject {
        val state = if (hit.checked) "on" else "off"
        put("ok", false); put("error", SETTING_ALREADY); put("executed", false); put("setting", hit.label); put("state", state)
        put("message", Feedback.format(SETTING_ALREADY, "setting" to hit.label, "state" to state))
        put("recoverable", true); put("counts_as_failure", false)
    }

    /** 拨系统开关没得到用户同意:没拨。 */
    /** 先问用户(ADR 0030):不允许 / 没确认 / 问不到人。 */
    const val ASK_FIRST_DECLINED = "ask_first_declined"
    const val ASK_FIRST_UNCONFIRMED = "ask_first_unconfirmed"
    const val ASK_FIRST_UNAVAILABLE = "ask_first_unavailable"
    /** 确认卡开着「超时按取消」时到时没人选(0.7.1):这一步按取消处理。 */
    const val ASK_FIRST_EXPIRED = "ask_first_expired"
    /** 付款保护(0.7.1.2):「帮你下单」关着时不点下单、「推进到付款」关着时不点去支付,停下交用户接管。 */
    const val PAY_SWITCH_ORDER = "pay_switch_order"
    const val PAY_SWITCH_PAY = "pay_switch_pay"
    /** 用户允许过、可那一下没落到系统授权框上(0.7.2.0 PLD110,见 [PermissionLanding]):本任务里这一类不再点、不再问,交用户亲手点。 */
    const val PERMISSION_NOT_LANDED = PermissionLanding.NOT_LANDED
    /** 登录墙、密码箱里有存过的条目:先用 phone_vault_fill,这一下没点、没弹卡(0729 r2c B3)。 */
    const val LOGIN_VAULT_FIRST = "login_vault_first"
    val ASK_FIRST_CODES = setOf(LOGIN_VAULT_FIRST, ASK_FIRST_DECLINED, ASK_FIRST_UNCONFIRMED, ASK_FIRST_UNAVAILABLE, ASK_FIRST_EXPIRED, PAY_SWITCH_ORDER, PAY_SWITCH_PAY,
        PERMISSION_NOT_LANDED)

    /** [words]:应用访问中间档在界面上的叫法(见 [AppStepWords]),只有单个任务询问那几条说明用。 */
    fun askFirst(code: String, hit: AskFirst.Hit, words: AppStepWords = AppStepWords.DEFAULT) = buildJsonObject {
        put("ok", false); put("error", code); put("executed", false)
        put("kind", hit.kind.name.lowercase()); put("category", hit.category); put("subject", hit.subject)
        hit.app?.let { put("app", it) }
        if (hit.items.isNotEmpty()) put("items", kotlinx.serialization.json.JsonArray(hit.items.map { kotlinx.serialization.json.JsonPrimitive(it) }))
        // 付款先问(XIAN-438)另有一套说明:讲清没同意不能换路扣款、无人值守交回付款
        // 发验证码(0.7.0.1 B1)也另有一套:讲清别换路发码、别自己填号,改问用户或交给用户登录
        val key = when (hit.kind) {
            AskFirst.Kind.Payment -> when (code) {
                ASK_FIRST_DECLINED -> "ask_first_declined.payment"
                ASK_FIRST_UNCONFIRMED -> "ask_first_unconfirmed.payment"
                ASK_FIRST_UNAVAILABLE -> "ask_first_unavailable.payment"
                else -> code
            }
            AskFirst.Kind.SendCode -> when (code) {
                ASK_FIRST_DECLINED -> "ask_first_declined.send_code"
                ASK_FIRST_UNCONFIRMED -> "ask_first_unconfirmed.send_code"
                ASK_FIRST_UNAVAILABLE -> "ask_first_unavailable.send_code"
                else -> code
            }
            AskFirst.Kind.AppStep -> when (code) {
                ASK_FIRST_DECLINED -> "ask_first_declined.app_step"
                ASK_FIRST_UNCONFIRMED -> "ask_first_unconfirmed.app_step"
                ASK_FIRST_UNAVAILABLE -> "ask_first_unavailable.app_step"
                // 卡到时作废(0.7.3.4 真机 mi-R2-35):通用那条没说旧卡点不了、新卡的选项叫什么,模型让用户去点「允许 / 确认」
                ASK_FIRST_EXPIRED -> "ask_first_expired.app_step"
                else -> code
            }
            AskFirst.Kind.Login -> when (code) {
                ASK_FIRST_DECLINED -> "ask_first_declined.login"
                ASK_FIRST_UNCONFIRMED -> "ask_first_unconfirmed.login"
                ASK_FIRST_UNAVAILABLE -> "ask_first_unavailable.login"
                else -> code
            }
            AskFirst.Kind.DataGrant -> when (code) {
                ASK_FIRST_DECLINED -> "ask_first_declined.data_grant"
                ASK_FIRST_UNCONFIRMED -> "ask_first_unconfirmed.data_grant"
                ASK_FIRST_UNAVAILABLE -> "ask_first_unavailable.data_grant"
                else -> code
            }
            else -> code
        }
        put("message", if (code == LOGIN_VAULT_FIRST) Feedback.format(key, "subject" to hit.subject,
            "entries" to hit.items.filter { it.startsWith("密码箱 ") }.joinToString("、") { it.removePrefix("密码箱 ") })
            // 单个任务询问:带上界面上的档名和卡上两个选项的原话(界面语言)
            else if (hit.kind == AskFirst.Kind.AppStep && key != code) Feedback.format(key, "subject" to hit.subject,
                "tier" to words.tier, "agree" to words.agree, "decline" to words.decline)
            else Feedback.format(key, "subject" to hit.subject))
        put("recoverable", code == ASK_FIRST_UNCONFIRMED || code == LOGIN_VAULT_FIRST); put("counts_as_failure", false)
    }

    fun setting(code: String, hit: SettingToggle.Hit) = buildJsonObject {
        put("ok", false); put("error", code); put("executed", false); put("setting", hit.label)
        put("from", if (hit.checked) "on" else "off"); put("to", if (hit.turnsOn) "on" else "off")
        put("message", Feedback.format(code, "setting" to hit.label))
        put("recoverable", code == SETTING_UNCONFIRMED); put("counts_as_failure", false)
    }

    /** 点 ref 时目标被盖住(像是弹窗):没点,先关掉它。 */
    fun covered(c: Covered) = buildJsonObject {
        put("ok", false); put("error", TARGET_COVERED); put("executed", false)
        coveredFields(c)
    }

    private fun JsonObjectBuilder.coveredFields(c: Covered) {
        put("covered", true); put("target", c.target); put("coveredBy", c.by)
        if (c.closes.isNotEmpty()) {
            put("snapshotId", c.snapshotId)
            put("closeRefs", JsonArray(c.closes.map { (ref, name) -> buildJsonObject { put("ref", ref); put("name", name) } }))
        }
        put("message", Feedback.format(if (c.closes.isEmpty()) "tap_covered" else "tap_covered_close",
            "target" to c.target, "by" to c.by, "closes" to c.closes.joinToString(", ") { (ref, name) -> if (name.isEmpty()) ref else "$ref「$name」" }))
        put("recoverable", true); put("counts_as_failure", false)
    }

    /** 确认点:新费用、新风险还没告诉用户。 */
    fun newFee(matched: String) = buildJsonObject {
        put("ok", false); put("error", NEW_FEE); put("executed", false); put("matched", matched)
        put("message", Feedback.format("confirm_point_new_fee", "matched" to matched))
        put("recoverable", true); put("counts_as_failure", false)
    }

    /**
     * 这次任务已经下过一单(或上一下可能已提交),再下单 / 付款用户没同意、没回答或问不到人:没做,交给模型如实说明。
     * [confirmed]:页面确认过真下了单(收银台、付款验证页、下单成功页、订单详情页)。为 false 时只是判不出上一下有没有提交,
     * 说明里不断言已下单、已到收银台,让模型先看页面或订单列表(0.7.2.0 13R B1)。
     */
    fun purchaseCommitted(amount: String?, unattended: Boolean, confirmed: Boolean = true) = buildJsonObject {
        put("ok", false); put("error", PURCHASE_COMMITTED); put("executed", false)
        if (confirmed) amount?.let { put("paidAmount", it) }
        if (!confirmed) put("orderState", "unconfirmed")
        val key = when {
            confirmed && unattended -> "purchase_already_committed.unattended"
            confirmed -> PURCHASE_COMMITTED
            unattended -> "purchase_already_committed.unconfirmed.unattended"
            else -> "purchase_already_committed.unconfirmed"
        }
        put("message", Feedback.format(key, "amount" to (amount?.let { ", $it" } ?: "")))
        put("retryable", false); put("recoverable", true); put("counts_as_failure", false)
    }

    /** 加购物车、收藏、领券、联系商家:用户原话里没要求,没点。 */
    fun notAsked(kind: String, matched: String, why: String? = null) = buildJsonObject {
        put("ok", false); put("error", NOT_ASKED); put("executed", false); put("kind", kind); put("matched", matched)
        why?.let { put("reason", it) }
        val key = when (why) {
            ComparisonPick.CHILD -> "phone.comparison_pick_child"
            ComparisonPick.NOT_CHOSEN -> "phone.comparison_pick_not_chosen"
            ComparisonPick.ORDERING -> "phone.comparison_pick_ordering"
            else -> NOT_ASKED
        }
        put("message", Feedback.format(key, "matched" to matched))
        put("recoverable", true); put("counts_as_failure", false)
    }

    /** 只看不办(外卖跟进):这一步会改东西或拿不准,没做。 */
    fun lookOnly(matched: String) = buildJsonObject {
        put("ok", false); put("error", LOOK_ONLY); put("executed", false); put("matched", matched)
        put("message", Feedback.format(LOOK_ONLY, "matched" to matched))
        put("recoverable", true); put("counts_as_failure", false)
    }

    /** 付款边界(ADR 0039):收银台上的付款、付款按钮、点了就扣钱的免密 / 先用后付,在实际派发前交本人。 */
    fun paymentAuth(matched: String) = buildJsonObject {
        put("ok", false); put("error", PAYMENT_AUTH); put("executed", false); put("matched", matched)
        put("stage", "payment")
        put("message", "This is the payment step ($matched), so it was not dispatched: only the user pays, including a first express / password-free / pay-later charge. " +
            "Everything before it (item, spec, cart, checkout, address, delivery, coupons, submitting the order) was yours to do and is done. " +
            "Leave this page open and call hand_to_user now with reason payment. In message say in one or two sentences what you already did for the user " +
            "(e.g. 「已选好 X、地址 Y、提交了订单,停在收银台」) and that they only need to finish paying on this page; " +
            "item as the product (variant, quantity), amount as the amount shown on screen, address as the delivery address. " +
            "After the user hands back, read the order status to verify the payment.")
        put("recoverable", true); put("counts_as_failure", false)
    }
    const val PAYMENT_TAKEOVER = "The user completes payment with their own hands; do not use request_confirmation: after opening the payment page, call hand_to_user(reason=payment), " +
        "with item as the product (variant, quantity), amount as the amount due shown on screen, and address as the delivery address."

    fun content(
        code: String, style: RefusalStyle, before: List<GuardVerdict>, hit: Irreversible?, reason: String?, covered: Covered? = null,
    ): JsonObject = when (style) {
        // 模型单步被守卫叫停时任务就此结束,用不到说明
        RefusalStyle.Model -> if (code == "approval_unavailable") notRun(code,
            "This step spends money, but this run cannot collect the user's approval. The action was not run. " +
                "Do not retry this action in this run; explain the limitation to the user.") {
            hit?.let { put("action", it.action.name); put("matched", it.matched) }
            put("counts_as_failure", false)
        } else if (hit == null) notRun(code, if (code == OWN_APP) Feedback["own_app"] else code) else {
            val blocked = if (reason != null) mismatch(hit, reason) else if (covered != null) covered(hit, covered) else required(hit)
            if (before.isEmpty()) blocked else JsonObject(blocked + ("guard" to JsonArray(before.map { it.toJson() })))
        }
        RefusalStyle.Script -> {
            val message = when (code) {
                "guard_stopped" -> "Huanger's operation guard stopped the task."
                "guard_warning" -> "Huanger's operation guard flagged this action; it was not run."
                "confirmation_required" -> "this step spends money (${hit?.matched})"
                "confirmation_mismatch" -> "this payment step (${hit?.matched}) does not match what the user approved ($reason)"
                "approval_unavailable" -> "this step spends money and this run cannot get the user's approval; the action was not run"
                "target_unresolved" -> "that ref is not on the latest snapshot; call huanger.snapshot() again"
                TARGET_COVERED -> "the target is covered by a dialog; close it first"
                OWN_APP -> Feedback["own_app"]
                else -> error("unknown refusal $code")
            }
            notRun(code, message) { hit?.let { put("action", it.action.name); put("matched", it.matched) } }
        }
        RefusalStyle.Code -> notRun(code, code)
    }

    /** 实验开关「删除前也先问我」打开时,删除这一步没有用户这一次的同意。 */
    fun deleteAsk(hit: Irreversible) = buildJsonObject {
        put("ok", false); put("error", "confirmation_required"); put("executed", false)
        put("action", hit.action.name); put("matched", hit.matched)
        put("message", "This step deletes something (${hit.matched}) and the user asked to be asked before any deletion, so it was not run. " +
            "If you only meant to clear or change the text in an input or search box, that is editing, not deleting: do not ask, " +
            "use phone_clear_text on the box (or its point) and then type. " +
            "Otherwise call request_confirmation (action delete, target = what is deleted and where, content = what exactly is removed; amount may be left empty), " +
            "and do this step right after the user approves. $SINGLE_USE")
        put("recoverable", true); put("counts_as_failure", false)
    }

    private fun required(hit: Irreversible) = buildJsonObject {
        put("ok", false); put("error", "confirmation_required")
        put("action", hit.action.name); put("matched", hit.matched)
        put("message", if (hit.action == IrrevAction.pay) "This step is a payment, so it was not run. $PAYMENT_TAKEOVER"
            else if (hit.action == IrrevAction.order && PaymentAuth.DIRECT_PAY) "This step spends money (order), so it was not run. Call request_confirmation once for this order (payee, item, amount shown); " +
                "after approval go on through submitting, the cashier and picking the card without asking again, until the payment identity check. $SEVERAL_ORDERS"
            else "This step spends money (${hit.action.name}), so it was not run. First call request_confirmation saying where, what is bought and how much it costs, and do it after the user approves. $SINGLE_USE" +
                if (hit.action == IrrevAction.order) " $SEVERAL_ORDERS" else "")
        put("recoverable", true); put("counts_as_failure", false)
    }

    /** 要点的位置被盖住了(多半是弹窗),命中的花钱字样是盖在上面的那个控件的:先关掉它。 */
    private fun covered(hit: Irreversible, c: Covered) = buildJsonObject {
        put("ok", false); put("error", "confirmation_required"); put("executed", false)
        put("action", hit.action.name); put("matched", hit.matched)
        coveredFields(c)
    }

    private fun mismatch(hit: Irreversible, reason: String) = buildJsonObject {
        put("ok", false); put("error", "confirmation_mismatch")
        put("action", hit.action.name); put("matched", hit.matched); put("reason", reason)
        put("message", "This step does not match the action the user approved ($reason). That approval is void, and this step was not run. " +
            if (hit.action == IrrevAction.order && PaymentAuth.DIRECT_PAY) "If the order changed (amount, payee or item), call request_confirmation again with what the screen shows now."
            else "If it still needs doing, call request_confirmation again describing this step truthfully, and do it right after the user approves.")
        put("recoverable", true); put("counts_as_failure", false)
    }

    private fun notRun(error: String, message: String, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("ok", false); put("error", error); put("message", message); put("executed", false)
        extra()
    }
}
