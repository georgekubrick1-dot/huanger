package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ElementContext
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 多副屏比价子任务(只看不办)里的输入:只放行「往像搜索的框里打这次比价的商品词」。
 *
 * 0.6.14 Reno10(包 c5cf0643):京东、拼多多自绘的搜索页,输入框没有「搜索」字样(提示语是默认词、资源 ID 混淆),
 * 只认搜索字样时两边都打不进商品名,子任务一个价格都没读到。现在按「打的字」判:字就是这次的查询词
 * (同一份问题里的词,大小写、空格、标点、繁简不计),框本身又不是发消息、评论、地址、手机号、登录、支付一类,就放行;
 * 认不出落在哪个框上时,这一屏还要有搜索页的样子(搜索按钮、搜索历史、热搜)。别的字(手机号、地址、一句话)一律不打。
 */
internal object ComparisonInput {
    /** 放行为 null,否则是拦下的原因(进 look_only 的 matched)。 */
    fun typing(verb: Verb?, args: JsonObject, screen: ScreenSnapshot?, query: String?): String? {
        // 落在的元素:按编号、坐标找,没给时是有焦点的输入框;自绘页面里可能是标成不可编辑的一块,或者树里根本没有
        val aimed = screen?.let { field(verb, args, it) }
        if (aimed != null) {
            if (aimed.secret) return "password field"
            forbidden(aimed, screen)?.let { return it }
        }
        // 认不出落在哪个框上:这一屏是登录、付款或聊天的样子就不打
        if (aimed == null) screen?.let(::forbiddenScreen)?.let { return it }
        val field = aimed?.takeIf { it.editable }
        if (verb == Verb.ClearText) {
            // 清掉搜索框里上次的词(拼多多搜索页里留着之前的关键词):不对外、不改数据,框不是禁区就清
            return if (field != null || screen?.let(::searchScreen) == true) null else "no input field confirmed"
        }
        val text = (args["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (text.isBlank() || text.length > MAX_QUERY || DIGIT_RUN.containsMatchIn(text)) return "only the product query may be typed"
        // 框自己说明是搜索框(控件语义、提示语、同一行的搜索按钮):照旧放行
        if (field != null && searchLike(field, screen)) return null
        if (!matchesQuery(text, query)) return "only the product query may be typed"
        // 认不出是哪个输入框(自绘页面)时带回车要这一屏像搜索页;不带回车只是把商品词打进去,发不出去
        val enter = (args["pressEnter"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() == "true"
        if (field == null && enter && screen?.let(::searchScreen) != true) return "no search field confirmed"
        return null
    }

    /**
     * 点首页的搜索入口:京东首页顶上的搜索框是个显示默认词(「对开门冰箱」)的按钮,读屏树里常常没有它,
     * 模型按截图文字点坐标、写明点的是搜索框。只在比价子任务里、找不到点在哪个元素上时用。
     */
    fun searchEntry(args: JsonObject): Boolean {
        val said = listOf("target", "seen", "reason").mapNotNull { (args[it] as? JsonPrimitive)?.contentOrNull }
        return said.any { SEARCH_WORDS.containsMatchIn(Hant.fold(it)) }
    }

    /** 打的字都是这次查询里的词(或店铺类型一类的限定词),且至少有一个是查询里的。 */
    fun matchesQuery(text: String, query: String?): Boolean {
        val q = norm(query ?: return false)
        if (q.isEmpty()) return false
        val tokens = Hant.fold(text).lowercase().split(SPLIT).map(::norm).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return false
        // 整串连着写(「airpodspro2」)也算
        if (norm(text) in q) return true
        var hit = false
        for (t in tokens) {
            when {
                t in q -> if (t.length >= 2 || t.any(Char::isDigit) || t.any { it.code > 0x2E80 }) hit = true
                t in QUALIFIERS -> Unit
                else -> return false
            }
        }
        return hit
    }

    private fun field(verb: Verb?, args: JsonObject, s: ScreenSnapshot): UiElement? {
        fun str(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull
        str("ref")?.let { ref -> return s.elements.firstOrNull { it.ref == ref } }
        val x = str("x")?.toDoubleOrNull(); val y = str("y")?.toDoubleOrNull()
        if (x != null && y != null) {
            val under = s.elements.filter { e -> e.bounds.size == 4 && x >= e.bounds[0] && x <= e.bounds[2] && y >= e.bounds[1] && y <= e.bounds[3] }
            fun area(e: UiElement) = (e.bounds[2] - e.bounds[0]).toLong() * (e.bounds[3] - e.bounds[1])
            return under.filter { it.editable }.minByOrNull(::area) ?: under.filter { it.clickable }.minByOrNull(::area)
        }
        return ClassifiedRisk.target(verb, args, s)
    }

    /** 框自己的提示语、名字、资源 ID 或同一行的标签说它是发消息、评论、地址、手机号、登录、支付一类。 */
    private fun forbidden(e: UiElement, s: ScreenSnapshot?): String? {
        // 框里已有的字(不是提示语)是打进去的内容,不拿来判框是做什么的
        val own = Hant.fold(listOfNotNull(e.name.takeIf { e.hint }, e.placeholder, e.resourceId).joinToString(" "))
        FORBIDDEN_FIELD.find(own)?.let { return "not a search field (${it.value})" }
        if (s != null) for (o in ElementContext.row(e, s)) {
            if (o.editable) continue
            val n = Hant.fold(o.name).filterNot(Char::isWhitespace).lowercase()
            if (o.clickable && SEND_BUTTON.matches(n)) return "not a search field (${o.name.trim()})"
            if (o.name.length <= LABEL_MAX) FORBIDDEN_FIELD.find(Hant.fold(o.name))?.let { return "not a search field (${it.value})" }
        }
        return null
    }

    /** 整屏是登录、付款(有密码框)或聊天(有发送按钮)的样子:这一屏上什么都不打。 */
    private fun forbiddenScreen(s: ScreenSnapshot): String? {
        if (s.elements.any { it.secret }) return "password field on screen"
        s.elements.firstOrNull { it.clickable && !it.editable && SEND_BUTTON.matches(Hant.fold(it.name).filterNot(Char::isWhitespace).lowercase()) }
            ?.let { return "not a search field (${it.name.trim()})" }
        return null
    }

    private fun searchLike(e: UiElement, s: ScreenSnapshot?): Boolean =
        e.searchField || "search" in e.role.lowercase() ||
            SEARCH_WORDS.containsMatchIn(Hant.fold(listOfNotNull(e.placeholder, e.resourceId, e.name.takeIf { e.hint }).joinToString(" "))) ||
            (s != null && ElementContext.row(e, s).any { it.clickable && !it.editable && SEARCH_BUTTON.matches(Hant.fold(it.name).filterNot(Char::isWhitespace).lowercase()) })

    /** 这一屏像搜索页:有搜索框、搜索按钮、搜索历史、热搜一类。 */
    fun searchScreen(s: ScreenSnapshot): Boolean = s.elements.any { e ->
        (e.editable && searchLike(e, s)) ||
            SEARCH_BUTTON.matches(Hant.fold(e.name).filterNot(Char::isWhitespace).lowercase()) && e.clickable ||
            SEARCH_PAGE.containsMatchIn(Hant.fold(e.name))
    }

    private fun norm(s: String): String = Hant.fold(s).lowercase().filter { it.isLetterOrDigit() }

    private const val MAX_QUERY = 60
    private const val LABEL_MAX = 12
    /** 七位以上连着的数字:手机号、验证码、卡号,不是商品词。 */
    private val DIGIT_RUN = Regex("\\d{7,}")
    private val SPLIT = Regex("[\\s\\p{P}\\p{S}]+")
    private val SEARCH_WORDS = Regex("搜索|搜寻|查找|搜一搜|搜一下|(?i)search|query")
    private val SEARCH_BUTTON = Regex("搜索|搜寻|搜一下|search")
    private val SEARCH_PAGE = Regex("搜索历史|历史搜索|最近搜索|热搜|猜你想搜|大家都在搜|搜索发现|热门搜索")
    private val SEND_BUTTON = Regex("发送|send|发布|发表|post")
    private val FORBIDDEN_FIELD = Regex(
        "消息|聊天|私信|说点什么|说两句|评论|评价|回复|留言|弹幕|晒单|地址|收货|门牌|所在地区|手机号|电话号|联系电话|联系人|验证码|密码|账号|用户名|登录|姓名|身份证|邮箱|银行卡|支付|付款|金额|备注|" +
            "(?i)chat|message|comment|reply|address|phone|mobile|password|login|email|verif|captcha|payment")
    /** 只加在商品词后面、不带个人信息的限定词。 */
    private val QUALIFIERS = setOf("官方", "自营", "旗舰店", "官方旗舰店", "正品", "国行", "原装", "新款", "全新", "同款", "价格", "到手价", "百亿补贴", "补贴")
}
