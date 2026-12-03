package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.knowledge.Link
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Entry
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.argStr
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import ai.xianhuang.agent.core.tool.LinkPolicy
import ai.xianhuang.agent.core.uistate.action
import ai.xianhuang.agent.core.uistate.session

/**
 * 打开链接或设置页;提速开关 deepLinks 打开时全部可用。开关关着时也提供,但只能开参考资料里带关键词空位的搜索链接([Link.template]),
 * 以及闲晃业务任务里 biz_union_search 查到并登记进放行名单的美团联盟链接(副屏下单),设置页不开。
 * 不可逆判定里它只是打开页面;落到付款页时让模型交给用户,页面上的操作照常过关卡。
 */
internal object OpenLink : PhoneTool {
    override val verb = Verb.OpenLink
    override val batchable = true
    override val routable = true
    override val risk = Risk.Write
    /**
     * 手机一组收着时也给(短说明在 prompts/entries/phone_open_link.md),调用后展开手机组。只在不按需加载时生效——
     * 也就是有闲晃业务工具的任务([ToolDisclosure.deferred]);按需加载的工具不随组给,也不当入口。
     * 之前只去掉了按需加载,手机组收着时它既不在工具列表里、load_tools 也不认,副屏下单只能改用 phone_launch_app 自己搜。
     */
    override val entry = Entry.Opens
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef("phone_open_link",
        Prompts.tool("phone_open_link", "settings_actions" to LinkPolicy.SETTINGS_ACTIONS.joinToString(), "app_details" to LinkPolicy.APP_DETAILS),
        mapOf(
            "uri" to str("The link to open, e.g. a link from the reference notes, or package:<name> for app details."),
            "action" to str("An Android settings action from the list above."),
            "package" to str("Exact package name of the app that should open the link; required for http(s) links."),
            "keyword" to str("Search words for a link that contains {keyword}; the link itself stays unchanged."),
        ))

    // 手机上一直提供:开关关着时只放行参考资料里带关键词空位的搜索链接(和闲晃业务登记的美团联盟链接),设置页仍要开关
    override fun available(ctx: ToolContext) = true

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val uri = a.str("uri", max = 2000)?.trim()
        val action = a.str("action")?.trim()
        val pkg = a.str("package")?.trim()
        LinkPolicy.check(action, uri, pkg)?.let { return fail("invalid_link", it) }
        if (!ctx.phone.deepLinks && action != null) return fail("invalid_link", Feedback["link_not_listed"])
        if ((uri to pkg) in ctx.deadLinks) return fail("invalid_link", Feedback["link_dead"])
        if (action == null && (uri to pkg) !in ctx.allowedLinks) {
            return fail("invalid_link", Feedback["link_not_listed"])
        }
        val keyword = a.str("keyword", max = 100)?.trim()
        val template = uri != null && Link.KEYWORD in uri
        if (template && keyword.isNullOrEmpty()) return fail("invalid_link", Feedback["link_needs_keyword"])
        val target = if (template) Link("", uri!!, pkg).fill(keyword!!) else uri
        if (target != uri) LinkPolicy.check(action, target, pkg)?.let { return fail("invalid_link", it) }
        // 换了页面,之前被拒的付款申报就不是这次的了
        ctx.refusedPay = null
        val r = ctx.action(ctx.phone.screen.openLink(action, target, pkg))
        if (r.content["ok"] != JsonPrimitive(true)) return r
        ctx.appOpened = true
        ctx.session.justLaunched()
        val s = ctx.session.peek()
        val pay = s?.let { IrreversibleDetector.paymentPage(it) }
        val hints = listOfNotNull((r.content["hint"] as? JsonPrimitive)?.content)
        return ToolExecution(JsonObject(r.content.filterKeys { it != "hint" } + buildMap {
            put("currentApp", s?.packageName?.let(::JsonPrimitive) ?: JsonNull)
            if (pay != null) put("paymentPage", JsonPrimitive(true))
            if (hints.isNotEmpty()) put("hint", JsonPrimitive(hints.joinToString(" ")))
        }), changed = r.changed)
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("action") ?: o.argStr("uri")
}
