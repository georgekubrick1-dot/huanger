package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.action.PurchaseIntent
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.FAILURE_SUBTYPES
import ai.xianhuang.agent.core.tool.Outcome
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.TAKEOVER_REASONS
import ai.xianhuang.agent.core.uistate.PermissionDialogs
import ai.xianhuang.agent.core.tool.TAKEOVER_REASON_ALIASES
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.bool
import ai.xianhuang.agent.core.tool.capField
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.okObj
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import ai.xianhuang.agent.core.uistate.lastSnapshot
import ai.xianhuang.agent.core.uistate.session

/** 做不成、问用户或交给用户的工具:结果里带给循环的 [Outcome]。 */
internal object EndNotDone : AgentTool {
    override val verb = Verb.EndNotDone
    override val label = "说明没办成的原因"
    override val risk = Risk.Read
    override val def = ToolDef("end_not_done",
        Prompts.tool("end_not_done"),
        mapOf("message" to str("The concrete blocker, what was and was not completed, and the screen's current state."),
            "subtype" to str("Failure kind (default interaction_failed).", FAILURE_SUBTYPES),
            "recoverable" to bool("Whether a retry could still succeed (default false).")),
        listOf("message"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val m = a.str("message", max = 8000)!!
        val st = a.str("subtype") ?: "interaction_failed"
        if (st !in FAILURE_SUBTYPES) throw ArgError("subtype", "must be one of ${FAILURE_SUBTYPES.joinToString("|")}")
        val rec = a.bool("recoverable", false)
        unreadableTooSoon(ctx)?.let { wait -> return ToolExecution(buildJsonObject {
            put("ok", false); put("error", "keep_waiting"); put("executed", false); put("counts_as_failure", false)
            put("message", "This app often takes a while to show its first screen on a secondary display. Do not give up yet: " +
                "call wait (about 10 seconds), then phone_launch_app the same app once more and phone_observe. " +
                "Only if the window is still unreadable after about ${wait / 1000} more seconds call end_not_done again.")
        }) }
        return ToolExecution(buildJsonObject {
            put("ok", false); put("reported", true); put("subtype", st); put("recoverable", rec); put("counts_as_failure", false)
        }, outcome = Outcome.Failure(m, st, rec))
    }
}

/**
 * 副屏子任务(比价、同时办)刚打开 App 时常停在启动画面、读不到界面(真机 XH2-013:淘宝 a3 第 42~56 秒、小红书 c1 约 30 秒)。
 * 开局不到 [UNREADABLE_PATIENCE_MS] 时,屏上此刻读不到东西就不收下 end_not_done,让它再等、在副屏上重开一次 App;
 * 过了这个时长、或屏上读得到东西(真做不成)照常结束。返回还要等的毫秒数,不拦为 null。
 */
internal const val UNREADABLE_PATIENCE_MS = 75_000L

internal fun unreadableTooSoon(ctx: ToolContext): Long? {
    if (ctx.config.runSpec?.phoneComparison != true) return null
    val left = UNREADABLE_PATIENCE_MS - (ctx.clock() - ctx.startedAtMs)
    if (left <= 0) return null
    val s = runCatching { ctx.lastSnapshot }.getOrNull()
    val unreadable = s == null || s.elements.none { it.meaningful } || s.unreadableApp != null && s.elements.count { it.name.isNotBlank() } == 0
    return if (unreadable) left else null
}

internal object AskUser : AgentTool {
    override val verb = Verb.AskUser
    override val label = "问你一个问题"
    override val risk = Risk.Read
    override val def = ToolDef("ask_user",
        Prompts.tool("ask_user"),
        mapOf("prompt" to str("The question to show the user."),
            "options" to buildJsonObject {
                put("type", "array"); put("description", "Optional 2-8 answer choices."); put("minItems", 2); put("maxItems", 8)
                put("items", buildJsonObject { put("type", "string") })
            },
            // 询问卡(0.7.2.7):轻量确认、补充信息用;有后果的拍板仍用决策卡(不给 card 或 card=decision)
            "card" to str("decision (default) or inquiry.", listOf("decision", "inquiry"))),
        listOf("prompt"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val q = a.str("prompt", max = 1000)!!.trim()
        // 先查再问:问的是查得到的事(付款成功没、发车时间、地址),对应的信息源还没查过就先退回一次
        LookupBeforeAsk.refusal(q, ctx)?.let { return ToolExecution(it) }
        // 要密码、证件号、卡号、API Key:不在对话里问,改出密码箱录入卡片(ADR 0047),值不经对话、不交给模型
        VaultAsk.intercept(q, ctx)?.let { return it }
        // 询问卡(0.7.2.7):按钮和动作由模型给,至少一个;不走决策卡的选项过滤(没有下单类选项,只有回话、跳页、关闭)
        if (a.str("card") == "inquiry") {
            val labels = a.strList("options", 2, 3, itemMax = 20)?.map(String::trim)?.distinct()?.takeIf { it.size >= 2 }
                ?: throw ArgError("options", "card=inquiry needs 2 or 3 short reply buttons")
            val inquiry = ai.xianhuang.agent.core.inquiry.Inquiry(labels.map { ai.xianhuang.agent.core.inquiry.InquiryAction(it) })
            // 询问卡没开(远程总闸 inquiryCard=false 或这类任务不给):同样的按钮退回决策卡
            if (ctx.config.inquiryCards == null) return ToolExecution(okObj { put("asked", true) }, outcome = Outcome.Input(q, inquiry.labels))
            return ToolExecution(okObj { put("asked", true); put("card", "inquiry") }, outcome = Outcome.Input(q, inquiry.labels, inquiry))
        }
        // 录制路书的对话(0.6.18.3):要录什么只有用户知道,不给猜出来的选项当决策卡,只问开放问题(用户自己说)
        val recording = ctx.config.routeRecording?.recordingConversation() == true && ctx.config.runSpec?.provenance?.origin != ai.xianhuang.agent.core.run.RunOrigin.Child
        val given = if (recording) null else a.strList("options", 2, 8)?.map(String::trim)?.distinct()
        // 用户这次没说要买时,不主动给「下单」「拼单」这类选项(XH2-013 b2:选项里冒出「拼多多也直接拼单下单」)
        val buyAsked = ctx.config.utterances?.let { PurchaseIntent.requested(it.asked) } ?: true
        val opts = if (buyAsked || given == null) given else given.filterNot { ORDER_OPTION.containsMatchIn(it) }.takeIf { it.size >= 2 } ?: given.takeIf { it.none { o -> ORDER_OPTION.containsMatchIn(o) } }
        if (given != null && opts == null) throw ArgError("options", "do not offer to place an order or group-buy; the user has not asked to buy. Give at least 2 choices without ordering")
        if (opts != null && opts.size < 2) throw ArgError("options", "must have at least 2 different choices")
        // 用户说了别下单:提议下单、付款的选项不给用户点(K12s S6:第一个选项是「先登录点评,然后选一家下单」)
        val (shown, dropped) = ctx.purchaseBan.filterOptions(opts)
        return ToolExecution(okObj {
            put("asked", true)
            if (dropped.isNotEmpty()) {
                put("droppedOptions", kotlinx.serialization.json.JsonArray(dropped.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                put("note", ai.xianhuang.agent.core.prompt.Feedback.format("ask_user_purchase_dropped", "said" to ctx.purchaseBan.source))
            } else if (opts != given) put("note", "Ordering choices were removed: the user has not asked to buy.")
            if (recording && a.o.containsKey("options")) put("note", "Recording conversation: choices are not shown. Ask an open question and let the user say what to record in their own words; never guess the app or task for them.")
        }, outcome = Outcome.Input(q, shown))
    }

    /** 选项里提议下单、拼单、付款的说法。 */
    private val ORDER_OPTION = Regex("下单|拼单|立即购买|直接买|帮你买|去付款|立即付款|去支付|立即支付|去结算|提交订单|(?i)\\b(order|checkout|buy now)\\b")
}

/** 交给用户亲手操作屏幕;要过锁屏关卡(用户要在屏上操作)。 */
internal object HandToUser : SurfaceAware {
    /** 前台是权限框时按权限种类写标题的那几种原因;登录、付款、要用户决定的照原因写。 */
    private val PERMISSION_REASONS = setOf("access_blocked", "captcha", "other")

    override val verb = Verb.HandToUser
    override val label = "请你处理"
    override val risk = Risk.Write
    override val withScreens = true
    override val def = ToolDef("hand_to_user",
        Prompts.tool("hand_to_user"),
        mapOf("reason" to str("Why the user is needed.", TAKEOVER_REASONS),
            "message" to str("Tell the user what to do and where the task stopped. For payment: the item, spec, quantity, the amount shown on screen and the address."),
            "item" to str("For payment: the item, spec and quantity, as shown on screen."),
            "amount" to str("For payment: the amount the user will pay, with currency, as shown on screen."),
            "address" to str("For payment: the delivery address shown on screen, if any.")),
        listOf("reason", "message"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        checkSurface(a, ctx)
        val raw = a.str("reason")!!
        val given = TAKEOVER_REASON_ALIASES[raw] ?: raw
        if (given !in TAKEOVER_REASONS) throw ArgError("reason", "must be one of ${TAKEOVER_REASONS.joinToString("|")}")
        val m = a.str("message", max = 1000)!!
        // 交给用户时在哪个 App:用户跳过后同一 App 的登录不再交给用户;没有屏幕能力或读不到时为 null
        val shown = try { ctx.session.peek() ?: ctx.lastSnapshot }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { ctx.lastSnapshot }
        val r = riskLabel(given, shown)
        // 付款:模型没写的项用之前被拒的付款申报里的
        val declared = ctx.refusedPay.takeIf { r == "payment" }
        // 只给紧接着的那次付款接管用,之后无关的付款不串用
        if (declared != null) ctx.refusedPay = null
        val item = a.str("item", max = 10000)?.let(::capField) ?: declared?.content
        val amount = a.str("amount", max = 10000)?.let(::capField) ?: declared?.amount
        val address = a.str("address", max = 10000)?.let(::capField)
        val app = shown?.packageName ?: ctx.lastSnapshot?.packageName
        // 前台是系统权限框:卡片按权限种类写标题(「需要授权位置权限」),不按模型给的原因写成风控验证一类
        val permission = if (r in PERMISSION_REASONS) PermissionDialogs.takeoverKind(shown, m) else null
        if (r == "payment") ctx.orderPlacedOrHandedOff = true
        // 屏上真有的验证页 / 登录墙(风控判定只认它,不认 message 里的字,0724 §7-9)
        val screen = ai.xianhuang.agent.core.uistate.VerifyPage.blocker(shown)
        return ToolExecution(okObj { put("handedOver", true) }, outcome = Outcome.Takeover(r, m, item, amount, address, app, permission, screen))
    }

    /**
     * 交接卡上的原因:模型写 access_blocked(卡上是「风控验证」),而读到的那一屏是 App 界面、
     * 上面看不出风控拦截、限流或验证页时,按 other 写(卡上「需要你处理」)。
     * 0.7.2.10 回归 7602 2r:时钟打不开、应用访问没开,模型交接时写了 access_blocked,卡上成了「风控验证」。
     * 网页(风控常只在 HTTP 状态和接口响应里看得出)和读不到屏时照模型写的。
     */
    internal fun riskLabel(given: String, shown: ai.xianhuang.agent.core.uistate.ScreenSnapshot?): String {
        if (given != "access_blocked" || shown == null || shown.web != null) return given
        if (shown.elements.isEmpty() && shown.windows.isNotEmpty()) return given
        return if (ai.xianhuang.agent.core.uistate.VerifyPage.riskControl(shown) != null) given else "other"
    }
}
