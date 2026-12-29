package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.tool.markRefused
import ai.xianhuang.agent.core.tool.markDispatched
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
        ctx.endNotDone = st
        return ToolExecution(buildJsonObject {
            put("ok", false); put("reported", true); put("subtype", st); put("recoverable", rec); put("counts_as_failure", false)
            // F3E B4:报告没办成本身不是一次失败:refused、没执行
            put("executed", false); markRefused()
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
            "card" to str("decision (default) or inquiry (light confirm only; open questions use decision).", listOf("decision", "inquiry"))),
        listOf("prompt"))

    /** 卡片上给用户看的字:日期和星期对不上时星期按日期改对(见 [ai.xianhuang.agent.core.agent.WeekdayDates.fixCard])。 */
    private fun dated(text: String, ctx: ToolContext): String {
        val today = java.time.Instant.ofEpochMilli(ctx.clock()).atZone(ctx.zone).toLocalDate()
        val words = ctx.config.utterances?.all?.joinToString("\n") ?: ctx.config.runSpec?.goal.orEmpty()
        return ai.xianhuang.agent.core.agent.WeekdayDates.fixCard(text, words, today)
    }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val asked = dated(a.str("prompt", max = 1000)!!.trim(), ctx)
        // F-10(0.7.3.5 r2mi-07):卡上的按钮只能单选,题干却写「可以多选」:有按钮时把那句改成只能选一项、其他写在「其他」里
        val q = if (runCatching { a.strList("options", 2, 8) }.getOrNull().isNullOrEmpty()) asked else SinglePick.prompt(asked)
        // 先查再问:问的是查得到的事(付款成功没、发车时间、地址),对应的信息源还没查过就先退回一次
        LookupBeforeAsk.refusal(q, ctx)?.let { return ToolExecution(it) }
        // 要密码、证件号、卡号、API Key:不在对话里问,改出密码箱录入卡片(ADR 0047),值不经对话、不交给模型
        VaultAsk.intercept(q, ctx)?.let { return it }
        // 禁购刚拦下一步、这张卡问的就是那一步(0.7.3.10 N3):点选项解除不了禁购,不给选项,改成开放提问,并如实告诉用户要自己打字
        ctx.purchaseBan.liftAsk(q, runCatching { a.strList("options", 2, 8) }.getOrNull())?.let { note ->
            return ToolExecution(okObj {
                put("asked", true)
                put("note", ai.xianhuang.agent.core.prompt.Feedback.format("ask_user_ban_typed", "said" to ctx.purchaseBan.source))
            }, outcome = Outcome.Input(q.trimEnd() + note, null))
        }
        // 询问卡(0.7.2.7):按钮和动作由模型给,至少一个;不走决策卡的选项过滤(没有下单类选项,只有回话、跳页、关闭)
        if (a.str("card") == "inquiry") {
            val labels = a.strList("options", 2, 3, itemMax = 20)?.map { dated(it.trim(), ctx) }?.distinct()?.takeIf { it.size >= 2 }
                ?: throw ArgError("options", "card=inquiry needs 2 or 3 short reply buttons")
            val inquiry = ai.xianhuang.agent.core.inquiry.Inquiry(labels.map { ai.xianhuang.agent.core.inquiry.InquiryAction(it) })
            // 询问卡没开(远程总闸 inquiryCard=false 或这类任务不给):同样的按钮退回决策卡
            if (ctx.config.inquiryCards == null) return ToolExecution(okObj { put("asked", true) }, outcome = Outcome.Input(q, inquiry.labels))
            return ToolExecution(okObj { put("asked", true); put("card", "inquiry") }, outcome = Outcome.Input(q, inquiry.labels, inquiry))
        }
        val given = a.strList("options", 2, 8)?.map { dated(it.trim(), ctx) }?.distinct()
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
        }, outcome = Outcome.Input(q, shown))
    }

    /** 选项里提议下单、拼单、付款的说法。 */
    private val ORDER_OPTION = Regex("下单|拼单|立即购买|直接买|帮你买|去付款|立即付款|去支付|立即支付|去结算|提交订单|(?i)\\b(order|checkout|buy now)\\b")
}

