package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.tool.markNotOk
import ai.xianhuang.agent.core.tool.markVerified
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

    private val searchOnlyDef = ToolDef("phone_open_link",
        "Open a listed search or direct link from the reference notes on the phone, or an ordinary http(s) web page in a browser app (package = that browser).",
        mapOf(
            "uri" to str("The link to open from the reference notes."),
            "package" to str("Exact package name of the app that should open the link; required for http(s) links."),
            "keyword" to str("Search words for a link that contains {keyword}; the link itself stays unchanged."),
        ))

    /** C-9: deepLinks 关闭时从工具 Schema 隐藏 action / settings_actions,避免模型误调系统设置 action 触发 invalid_link。 */
    override fun def(ctx: ToolContext): ToolDef = if (ctx.phone.deepLinks) def else searchOnlyDef

    /** C-9: 预编译内置 page-rules 中已启用流与直达入口的结构化模板深链白名单 (uri -> allowed package)。 */
    private val pageRuleTemplates: Set<Pair<String, String?>> by lazy {
        val set = ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet.bundled()
        buildSet {
            for (link in set.links) {
                if (link.template && LinkPolicy.check(null, link.uri, link.packageName) == null) {
                    add(link.uri to link.packageName)
                }
            }
            for (flow in set.flows) {
                if (!flow.enabled) continue
                for (step in flow.steps) {
                    val u = step.uri?.takeIf { Link.KEYWORD in it } ?: continue
                    val lp = step.linkPackage
                    if (LinkPolicy.check(null, u, lp) == null) add(u to lp)
                    if (lp == null && LinkPolicy.check(null, u, flow.packageName) == null) add(u to flow.packageName)
                }
            }
        }
    }

    internal fun isAllowedLink(uri: String?, pkg: String?, allowedLinks: Set<Pair<String, String?>>): Boolean {
        if (uri == null) return false
        if ((uri to pkg) in allowedLinks) return true
        if (browserPage(uri, pkg)) return true
        return Link.KEYWORD in uri && (uri to pkg) in pageRuleTemplates
    }

    /**
     * 用浏览器 App 打开普通网页(0.7.3.7 C2,TL-3:浏览器题里直接开网址 353 次全被拒,模型转去地址栏手打,QQ 浏览器打字
     * 反复失败撞上限)。只认 http(s) 网页、只用浏览器打开;安装包和应用商店链接、付款收银台链接(和已拒路线同一认法)、
     * 本机和局域网地址(和走代理直连同一认法)、字面 IP 照旧不开。打开后页面上的操作照常过关卡,落到付款页照旧交给用户。
     */
    private val WEB = Regex("^https?://", RegexOption.IGNORE_CASE)

    internal fun browserPage(uri: String, pkg: String?): Boolean {
        if (pkg == null || pkg !in ai.xianhuang.agent.core.agent.RunJudge.BROWSER_PACKAGES || !WEB.containsMatchIn(uri)) return false
        val host = ai.xianhuang.agent.core.net.UrlHost.raw(uri)?.trimEnd('.')?.lowercase() ?: return false
        // 本机、局域网(含不带点的机器名)、字面 IP 一律不开
        if (ai.xianhuang.agent.core.net.LocalHosts.bypassesProxy(host) || host.startsWith("[") || host.all { it.isDigit() || it == '.' }) return false
        if (ai.xianhuang.agent.core.net.UrlHost.registrable(host) in PAY_SITES) return false
        return !ai.xianhuang.agent.core.action.RefusedRoutes.installLink(uri) && !ai.xianhuang.agent.core.action.RefusedRoutes.payLink(uri)
    }

    /** 收银台所在的站点:路径里看不出是付款(微信支付 H5 收银台 wx.tenpay.com/cgi-bin/mmpayweb-bin/…),按站点认。 */
    private val PAY_SITES = setOf("alipay.com", "tenpay.com", "95516.com", "unionpay.com")

    // 手机上一直提供:开关关着时只放行参考资料/page-rules 里带关键词空位的搜索链接(和闲晃业务登记的美团联盟链接),设置页仍要开关
    override fun available(ctx: ToolContext) = true

    /** F3/E B1:链接开到了前台为 done_verified;导航不进写操作账本。链接不在名单里、缺关键词是拒绝(refused)。 */
    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val r = open(a, ctx)
        if (r.content["ok"] != JsonPrimitive(true)) return r.markNotOk(setOf("invalid_link", "invalid_arguments"))
        return r.markVerified("screen_after", "前台 " + ((r.content["currentApp"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "?"))
    }

    override val ledgerFree = true

    /** 一次打开请求:链接(带空位时是模板)、打开它的 App、填空位的搜索词。[owners]:没写 App 而名单里这条链接是这几个 App 的。 */
    internal class Asked(val uri: String?, val pkg: String?, val keyword: String?, val owners: Set<String> = emptySet())

    /**
     * 写法不同、指的就是放行名单里那条链接的,换成名单里的写法(0.7.3.20;两天 21 次 invalid_link 里 18 次是这几种):
     * - 把搜索词直接填进了带空位的搜索链接(eleme://search?keyword=奶茶):就是那条模板加这个词。换回模板再查名单,开错过页的照样不开;
     * - 浏览器打开的普通网址留着 {keyword}、词另给:先填上,再按普通网页查;
     * - 链接里夹着空格:网址里空格只能写成 %20;
     * - 没写 App(抖音 `snssdk1128://search?keyword={keyword}`,12-25 真机两次):名单里这条链接是哪个 App 的就用哪个,不止一个的看装了哪个([owners])。
     * 名单里没有的链接(别的路径、多出来的参数)原样返回,照旧退回。
     */
    internal fun asked(uri: String?, pkg: String?, keyword: String?, allowed: Set<Pair<String, String?>>): Asked {
        if (uri == null || (uri to pkg) in allowed) return Asked(uri, pkg, keyword)
        val owners = if (pkg != null) emptySet() else (allowed + pageRuleTemplates).filter { it.first == uri }.map { it.second }
            .takeIf { null !in it }.orEmpty().filterNotNull().toSet()
        if (owners.isNotEmpty()) return Asked(uri, owners.singleOrNull(), keyword, owners)
        if (Link.KEYWORD in uri) {
            val page = !keyword.isNullOrEmpty() && pkg in ai.xianhuang.agent.core.agent.RunJudge.BROWSER_PACKAGES && WEB.containsMatchIn(uri)
            return if (page) Asked(Link("", uri, pkg).fill(keyword!!), pkg, null) else Asked(uri, pkg, keyword)
        }
        val hits = (allowed + pageRuleTemplates).mapNotNull { (t, p) ->
            if (Link.KEYWORD !in t || (pkg != null && p != null && pkg != p)) return@mapNotNull null
            val head = t.substringBefore(Link.KEYWORD); val tail = t.substringAfter(Link.KEYWORD)
            if (uri.length <= head.length + tail.length || !uri.startsWith(head) || !uri.endsWith(tail)) return@mapNotNull null
            val word = uri.substring(head.length, uri.length - tail.length)
            if (word.any { it in "&#?/" }) null else Triple(t, p, word)
        }.distinct()
        // 同一条模板给了几个 App 的,没写 App 时交给 [owners] 认
        hits.distinctBy { it.first to it.third }.singleOrNull()?.let { (t, _, word) ->
            val said = runCatching { java.net.URLDecoder.decode(word, "UTF-8") }.getOrDefault(word).trim()
            val apps = hits.map { it.second }
            if (said.isNotEmpty()) return Asked(t, if (pkg in apps) pkg else apps.singleOrNull(), said, if (pkg == null && null !in apps) apps.filterNotNull().toSet() else emptySet())
        }
        return Asked(uri.replace(" ", "%20"), pkg, keyword)
    }

    private suspend fun open(a: Args, ctx: ToolContext): ToolExecution {
        val action = a.str("action")?.trim()
        val given = asked(a.str("uri", max = 2000)?.trim(), a.str("package")?.trim(), a.str("keyword", max = 100)?.trim(), ctx.allowedLinks)
        val uri = given.uri
        val pkg = given.pkg ?: given.owners.takeIf { action == null && it.size > 1 }?.let { owners ->
            val installed = ctx.phone.screen.listApps().map { it.first }.filter(owners::contains).distinct()
            installed.singleOrNull() ?: return fail("invalid_link", Feedback.format("link_needs_package", "packages" to installed.ifEmpty { owners }.joinToString()))
        }
        LinkPolicy.check(action, uri, pkg)?.let { return fail("invalid_link", it) }
        if (!ctx.phone.deepLinks && action != null) return fail("invalid_link", Feedback["link_not_listed"])
        if ((uri to pkg) in ctx.deadLinks) return fail("invalid_link", Feedback["link_dead"])
        if (action == null && !isAllowedLink(uri, pkg, ctx.allowedLinks)) {
            val browser = pkg in ai.xianhuang.agent.core.agent.RunJudge.BROWSER_PACKAGES && uri?.let(WEB::containsMatchIn) == true
            return fail("invalid_link", Feedback[if (browser) "link_browser_refused" else "link_not_listed"])
        }
        val keyword = given.keyword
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
