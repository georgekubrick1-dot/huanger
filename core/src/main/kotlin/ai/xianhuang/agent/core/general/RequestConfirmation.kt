package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.CONFIRM_ACTIONS
import ai.xianhuang.agent.core.tool.CONFIRM_FIELD_MAX
import ai.xianhuang.agent.core.tool.HINT_PAYMENT_TAKEOVER
import ai.xianhuang.agent.core.tool.Outcome
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.capField
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.okObj
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.put
import ai.xianhuang.agent.core.uistate.confirmTarget
import ai.xianhuang.agent.core.uistate.focus
import ai.xianhuang.agent.core.uistate.lastSnapshot
import ai.xianhuang.agent.core.uistate.session

/**
 * 花钱的那一步(下单、屏上有应付金额时的提交等)前请用户同意;询问时只有这一种要问。付款本身不在这里,交给用户亲手付。
 * 申报的前台核对用此刻重新读的一屏(不登记编号,不动模型手里的 ref)。
 */
internal object RequestConfirmation : SurfaceAware {
    override val verb = Verb.RequestConfirmation
    override val label = "请你同意"
    override val risk = Risk.Read
    override val def = ToolDef("request_confirmation",
        Prompts.tool("request_confirmation"),
        mapOf(
            "action" to str("Kind of the action that was refused: order = placing an order or booking, submit = another payment or submission, send = sending content, delete = deleting something, other.", CONFIRM_ACTIONS),
            "target" to str("Who or what the action affects, as shown on screen: for spending, who the money goes to (shop, seller, service); for send, the recipient; for delete, where the thing is. At most $CONFIRM_FIELD_MAX characters."),
            "content" to str("What is bought (item, spec, quantity), sent or deleted. At most $CONFIRM_FIELD_MAX characters."),
            "amount" to str("Amount and currency the user will pay, as shown on screen."),
            "app" to str(APP_NOTE),
            "orders" to kotlinx.serialization.json.buildJsonObject { put("type", "integer") },
        ), listOf("action", "target", "content", "amount", "app"))

    /** app 参数写什么按本任务的屏说:一块屏时写那块的写法,几块屏时各写一句。 */
    override fun def(ctx: ToolContext): ToolDef {
        val base = super.def(ctx)
        val surfaces = ctx.focus.surfaces
        val how = if (surfaces.size == 1) surfaces.single().targetNote
        else surfaces.joinToString("; ") { "on the ${it.id} screen, ${it.targetNote}" }
        // 实验开关「删除前也先问我」打开时,删除不花钱、金额可以不写:金额不再是必填(关着时和以前完全一样)
        val required = if (ctx.askBeforeDelete()) base.required - "amount" else base.required
        return ToolDef(base.name, base.description, base.props + ("app" to str("$APP_NOTE: $how.")), required)
    }