/**
 * 追问卡的按钮只能单选(F-10,0.7.3.5 第二轮小米 r2mi-07):题干写「可以多选，直接点选或把想看的都打出来」,卡上却是单选圆点。
 * 上一轮只改了提示词(ask_user 工具说明),模型照样写;这里在执行层改题干:有「多选 / 可多选 / 可以多选 / 可以选几个」
 * 这类说法的那一小句去掉,句末补一句只能选一项、其他写在「其他」里(中文题干补中文,别的补英文)。「多选一」不算。
 */
internal object SinglePick {
    private val MULTI = Regex(
        "(?:可以|可|能|允许|支持)?多选(?!一)|(?:可以|可|能|都可以|随便)(?:选|挑)(?:几个|多个|多项|几项)|(?:选|挑)(?:几个|多个|多项)都(?:行|可以)|" +
            "可(?:以)?同时选|(?i)\\b(?:select|choose|pick)\\s+(?:all\\s+that\\s+apply|multiple|several|more\\s+than\\s+one|any\\s+number)\\b|" +
            "(?i)\\bmultiple\\s+(?:choices?|selections?|answers?)\\s+(?:are\\s+)?(?:allowed|ok|fine)\\b",
    )
    const val NOTE_ZH = "（只能选一项，其他写在「其他」里）"
    const val NOTE_EN = " (Pick one; type any others in “Other”.)"

    fun prompt(q: String): String {
        if (!MULTI.containsMatchIn(q)) return q
        var out = q
        // 从后往前去掉含多选说法的那一小句,连同紧跟着的一个标点
        while (true) {
            val m = MULTI.find(out) ?: break
            val start = out.lastIndexOfAny(DELIMS, m.range.first).let { if (it < 0) 0 else it + 1 }
            var end = out.indexOfAny(DELIMS, m.range.last + 1).let { if (it < 0) out.length else it + 1 }
            // 括号里的整句(「（可多选）」):连括号一起去掉
            if (start > 0 && out[start - 1] in "（(" && end <= out.length && end > 0 && out[end - 1] in "）)") {
                out = out.removeRange(start - 1, end); continue
            }
            if (end < out.length && out[end - 1] in "（(") end -= 1
            out = out.removeRange(start, end)
        }
        out = out.trim().trimStart('，', ',', '；', ';')
        val zh = q.any { it in '\u4e00'..'\u9fff' }
        return out.trimEnd() + if (zh) NOTE_ZH else NOTE_EN
    }

    private val DELIMS = charArrayOf('，', ',', '。', '；', ';', '！', '!', '？', '?', '\n', '（', '）', '(', ')')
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
        // 先按交出去算;没送到用户手里时由 ToolDispatcher.noteTakeoverUnavailable 还原成交之前的样子
        if (r == "payment") { ctx.orderDoneBeforeHandoff = ctx.orderPlacedOrHandedOff; ctx.orderPlacedOrHandedOff = true }
        // 屏上真有的验证页 / 登录墙(风控判定只认它,不认 message 里的字,0724 §7-9)
        val screen = ai.xianhuang.agent.core.uistate.VerifyPage.blocker(shown)
        // F3E B4:交给用户只算派发;用户交回、屏上 PaymentResult 判到付款成功时由 noteTakeover 记成已确认,之后订单结果卡核对通过也算
        // 登录、验证、要用户决定这类交接不是对外写操作,不进账(否则交回答前永远读不回,每次都附「没能确认:操作 hand_to_user」)。
        // 付款那笔是用户亲手付的:账本里写成「交给你的付款 ¥31.5」(对象用申报的金额,没有金额用商品),不写「请你处理」
        val expect = if (r == "payment") ai.xianhuang.agent.core.agent.EffectExpect.handed(ai.xianhuang.agent.core.agent.EffectKind.Pay, amount ?: item?.take(40), amount)
            else ai.xianhuang.agent.core.agent.EffectExpect.None.toJson(ai.xianhuang.agent.core.agent.EffectKind.Other)
        return ToolExecution(okObj { markDispatched(expect); if (r != "payment") put(ai.xianhuang.agent.core.tool.NO_LEDGER, true); put("handedOver", true) }, outcome = Outcome.Takeover(r, m, item, amount, address, app, permission, screen))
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