    private const val APP_NOTE = "Where the action happens, as on screen now"
    /** 被按删除拦下后,模型常把那一步如实写成的类别(保存、完成一类):这两种在等删除同意时按删除出卡。 */
    private val BLOCKED_AS_DELETE = setOf(IrrevAction.other, IrrevAction.submit)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        checkSurface(a, ctx)
        val action = a.str("action")!!.trim()
        val declared = IrrevAction.entries.firstOrNull { it.name == action }
            ?: throw ArgError("action", "must be one of ${CONFIRM_ACTIONS.joinToString("|")}")
        // 执行入口刚按删除拦下一步(「删除前也先问我」开着),模型却按 other / submit 来申请、也写不出金额(0735 F-05:
        // 「保存这条日程」被拒成参数不对,用户没看到卡,模型换路做成了):按执行入口判定的类别出卡。卡上写的是删除,
        // 这次同意也只对得上那一步删除(见 ConfirmationGate.permits);没被拦过、写了金额、下单和付款的申请都照旧
        val kind = if (declared in BLOCKED_AS_DELETE && ctx.deleteAwaitingAsk != null && ctx.askBeforeDelete() &&
            a.str("amount", max = 10000)?.any(Char::isDigit) != true) IrrevAction.delete else declared
        // 清空、改写输入框或搜索框里的字是编辑,不是删除:不出卡,直接放行,运行记录里留一条(0.7.2.0 闲鱼「要你同意:删除」卡)
        if (ai.xianhuang.agent.core.gate.FieldEdit.declared(kind, a.str("target", max = 10000).orEmpty(), a.str("content", max = 10000).orEmpty())) {
            return ToolExecution(okObj {
                // 不登记同意,也不说「已同意」(I-14):改框里的字本来就不用申请;说成 approved:true 而真点下去命中词表又被拦,两头对不上
                put("asked", false); put("approved", false); put("no_approval_needed", true); put("field_edit", true)
                put("message", ai.xianhuang.agent.core.gate.FieldEdit.HINT)
            }, record = kotlinx.serialization.json.buildJsonObject { put("gate", "field_edit_pass") })
        }
        ctx.purchaseBudget.check(a.str("amount", max = 10000))?.let { reason ->
            return fail(reason, ai.xianhuang.agent.core.prompt.Feedback["failure.$reason"])
        }
        // 用户说了别下单、之后没亲口说要买(ADR 0074):原话否定的那一步不弹卡,直接退回说明——卡上的点击不推翻用户打的字;
        // 原话没否定的只换页的进入结算不用卡,直接点;其余照常出卡,同意后真放行那一下(禁购不拦没否定的动作)
        val ban = ctx.purchaseBan
        if (ban.active) {
            val text = a.str("target", max = 10000).orEmpty() + " " + a.str("content", max = 10000).orEmpty()
            val spends = a.str("amount", max = 10000)?.any(Char::isDigit) == true && kind != IrrevAction.delete && kind != IrrevAction.send
            val step = ban.stepOf(kind, text, spends)
            if (ban.covers(step)) {
                ban.noteRefused(step)
                return fail(ai.xianhuang.agent.core.action.Refusals.PURCHASE_BANNED,
                    ai.xianhuang.agent.core.prompt.Feedback.format(ai.xianhuang.agent.core.action.Refusals.PURCHASE_BANNED,
                        "matched" to (step?.name ?: kind.name), "said" to ban.source))
            }
            if (step == ai.xianhuang.agent.core.action.PurchaseBan.Step.Entry) {
                return ToolExecution(okObj {
                    put("asked", false); put("approved", false); put("no_approval_needed", true)
                    put("message", ai.xianhuang.agent.core.prompt.Feedback.format("purchase_ban.entry_open", "said" to ban.source))
                }, record = kotlinx.serialization.json.buildJsonObject { put("gate", "purchase_ban_entry_open") })
            }
        }
        if (kind == IrrevAction.pay) {
            ctx.refusedPay = ConfirmationRequest(kind, capField(a.str("target", max = 10000)!!), capField(a.str("content", max = 10000)!!),
                a.str("amount", max = 10000)?.let(::capField), a.str("app")!!.trim())
            return fail("payment_requires_takeover", HINT_PAYMENT_TAKEOVER)
        }
        // 只有花钱要问:写不出金额的操作不用申请,直接做;取消订单不花钱但要问一次,金额可以不写(屏上的订单价不核)
        val cancelling = kind != IrrevAction.order && kind != IrrevAction.submit && kind != IrrevAction.send &&
            Regex("取消|撤销|cancel", RegexOption.IGNORE_CASE).containsMatchIn((a.str("target") ?: "") + (a.str("content") ?: ""))
        // 实验开关「删除前也先问我」打开时:删除不花钱,金额可以不写
        val deleting = kind == IrrevAction.delete && ctx.askBeforeDelete()
        if (!cancelling && !deleting && a.str("amount")?.any(Char::isDigit) != true) throw ArgError("amount",
            "required: the total the user will pay, as shown on screen. An action that spends no money needs no approval: do it directly")
        // U-11:多单由模型按原话声明,只增不减;每一单照样过这张卡
        (a.o["orders"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it > 1 }?.let { n ->
            ctx.declaredOrders = maxOf(ctx.declaredOrders ?: 1, n)
        }
        val app = ctx.confirmTarget(a.str("app")!!.trim())
        // 桌面上刚长按的那一样的删除:对象写成带位置的说法(同一页两个同名小组件时卡上分得清,不带别的组件上的字)
        val held = ctx.launcherHeld?.takeIf { kind == IrrevAction.delete }
        val target = capField(ai.xianhuang.agent.core.uistate.LauncherItem.onCard(held, ctx.currentStep, app.takeIf { '.' in it }, a.str("target", max = 10000)!!))
        val content = capField(a.str("content", max = 10000)!!)
        val amount = a.str("amount", max = 10000)?.let(::capField)
        // 同一对话里上一轮比过价(唐煜 XH1-003:16:32 读到 26.1,16:45 叫车是 28.8):价变了确认卡上写出来
        val change = PriceTable.change(ctx.priorPrices, ctx.priceTable.rows, target, content, amount)
        val req = ConfirmationRequest(kind, target, content, amount, app, change)
        val fg = ctx.session.peek()?.packageName ?: ctx.lastSnapshot?.packageName
        return ToolExecution(okObj { put("asked", true) }, outcome = Outcome.Confirm(req, fg))
    }
}
