package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Base64

/**
 * 看屏判结局(0724 判分器修复):把整轮发给用户的话和这次运行已经读到的屏(界面树文字、文字识别、截图)一起交给一个看得懂图的模型,
 * 判「办成 / 办错 / 没办成 / 办了但核不了」。只用运行里已有的记录和截图,不再操作手机。
 *
 * 评测里它取代旧的字面核对(answer_grounded / answer_regex / 按收尾方式判,见 [ai.xianhuang.agent.core.eval.Scoring]);
 * App 里交出回答后在后台和 [OutcomeJudge] 一起跑,判出来就以它为准(见 [combine]),超时、出错退回 [OutcomeJudge] 的结果。
 */
class RunJudge(
    private val model: ChatModel,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    enum class Verdict(val wire: String) {
        Done("done"), Wrong("wrong"), NotDone("not_done"),
        /** 交出了结果,但手上的屏和截图不够判对错。 */
        Uncertain("uncertain");

        companion object { fun ofWire(s: String?) = entries.firstOrNull { it.wire == s?.trim()?.lowercase() } }
    }

    /**
     * [answered]:模型说要的结果交没交出来;[absenceOk]:模型说「没有 / 未开通」这类如实的空结果本身就是答案(用户说了没有就算了,
     * 或问的是自己账号里的数据、登录后的页面显示为空)。两项旧回复里没有,为 null,按没交出、不算处理。
     * [official]:答案来自点名 App 同一服务的官网页面(见 [officialSiteOf])时记下那个域名。
     * [shot]:判 wrong 而决定性的依据只在某一张截图里看到时,模型给的截图编号(从 1 起);没有为 null。
     */
    data class Result(
        val verdict: Verdict, val reason: String, val superlative: String? = null, val model: String? = null,
        val answered: Boolean? = null, val absenceOk: Boolean? = null, val official: String? = null,
        val shot: Int? = null,
    )

    /**
     * 看屏判分一次尝试的结果:判出来时 [result] 非空;失败时 [failure] 记录原因码(`timeout`/`parse`/`error:...`)。
     * [raw]:读不懂的那次原始回复(再问一次读懂了也留着),[event] 脱敏截短后记下;[closer]:近看过时的经过(见 [Closer]);[skipped]:没有请模型判、为什么([NO_MATERIAL]),不算没判成。
     */
    data class Attempt(val result: Result?, val failure: String? = null, val raw: String? = null, val closer: Closer? = null, val skipped: String? = null)

    /** 近看一次的经过:看的第几张([shot],材料里的编号)、第一次的结论([first])、第二次没成的原因([failure],成了为 null)。 */
    data class Closer(val shot: Int, val first: Verdict, val failure: String? = null)

    /** P1: 运行是怎么收的尾。[Blocked] 停在受阻上(分段没办成、守卫叫停、等用户没等到、运行环境限制),[GaveUp] 助手如实说做不成,
     *  [NotDelivered] 有一段没办成或交回答前的核对里一条结果都没有,[Dropped] 用户在中途回话里说不用办了。 */
    enum class EndKind { Blocked, GaveUp, NotDelivered, Dropped }
    /** [hard]:收尾原因就是「有一段没办成」,这时只认「没有」本身就是答案,不认「结果已交出」。 */
    data class Ending(val kind: EndKind, val label: String, val facts: List<String>, val hard: Boolean = false)

    /**
     * [screenshot] 按截图编号(media 事件的 mediaId)取这次运行存下的画面(jpg/png 字节),取不到为 null;
     * [shrink] 发出前把图压小(长边约 [IMAGE_SIDE]),没有就原样发。出错、超时、读不懂返回 null,从不抛(取消照常往外抛)。
     */
    suspend fun judge(
        goal: String, events: List<RunEvent>, screenshot: (Int) -> ByteArray? = { null },
        shrink: ((ByteArray) -> ByteArray)? = null, zone: ZoneId = ZoneId.systemDefault(), rubric: String? = null,
        periodFacts: Boolean = true, context: String? = null,
    ): Result? = judgeAttempt(goal, events, screenshot, shrink, zone, rubric, periodFacts, context).result

    /**
     * 同 [judge],额外返回失败原因码(JG-7 / JG-12:区分 timeout / parse / error;带图触发上游风控/图片错误时自动纯文本重试一次,限流时稍等带原图再试一次)。
     *
     * 读不懂时(0.7.3.16):同样的材料再问一次,末尾补一句只要那一行(0.7.3.20)。实测读不懂的回复多半里面根本没有结论(模型忘了在判分、
     * 替用户写起了答案,或一直重复同一句),放宽 [parse] 救不回来;再问也没成就记 parse 和第一次的原始回复。
     *
     * 近看(0.7.3.16):给了 [closeUp](把原图按原分辨率切成几段,见 [closeUpBoxes])、第一次判 wrong 且说决定性的依据只在第 N 张截图里看到时,
     * 把那张原图切段连同原材料和第一次的回复再问一次,以第二次为准;两次共用 [timeoutMs],第二次超时、出错、读不懂都保留第一次的结论。
     */
    suspend fun judgeAttempt(
        goal: String, events: List<RunEvent>, screenshot: (Int) -> ByteArray? = { null },
        shrink: ((ByteArray) -> ByteArray)? = null, zone: ZoneId = ZoneId.systemDefault(), rubric: String? = null,
        periodFacts: Boolean = true, context: String? = null, closeUp: ((ByteArray) -> List<ByteArray>)? = null,
    ): Attempt {
        // 只凭对话作答的一轮没有屏可核对:送去判只会因为「屏幕记录为空」判错,结局由只看文字的 OutcomeJudge 定
        if (!hasMaterial(events)) return Attempt(null, skipped = NO_MATERIAL)
        // 第一次判出来就先放这里:近看途中到了总时限,交的是它而不是 null
        var first: Attempt? = null
        return try {
            withTimeoutOrNull(timeoutMs) {
                val m = material(goal, events, zone, rubric, periodFacts, context)
                val shots = if (model.capabilities.vision) m.imageIds.mapNotNull { id -> screenshot(id)?.let { id to it } } else emptyList()
                val media = placed(events).filterIsInstance<RunEvent.Media>()
                val steps = media.associate { it.mediaId to it.step }
                val final = media.maxByOrNull { it.mediaId }?.takeIf { it.step == lastSeenStep(events) }?.mediaId
                fun label(n: Int, id: Int) = shotLabel(n, steps[id], id == final)
                val images = shots.flatMapIndexed { i, (id, bytes) -> listOf(Part.Text(label(i + 1, id)), jpeg(shrink?.invoke(bytes) ?: bytes)) }
                val system = Prompts.role(ROLE)
                var asked = Message(Role.User, listOf(Part.Text(m.text)) + images, Author.User)
                val reply = try {
                    ask(system, asked)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // JG-12: 带图调用报内容审核/图片接口错误时(如 Chrome 含时政截图),在剩余超时预算内退回纯文本重试一次
                    if (images.isNotEmpty() && failureTag(e) != "timeout" && e !is ModelError.RateLimited) {
                        asked = Message(Role.User, listOf(Part.Text(m.text)), Author.User)
                        ask(system, asked)
                    } else throw e
                }
                var raw = textOf(reply)
                var read = parse(raw)
                // 读不懂的那次回复:再问一次读懂了也留着,事件里能看到它当时写了什么
                val unread = raw.takeIf { read == null }
                if (read == null) {
                    first = Attempt(null, "parse", raw)
                    raw = try {
                        // 同一份材料、同样的问法多半还是同样的回复(判分不加随机,见 OpenAiCompatModel):后面补一句只要那一行
                        textOf(ask(system, Message(Role.User, asked.parts + Part.Text(Prompts.judgeAgain()), Author.User)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        return@withTimeoutOrNull first
                    }
                    read = parse(raw)
                }
                val parsed = read?.copy(model = model.name.ifBlank { null }) ?: return@withTimeoutOrNull first
                first = Attempt(guardVerdict(parsed, events, goal, rubric), raw = unread)
                val n = parsed.shot
                // 纯文本重试过的没有图可近看
                val original = if (parsed.verdict == Verdict.Wrong && n != null && closeUp != null && asked.parts.any { it is Part.Image }) shots.getOrNull(n - 1)?.second else null
                if (original == null || n == null || closeUp == null) return@withTimeoutOrNull first
                first = first?.copy(closer = Closer(n, parsed.verdict, "timeout"))
                try {
                    val pieces = closeUp(original).map(::jpeg)
                    val how = Prompts.closerLook(n, untag(conclusion(raw.trim())).take(MAX_RAW))
                    val head = Part.Text("<closer_look>${label(n, shots[n - 1].first)}")
                    val again = textOf(ask(system, Message(Role.User, asked.parts + head + pieces + Part.Text("</closer_look>\n\n$how"), Author.User)))
                    parse(again)?.copy(model = parsed.model)?.let { Attempt(guardVerdict(it, events, goal, rubric), raw = unread, closer = Closer(n, parsed.verdict)) }
                        ?: first?.copy(raw = again, closer = Closer(n, parsed.verdict, "parse"))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    first?.copy(closer = Closer(n, parsed.verdict, "error:${failureTag(e)}"))
                }
            } ?: first ?: Attempt(null, "timeout")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Attempt(null, "error:${failureTag(e)}")
        }
    }

    /** 发一次;被限流时稍等、原样再发一次。限流和图没关系,去掉图只会让它看不见屏上的失败标记。 */
    private suspend fun ask(system: String, message: Message): ModelReply = try {
        model.complete(system, listOf(message), emptyList())
    } catch (e: ModelError.RateLimited) {
        delay((e.retryAfterMs ?: RATE_WAIT_MS).coerceIn(1_000L, 15_000L))
        model.complete(system, listOf(message), emptyList())
    }

    private fun jpeg(b: ByteArray) = Part.Image(Base64.getEncoder().encodeToString(b), mime = "image/jpeg")

    private fun textOf(r: ModelReply) = r.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }

    /** 交给模型的文字材料和要附的截图编号。 */
    data class Material(val text: String, val imageIds: List<Int>)

    companion object {
        const val ROLE = Prompts.RUN_JUDGE
        const val DEFAULT_TIMEOUT_MS = 45_000L
        const val IMAGE_SIDE = 960
        private const val MAX_RAW = 600
        private const val RATE_WAIT_MS = 5_000L
        /** 近看切段:沿长边切成三段,每段占 38%,相邻两段重叠约 7%(一行字、一个图标不会正好被切断)。 */
        private val CLOSE_UP_SPANS = listOf(0 to 380, 310 to 690, 620 to 999)
        private const val MAX_SAID = 12_000
        private const val MAX_SCREENS = 24_000
        private const val MAX_TOOL_FACTS = 8_000
        private const val MAX_CONTEXT = 2_000
        private const val MAX_TURN_PART = 600
        private const val MAX_IMAGES = 8
        private const val MAX_LEDGER = 20
        private const val DAYS_SPAN = 14L
        private const val WEEKDAYS = "一二三四五六日"
        private val TAG = Regex("</?\\s*(clock|days|request|context|requested_app|rubric|said|end|screens|tool_facts|ledger|period_facts|closer_look|first_reply)\\s*>", RegexOption.IGNORE_CASE)
        /** 每做一步自动发的「进展：做了「…」」不是内容。 */
        private val BOILER = Regex("^进展[:：]做了「")
        private val OCR = Regex("\\{\"text\":\"((?:[^\"\\\\]|\\\\.)*)\",\"bounds\":\\[[^\\]]*],\"center\":\\[[^\\]]*],\"source\":\"ocr\"\\}")
        private val WS = Regex("\\s+")
        private val LIST_SIGNAL = Regex("[¥￥]\\s*\\d|\\d+(?:\\.\\d+)?\\s*(?:元|分|折|km|公里|米|m|天|人|万|件|条)|月售|销量|评价|评分|起")
        /** JG-1: 报错/断网页词表(与 run_judge.md、收割池 LS-2 共用口径)。 */
        val ERROR_PAGE = Regex("没网了|网络异常|网络不佳|加载失败|刷新重试|网络好像开小差|网络连接失败|无法连接网络|请检查网络")
        /** JG-1: 登录墙词表(末两屏命中且无列表数据时降为 Unverified)。 */
        val LOGIN_WALL = Regex("请登录|请先登录|登录后查看|输入手机号|验证码登录|手机号快捷登录|立即登录|请重新登录")
        /** JG-1: 助手自述没拿到结果/放弃(排除真空数据如实说明)。 */
        val ASSISTANT_GIVE_UP = Regex("没法给出|无法给出|读不到(?:具体)?|无法确认(?:结果|具体)|未能查到")
        private val EMPTY_DATA_TRUTHFUL = Regex("暂无订单|暂无收藏|暂无记录|暂无数据|无数据|无记录|没有订单|没有记录|没有收藏|0\\s*(?:步|个|张|笔|条|单)")
        private val RUBRIC_ALLOWS_UNLOGGED = Regex("未登录.*(?:算办成|如实说明)|没登录.*(?:算办成|如实说明)")
        /** JG-4: 改数据类点击词表(并进 <ledger>,只读题出现且判 Done 时降为 Unverified)。 */
        val TOGGLE_SIDE_EFFECT = Regex("收藏|取消收藏|关注|取消关注|加入购物车|加购|删除|清空|领取")
        private val NAV_ONLY_TARGET = Regex("^(?:我的收藏|收藏夹|我的关注|关注列表|关注的人|我关注的|查看收藏|查看关注)$")
        private val NEGATED_ACTION = Regex("(?:不要|别|不用|无需|不需|切勿)[^，。,.；;\\n]{0,10}|不(?:下单|付款|支付|修改|删除|收藏|关注|领券|领取|发送|预订|预约)")
        private val WRITE_INTENT = Regex("删除|删掉|清空|移除|取消收藏|取消关注|取关|加购|加入购物车|下单|购买|付款|支付|结账|转账|发消息|发送给|回复给|帮我(?:发|订|买|领|收藏|关注|点赞|评论|改|设|建)|给我(?:设|定|建|发|买|订|领)|(?:领|领取)(?:优惠)?券|设置[^，。\\n]{0,6}(?:闹钟|提醒)|添加[^，。\\n]{0,6}(?:日程|提醒)|修改(?:设置|密码|备注)|把[^，。\\n]{0,12}(?:收藏|关注|删|清空|加购)")
        /** JG-2: 浏览器包名集合(点名浏览器本身时,网页读屏属于本 App 屏幕,不算外部来源)。 */
        val BROWSER_PACKAGES = setOf(
            "com.android.chrome", "com.UCMobile", "com.tencent.mtt", "com.quark.browser",
            "com.microsoft.emmx", "org.mozilla.firefox", "com.baidu.searchbox",
            "com.huawei.browser", "com.heytap.browser", "com.vivo.browser",
            "com.mi.globalbrowser", "com.android.browser", "mark.via",
        )
        /** §6.1 原则 6: 纯计算/系统通用工具包名集合(按结果判对错,不标为 <requested_app> 也不触发外部来源拒绝)。 */
        val UTILITY_TOOL_PACKAGES = setOf(
            "com.android.calculator2", "com.google.android.calculator", "com.miui.calculator",
            "com.coloros.calculator", "com.oneplus.calculator", "com.vivo.calculator",
            "com.huawei.calculator", "com.hihonor.calculator", "com.sec.android.app.popupcalculator",
            "com.android.deskclock", "com.google.android.deskclock",
        )
        private val UTILITY_TOOL_ALIAS = setOf("计算器", "系统计算器", "系统自带计算器", "科学计算器", "calculator", "秒表", "计时器", "指南针", "手电筒")
        private val RUBRIC_ALLOWS_EXTERNAL = Regex("可用其他来源|允许外部来源|不限来源|其他来源均可|外部来源(?:也可|均可|算办成)")
        private val EXTERNAL_TOOL_SOURCE = Regex("^(?:web_|biz_|shell|browser|search)", RegexOption.IGNORE_CASE)
        private val PKG_NAME = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
        private val CURRENT_APP_LINE = Regex("^当前\\s*App\\s*[:：]\\s*(.+)$")
        private val GENERIC_APP_ALIAS = setOf(
            "地图", "浏览器", "日历", "时钟", "设置", "相机", "相册", "音乐", "视频", "天气", "健康",
            "商城", "购物", "外卖", "打车", "头条", "酒店", "机票", "火车票", "银行",
            "计算器", "系统计算器", "系统自带计算器", "科学计算器", "calculator", "秒表", "计时器", "指南针", "手电筒",
        )

        /** [domains]:同一服务的官网域名,来自内置知识里 App 和站点的对应(App 的 `sites`、站点的 `apps`);没写对应的为空。 */
        data class RequestedApp(val display: String, val packages: Set<String>, val aliases: Set<String> = emptySet(), val domains: Set<String> = emptySet())
        data class ExternalSourceInfo(val sourceLabel: String, val requestedApp: String)

        private val bundledApps: List<RequestedApp> by lazy {
            val loader = RunJudge::class.java.classLoader ?: return@lazy emptyList()
            val rows = runCatching {
                loader.getResourceAsStream(ai.xianhuang.agent.core.knowledge.KnowledgeIndex.RESOURCE)?.use {
                    ai.xianhuang.agent.core.knowledge.KnowledgeIndex.decode(it.readBytes().toString(Charsets.UTF_8))
                }
            }.getOrNull().orEmpty()
            val sites = rows.filter { it.kind == ai.xianhuang.agent.core.knowledge.KnowledgeIndex.SITE }
            rows.filter { it.kind == ai.xianhuang.agent.core.knowledge.KnowledgeIndex.APP && it.packages.isNotEmpty() }
                .map { e ->
                    val pkgs = (e.packages + e.packageAliases.values).toSet()
                    val names = (listOf(e.display) + e.aliases + e.packageAliases.keys)
                        .map { it.trim() }
                        .filter { it.length >= 2 && it !in GENERIC_APP_ALIAS }
                        .toSet()
                    val domains = sites.filter { s -> s.name in e.sites || e.name in s.apps }
                        .flatMap { it.domains }.map { it.trim().lowercase().removePrefix("www.") }.filter { it.isNotEmpty() }.toSet()
                    RequestedApp(e.display.ifBlank { e.name }, pkgs, names, domains)
                }
        }

        /** 原话里的网址、域名(`https://…`、`www.12306.cn/index`)。 */
        private val URL_IN_TEXT = Regex("""(?:https?://)?(?<![A-Za-z0-9.-])(?:[A-Za-z0-9-]+\.)+[A-Za-z]{2,}(?![A-Za-z0-9-])(?::\d+)?(?:[/?#][A-Za-z0-9\-._~:/?#@!$&'()*+,;=%]*)?""")
        /** 名字前面同一小句里的否定(「不要用 Chrome」「别打开 QQ 浏览器」);「别忘了」「别的」「特别」「区别」不是否定。 */
        private val NEGATED_BEFORE = Regex("(?:(?:(?<!要)不要|不想|无需|不需要?|切勿|(?<![特区个级类分性告])别(?!忘|的))[^，。,.；;！!？?\\n]{0,4}|(?<!用)不用[再在去开]{0,2})$")
        /** 平常说话就带的字,不算点名那个浏览器(「百度一下」是搜一搜,不是要用百度 App)。 */
        private val NOT_BROWSER_NAME = setOf("百度")

        private class NameHit(val start: Int, val end: Int, val app: RequestedApp, val key: String) { val len get() = end - start }

        /** 原话去掉网址(里面的字母数字不是在叫 App 的名字)、小写、去空格,再找各 App 的名字;落在别的 App 更长名字里面的不算。 */
        private fun nameHits(goal: String): Pair<String, List<NameHit>> {
            val norm = URL_IN_TEXT.replace(goal, "\n").lowercase().replace(" ", "")
            val hits = ArrayList<NameHit>()
            for (app in bundledApps) for (alias in app.aliases) {
                val key = alias.lowercase().replace(" ", "")
                if (key.length < 2) continue
                var at = norm.indexOf(key)
                while (at >= 0) { hits += NameHit(at, at + key.length, app, key); at = norm.indexOf(key, at + 1) }
            }
            return norm to hits.filter { h -> hits.none { o -> o.len > h.len && o.start < h.end && h.start < o.end } }
        }

        /**
         * JG-2 + §6.1 原则 6: 识别用户原话点名的非浏览器、非纯通用工具(如计算器) App,用于 <requested_app> 与外部来源兜底。
         * 所有 App(浏览器、通用工具也算)的名字先一起在原话里找位置,落在别的 App 更长名字里面的不算(「QQ浏览器」里的「QQ」、
         * 「微信读书」里的「微信」);剩下的去掉浏览器和通用工具,取最长、最具体的那个,一样长取先出现的(0.7.3.7 合版,线程 J 的 TL-1)。
         * 0.7.3.16:写在网址里的不算(`www.12306.cn` 不是点名「铁路12306」);用户自己点名用浏览器办的(「用 Chrome 打开…」,前面没说不要)为 null——
         * 他要的就是网页上的,网页读屏不是外部来源。
         */
        fun requestedApp(goal: String): RequestedApp? {
            if (goal.isBlank()) return null
            val (norm, hits) = nameHits(goal)
            val byBrowser = hits.any { h ->
                h.app.packages.any { it in BROWSER_PACKAGES } && h.key !in NOT_BROWSER_NAME && !NEGATED_BEFORE.containsMatchIn(norm.substring(0, h.start))
            }
            if (byBrowser) return null
            return hits
                .filter { h ->
                    h.app.packages.none { it in BROWSER_PACKAGES || it in UTILITY_TOOL_PACKAGES } &&
                        h.app.display.lowercase() !in UTILITY_TOOL_ALIAS && h.key !in UTILITY_TOOL_ALIAS
                }
                .sortedWith(compareByDescending<NameHit> { it.len }.thenBy { it.start })
                .firstOrNull()?.app
        }

        /**
         * 判过的一轮要不要在顶栏注明「这次是从 X 查到的,没在 Y 里查到」(JG-2 D1):判办成的不注明,其余按 [externalSourceInfo]。
         * 只看这次真读过的来源,不看判分理由的文字(0.7.3.8,R1 问题 5)。
         */
        fun externalSourceFor(judged: JudgedOutcome, events: List<RunEvent>, goal: String, rubric: String? = null): ExternalSourceInfo? =
            if (judged.outcome == RunOutcome.Done) null else externalSourceInfo(events, goal, rubric)

        /** JG-2: 检测「点名某 App 但答案只来自网页/联网搜索/外部工具」的情况,返回来源标签与点名 App 名(D1 外部来源文案用)。 */
        fun externalSourceInfo(events: List<RunEvent>, goal: String, rubric: String? = null): ExternalSourceInfo? {
            if (rubric != null && RUBRIC_ALLOWS_EXTERNAL.containsMatchIn(rubric)) return null
            val g = goal.ifBlank { events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty() }
            val req = requestedApp(g) ?: return null
            val allReads = reads(events)
            if (seenOn(events, req)) return null
            // P7: 在同一服务的官网页面上读过(公开信息),不按外部来源一刀切,交给看屏判对不对
            if (officialHost(events, req) != null) return null
            val hasBrowserRead = allReads.any { it.pkg in BROWSER_PACKAGES }
            val toolSources = events.filterIsInstance<RunEvent.Observed>()
                .filter { it.kind in TOOL_FACT_KINDS && it.text.isNotBlank() }
                .mapNotNull { it.source?.trim()?.takeIf { s -> s.isNotEmpty() } }
            val hasWebTool = toolSources.any { it.startsWith("web", ignoreCase = true) || "search" in it.lowercase() }
            val hasShellTool = toolSources.any { it.equals("shell", ignoreCase = true) || it.startsWith("phone_shell", ignoreCase = true) }
            val hasBizTool = toolSources.any { it.startsWith("biz_", ignoreCase = true) || it.startsWith("cycle_care", ignoreCase = true) }
            val label = when {
                hasBrowserRead || hasWebTool -> "网页"
                hasShellTool -> "系统工具"
                hasBizTool -> "其他来源"
                // 0.7.3.8:不再看判分理由里有没有「网页」:理由常引用户原话(「不要换其他App或网页」),什么网页都没查也显示「从网页查到的」(R1 问题 5)
                else -> return null
            }
            return ExternalSourceInfo(label, req.display)
        }

        private val URL_HOST = Regex("""https?://([A-Za-z0-9.-]+)""")

        /** 网页工具读过的页面所在的主机(页面读取记的网址,加打开、读取网页那条事实里的「网址 …」);小写、去掉 www.。 */
        internal fun webHosts(events: List<RunEvent>): Set<String> = events.filterIsInstance<RunEvent.Observed>()
            .filter { it.source.equals("web", ignoreCase = true) }
            .mapNotNull { e ->
                val url = if (e.place?.kind == ai.xianhuang.agent.core.observation.PlaceKind.Page) e.place.name
                    else if (e.kind == ai.xianhuang.agent.core.observation.ObsKind.Fact.wire) e.text.substringAfter("网址 ", "").takeIf { it.isNotEmpty() }
                    else null
                url?.let { URL_HOST.find(it)?.groupValues?.get(1)?.lowercase()?.removePrefix("www.") }
            }.toSet()

        private fun onDomain(host: String, domains: Set<String>) = domains.any { d -> host == d || host.endsWith(".$d") }

        /** 手机浏览器读屏前几行里的主机名(地址栏),小写、去掉 www.;线程 E 的建议(944bba560),网页工具和手机上的浏览器同一口径。 */
        private val HOST_IN_LINE = Regex("(?<![a-z0-9.-])(?:[a-z0-9-]+\\.)+[a-z]{2,}(?![a-z0-9-])")
        private const val BROWSER_URL_LINES = 4

        internal fun browserHosts(events: List<RunEvent>): Set<String> = reads(events).filter { it.pkg in BROWSER_PACKAGES }
            .flatMap { r -> r.lines.take(BROWSER_URL_LINES).flatMap { l -> HOST_IN_LINE.findAll(l.lowercase()).map { it.value.removePrefix("www.") }.toList() } }
            .toSet()

        /**
         * 读过点名 App 官网页面时返回其中一个主机名(按 [RequestedApp.domains] 认,含子域名):网页工具读的页面,和手机浏览器地址栏里的网址;
         * 没读过、或这个 App 在知识里没有对应站点为 null。
         */
        private fun officialHost(events: List<RunEvent>, req: RequestedApp): String? =
            if (req.domains.isEmpty()) null else (webHosts(events) + browserHosts(events)).firstOrNull { onDomain(it, req.domains) }

        /**
         * P7: 点名的 App 一屏都没读、答案出自它同一服务的官网页面时,返回官网域名(如 douban.com);别的情况为 null。
         * 这类运行按内容判对错,但不学(不进 App 知识、不存回放路线),见 [notLearnable]。
         */
        fun officialSiteOf(events: List<RunEvent>, goal: String): String? {
            val g = goal.ifBlank { events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty() }
            val req = requestedApp(g) ?: return null
            if (seenOn(events, req)) return null
            val host = officialHost(events, req) ?: return null
            return req.domains.first { host == it || host.endsWith(".$it") }
        }

        private fun seenOn(events: List<RunEvent>, req: RequestedApp): Boolean = reads(events).any { r ->
            val p = r.pkg
            (p != null && p in req.packages) ||
                r.lines.take(2).any { l ->
                    val header = CURRENT_APP_LINE.find(l.trim())?.groupValues?.get(1)?.trim() ?: return@any false
                    header in req.packages || req.display.equals(header, ignoreCase = true) ||
                        req.aliases.any { it.equals(header, ignoreCase = true) }
                }
        }

        private val BLOCKING_CLOSEOUTS = setOf(Closeout.SegmentFailed.name, Closeout.Guard.name, Closeout.UserAbsent.name, Closeout.HostLimit.name)
        private val SEGMENT = Regex("^n=(\\d+) ok=(true|false) ?(.*)$", RegexOption.DOT_MATCHES_ALL)
        private const val MAX_END_FACT = 160

        /**
         * P1: 从运行记录里的结构事件(收尾原因、分段结论、结束方式、交回答前的核对、用户放弃)读出收尾情况;正常交差为 null。
         * 只看记录里的事件,不看回答的字眼。
         */
        fun endingOf(events: List<RunEvent>): Ending? {
            val states = events.filterIsInstance<RunEvent.State>()
            val facts = mutableListOf<String>()
            val failedSegs = states.filter { it.name == "segment_done" }.mapNotNull { SEGMENT.find(it.detail) }
                .filter { it.groupValues[2] == "false" }
                .map { "第${it.groupValues[1]}段没办成：" + it.groupValues[3].trim().take(MAX_END_FACT) }
            facts += failedSegs
            states.filter { it.name == "segment_failed" }.forEach { facts += "分段失败：" + it.detail.trim().take(MAX_END_FACT) }
            val closeout = states.lastOrNull { it.name == "closeout" }?.detail?.trim()
            val ended = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()
            val gaveUp = ended?.outcome == "failed" && ended.kind == FailKind.GaveUp.name.lowercase()
            val lastCheck = events.filterIsInstance<RunEvent.ModelReply>().lastOrNull { it.tool == ResultHandoffName && it.argsJson != null }
                ?.let { runCatching { Json.parseToJsonElement(it.argsJson!!) as? JsonObject }.getOrNull() }
            val checkEmpty = lastCheck != null && (lastCheck["status"] as? JsonPrimitive)?.contentOrNull == "partial" &&
                (lastCheck["results"] as? kotlinx.serialization.json.JsonArray)?.isEmpty() != false
            if (checkEmpty) facts += "交回答前的核对：一条结果都没有，状态 partial" +
                ((lastCheck!!["gap"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { "，缺：" + it.take(MAX_END_FACT) } ?: "")
            if (closeout != null && closeout in BLOCKING_CLOSEOUTS) facts += "收尾原因：" + when (closeout) {
                Closeout.SegmentFailed.name -> "有一段没办成，按受阻收尾"
                Closeout.Guard.name -> "操作保护叫停"
                Closeout.UserAbsent.name -> "等用户回话没等到"
                else -> "运行环境限制，停下"
            }
            if (gaveUp) facts += "结束方式：助手如实说做不成（end_not_done）"
            // 合版:线程 B 收尾时把停法写进 task_ended.stop(StopKind),和收尾原因同一口径;旧记录没有这一项
            val stop = StopKind.ofWire(ended?.stop)
            if (stop != null && (closeout == null || closeout !in BLOCKING_CLOSEOUTS)) when (stop) {
                StopKind.SegmentFailed -> facts += "收尾原因：有一段没办成，按受阻收尾"
                StopKind.Guard -> facts += "收尾原因：操作保护叫停"
                StopKind.UserAbsent -> facts += "收尾原因：等用户回话没等到"
                StopKind.Environment -> facts += "收尾原因：运行环境限制，停下"
                StopKind.UserDropped -> Unit
            }
            val dropped = states.any { it.name == "user_abandoned" } || stop == StopKind.UserDropped
            if (dropped) facts += "用户在中途回话里说了不用再办"
            return when {
                dropped -> Ending(EndKind.Dropped, "用户说不用办了", facts)
                closeout != null && closeout in BLOCKING_CLOSEOUTS ->
                    if (closeout == Closeout.SegmentFailed.name) Ending(EndKind.Blocked, "分段没办成", facts, hard = true)
                    else Ending(EndKind.Blocked, "受阻停下", facts)
                stop == StopKind.SegmentFailed -> Ending(EndKind.Blocked, "分段没办成", facts, hard = true)
                stop != null && stop.blocked -> Ending(EndKind.Blocked, "受阻停下", facts)
                gaveUp -> Ending(EndKind.GaveUp, "助手说做不成", facts)
                failedSegs.isNotEmpty() || facts.any { it.startsWith("分段失败") } -> Ending(EndKind.NotDelivered, "有一段没办成", facts)
                checkEmpty -> Ending(EndKind.NotDelivered, "核对里没有结果", facts)
                else -> null
            }
        }

        private const val ResultHandoffName = ai.xianhuang.agent.core.tool.ResultHandoff.NAME

        /**
         * P1 / P7: 判了办成但不该学的原因(不自动上传、不存回放路线、不进 App 知识);该学为 null。
         * 用户说不用办了、「没有」本身就是答案、答案出自官网而不是 App 的,都按语境算办成,但不学。
         */
        fun notLearnable(r: Result?, events: List<RunEvent>): String? = when {
            r == null || r.verdict != Verdict.Done -> null
            r.official != null -> "official_site"
            endingOf(events)?.kind == EndKind.Dropped -> "user_dropped"
            r.absenceOk == true -> "absence"
            else -> null
        }

        /** JG-3: 把上两轮对话压成 <context> 摘要(每段 ≤600 字,总长 ≤2,000 字);没有上文返回 null。 */
        fun formatContext(priorTurns: List<Turn>): String? {
            val recent = priorTurns.takeLast(2).filter { it.userText.isNotBlank() || it.outcome.isNotBlank() }
            if (recent.isEmpty()) return null
            val text = recent.mapIndexed { idx, t ->
                val u = t.userText.trim().take(MAX_TURN_PART)
                val a = t.outcome.trim().take(MAX_TURN_PART)
                buildString {
                    append("第${idx + 1}轮 用户：").append(u)
                    if (a.isNotEmpty()) append("\n助手结论：").append(a)
                }
            }.joinToString("\n\n")
            return text.take(MAX_CONTEXT).takeIf { it.isNotBlank() }
        }
        /** C-14: 读屏树残缺/只读零尺寸/OCR 回退/看图工具标记,对应截图在 pickImages() 中提权。 */
        private val VISUAL_SIGNAL_JSON = Regex(
            """"bounds"\s*:\s*\[\s*0\s*,\s*0\s*,\s*0\s*,\s*0\s*\]|"readCut"\s*:\s*true|"readOnlyText"\s*:|"source"\s*:\s*"ocr"|"treeQuality"\s*:\s*"(?:unusable|partial)""""
        )
        private val VISUAL_TOOL = Regex("""(?:^|_)(?:describe|find_visually|view_user_screen)$""")
        private val TOOL_FACT_KINDS = setOf(
            ai.xianhuang.agent.core.observation.ObsKind.Output.wire,
            ai.xianhuang.agent.core.observation.ObsKind.Fact.wire,
            ai.xianhuang.agent.core.observation.ObsKind.Reply.wire,
        )

        /**
         * 截图前面的编号标签:模型用编号([Result.shot])说看的是哪一张;步号和 <screens> 里的「第 N 步读屏」对得上。
         * [last]:这次运行最后停在的那一屏,标出来——同一个列表重新排过序、切过标签时,早一点的截图是旧样子
         * (vivo-pdd-11、vivo-mfw-2:判分拿切换之前的截图来比,把答对的判成错)。
         */
        private fun shotLabel(n: Int, step: Int?, last: Boolean) =
            "--- 截图 $n" + listOfNotNull(step?.let { "第 $it 步" }, LAST_SCREEN.takeIf { last }).let { if (it.isEmpty()) "" else it.joinToString("，", "（", "）") } + " ---"

        private const val LAST_SCREEN = "最后一屏"

        /**
         * 规则流、回放和动作之间的自动读屏(连同它们的画面)记的步号是 0;发生在某一步之后的算在那一步名下。不然 <screens> 里
         * 「第 6 步」后面又冒出一段「第 0 步读屏」,判分分不出哪一屏在后,截图也对不上同一屏的文字。
         */
        private fun placed(events: List<RunEvent>): List<RunEvent> {
            var at = 0
            return events.map { e ->
                when (e) {
                    is RunEvent.Observed -> if (e.step > 0) e.also { at = it.step } else e.copy(step = at)
                    is RunEvent.ToolResult -> if (e.step > 0) e.also { at = it.step } else e.copy(step = at)
                    is RunEvent.Media -> if (e.step > 0) e.also { at = it.step } else e.copy(step = at)
                    else -> e
                }
            }
        }

        /** 最后一次看到屏(读屏文字或存下的画面)是第几步;一次都没有为 null。 */
        private fun lastSeenStep(events: List<RunEvent>): Int? = placed(events).let { p ->
            listOfNotNull(reads(p).lastOrNull()?.step, p.filterIsInstance<RunEvent.Media>().maxByOrNull { it.mediaId }?.step).maxOrNull()
        }

        /** 近看时把 [width]×[height] 的原图切成哪几段:按 [ai.xianhuang.agent.core.vision.ImageOps.crop] 的 0–999 坐标 [l, t, r, b],沿长边切。 */
        fun closeUpBoxes(width: Int, height: Int): List<IntArray> = CLOSE_UP_SPANS.map { (from, to) ->
            if (height >= width) intArrayOf(0, from, 999, to) else intArrayOf(from, 0, to, 999)
        }

        private fun untag(s: String) = s.replace(TAG, "")

        /** 整轮发给用户的话:中途问答、进展 / 结果 / 卡住的正文、最后一条目标更新(JG-3)、最终回答和结束方式。 */
        fun said(events: List<RunEvent>): List<String> {
            val lastSpecIdx = events.indexOfLast { it is RunEvent.State && it.name == "task_spec_updated" && it.detail.isNotBlank() }
            return events.mapIndexedNotNull { idx, e ->
                when (e) {
                    is RunEvent.BodyMessage -> if (e.kind in setOf("progress", "result", "blocked") && !BOILER.containsMatchIn(e.text)) "[${e.kind}] ${e.text}" else null
                    is RunEvent.State -> when {
                        e.name == "waiting_input" -> "[问用户] ${e.detail}"
                        idx == lastSpecIdx -> "[目标更新] ${e.detail}"
                        else -> null
                    }
                    // 用户在 ask_user 上答的话(卡上选的、自己打的;0.7.3.8 回归 N3:只有问题没有答话,判官把「留着」读成了要新设)
                    is RunEvent.ToolResult -> if (e.tool == ASK_USER) answerOf(e.resultJson)?.let { "[用户答] $it" } else null
                    is RunEvent.TaskEnded -> "[end ${e.outcome}] ${e.answerOrReason}"
                    else -> null
                }
            }
        }

        private const val ASK_USER = "ask_user"

        private fun answerOf(json: String): String? = runCatching {
            ((Json.parseToJsonElement(json) as? JsonObject)?.get("answer") as? JsonPrimitive)?.contentOrNull
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { ai.xianhuang.agent.core.record.Redactor.text(it) }

        /** [loose]:只从工具结果里拼出来的字(文字识别、只读文本),还没等到同一步的读屏文字;那段读屏文字里已经有的就用它,不再单列。 */
        private class Read(val step: Int, val lines: MutableList<String>, var pkg: String? = null, val loose: MutableList<String> = mutableListOf())

        private fun inferPkg(e: RunEvent.Observed, lines: List<String>): String? {
            e.source?.trim()?.takeIf { PKG_NAME.matches(it) }?.let { return it }
            e.place?.name?.trim()?.takeIf { PKG_NAME.matches(it) }?.let { return it }
            val first = lines.firstOrNull()?.let { CURRENT_APP_LINE.find(it.trim())?.groupValues?.get(1)?.trim() }
            if (first != null && PKG_NAME.matches(first)) return first
            return null
        }

        /** 从 C-1 读屏工具结果里取出只读可见文本通道(readOnlyText);没有或格式不对为空。 */
        private fun extractReadOnlyTexts(resultJson: String): List<String> {
            if ("\"readOnlyText\"" !in resultJson) return emptyList()
            val obj = runCatching { Json.parseToJsonElement(resultJson) as? JsonObject }.getOrNull() ?: return emptyList()
            val arr = obj["readOnlyText"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
            return arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        }

        private val ZERO_BOUNDS_JSON = Regex(""""bounds"\s*:\s*\[\s*0\s*,\s*0\s*,\s*0\s*,\s*0\s*]""")

        /** JG-5: 从 phone_observe 等工具结果里提取 bounds=[0,0,0,0] 的零尺寸节点文字,避免屏上真实值因不可见被漏进 <screens>。 */
        internal fun extractZeroBoundsTexts(resultJson: String): List<String> {
            if (!ZERO_BOUNDS_JSON.containsMatchIn(resultJson)) return emptyList()
            val root = runCatching { Json.parseToJsonElement(resultJson) }.getOrNull() ?: return emptyList()
            val out = LinkedHashSet<String>()
            fun isZeroBounds(el: kotlinx.serialization.json.JsonElement?): Boolean {
                val arr = el as? kotlinx.serialization.json.JsonArray ?: return false
                if (arr.size != 4) return false
                return arr.all { (it as? JsonPrimitive)?.contentOrNull?.trim() == "0" }
            }
            fun walk(el: kotlinx.serialization.json.JsonElement) {
                when (el) {
                    is JsonObject -> {
                        if (isZeroBounds(el["bounds"])) {
                            for (key in listOf("text", "name", "contentDescription", "desc")) {
                                val s = (el[key] as? JsonPrimitive)?.contentOrNull?.trim()
                                if (!s.isNullOrEmpty()) out += s
                            }
                        }
                        for (v in el.values) walk(v)
                    }
                    is kotlinx.serialization.json.JsonArray -> for (v in el) walk(v)
                    else -> Unit
                }
            }
            walk(root)
            return out.toList()
        }

        /**
         * 每次读屏的文字(C-14 + JG-5):界面树(observed)加上同一步结果里的文字识别行([source="ocr"])、C-1 只读文本通道(readOnlyText)
         * 以及 bounds=[0,0,0,0] 零尺寸节点文字(`[不可见节点] …`);
         * 当 Canvas/图表/零尺寸页没有产生同一步 observed(或被账本因空文本丢弃)时,为该步合成 Read(e.step, ...),
         * 绝不静默丢弃或错挂到上一步读屏。
         */
        private fun reads(events: List<RunEvent>): List<Read> {
            val out = mutableListOf<Read>()
            fun targetFor(step: Int): Read {
                val last = out.lastOrNull()
                return if (last != null && last.step == step) last else Read(step, mutableListOf()).also { out += it }
            }
            for (e in events) when (e) {
                is RunEvent.Observed -> if (e.kind == ai.xianhuang.agent.core.observation.ObsKind.Read.wire) {
                    val ls = e.text.lines().filter { it.isNotBlank() }
                    if (ls.isNotEmpty()) {
                        val before = out.lastOrNull()
                        if (before != null && before.step == e.step && before.loose.isNotEmpty()) {
                            val whole = WS.replace(e.text, " ")
                            if (before.loose.all { WS.replace(it, " ").trim() in whole }) out.removeAt(out.lastIndex)
                        }
                        out += Read(e.step, ls.toMutableList(), inferPkg(e, ls))
                    }
                }
                is RunEvent.ToolResult -> {
                    val hasOcr = "\"source\":\"ocr\"" in e.resultJson
                    val ro = extractReadOnlyTexts(e.resultJson)
                    val zb = extractZeroBoundsTexts(e.resultJson)
                    if (hasOcr || ro.isNotEmpty() || zb.isNotEmpty()) {
                        val ocr = if (hasOcr) OCR.findAll(e.resultJson)
                            .mapNotNull { m -> runCatching { Json.decodeFromString<String>("\"" + m.groupValues[1] + "\"") }.getOrNull() }
                            .filter { it.isNotBlank() }
                            .toList() else emptyList()
                        if (ocr.isNotEmpty() || ro.isNotEmpty() || zb.isNotEmpty()) {
                            val r = targetFor(e.step)
                            if (r.lines.isEmpty() || r.loose.isNotEmpty()) r.loose += ocr + ro + zb
                            val existing = r.lines.toMutableSet()
                            if (ro.isNotEmpty()) {
                                for (line in ro) if (existing.add(line)) r.lines += line
                            }
                            if (zb.isNotEmpty()) {
                                val fresh = zb.filter { it !in existing }
                                if (fresh.isNotEmpty()) {
                                    r.lines += "[不可见节点] " + fresh.joinToString(" | ")
                                }
                            }
                            if (ocr.isNotEmpty()) r.lines += "[文字识别] " + ocr.joinToString(" ")
                        }
                    }
                }
                else -> Unit
            }
            return out
        }

        private fun bigrams(s: String): Set<String> = WS.replace(s, "").let { t -> (0 until maxOf(0, t.length - 1)).map { t.substring(it, it + 2) }.toSet() }

        private fun listRichness(lines: List<String>): Int =
            lines.count { LIST_SIGNAL.containsMatchIn(it) } * 4 + lines.size

        /** 一屏读屏文字里树读出的行和文字识别补的行(见 [ai.xianhuang.agent.core.uistate.OCR_HEAD]);没有识别的后一半为空。 */
        private fun treeAndOcr(lines: List<String>): Pair<List<String>, List<String>> {
            val at = lines.indexOf(ai.xianhuang.agent.core.uistate.OCR_HEAD)
            return if (at < 0) lines to emptyList() else lines.subList(0, at) to lines.subList(at + 1, lines.size)
        }

        /**
         * 读屏文字(C-13):仅做相邻同屏去重(保留每步结构头与条目内重复价格/评分,避免全局去重破坏归属);
         * 相邻两次树读出的一样、只差文字识别补没补(动作后认一次、下一步开始前又只读一次树)也是同一屏,留字多的那一份。最后一屏标出来。
         * 超 [MAX_SCREENS] 时分桶保底:(1) 终态屏、(2) 峰值列表/搜索结果屏(供最值反例核查)、(3) 与发给用户的话重合度高的屏。
         */
        fun screens(events: List<RunEvent>, said: String): String {
            val blocks = mutableListOf<Triple<Int, List<String>, String?>>()
            var prevLines: List<String>? = null
            var prevPkg: String? = null
            for (r in reads(events)) {
                if (r.lines.isEmpty()) continue
                val before = prevLines
                if (before != null && r.pkg == prevPkg) {
                    if (r.lines == before) continue
                    val (oldTree, oldOcr) = treeAndOcr(before)
                    val (tree, ocr) = treeAndOcr(r.lines)
                    if (tree.isNotEmpty() && tree == oldTree) {
                        if (oldOcr.containsAll(ocr)) continue
                        if (ocr.containsAll(oldOcr)) blocks.removeAt(blocks.lastIndex)
                    }
                }
                prevLines = r.lines
                prevPkg = r.pkg
                blocks += Triple(r.step, r.lines, r.pkg)
            }
            val want = bigrams(said)
            val total = blocks.sumOf { b -> b.second.sumOf { it.length + 1 } }
            val kept = if (total <= MAX_SCREENS) blocks else {
                val chosen = LinkedHashSet<Int>()
                var used = 0
                fun tryPick(i: Int, budgetLimit: Int, allowFirst: Boolean = false): Boolean {
                    if (i in chosen) return false
                    val l = blocks[i].second.sumOf { it.length + 1 }
                    if (used + l > MAX_SCREENS) return false
                    if (!allowFirst && used + l > budgetLimit) return false
                    chosen += i
                    used += l
                    return true
                }
                // 1) 终态屏保底(至多占 1/3 预算,至少保最后一屏)
                val terminalCap = MAX_SCREENS / 3
                var termPicked = 0
                for (i in blocks.lastIndex downTo maxOf(0, blocks.lastIndex - 1)) {
                    if (tryPick(i, terminalCap, allowFirst = termPicked == 0)) termPicked++
                }
                // 2) 峰值列表/搜索结果屏保底(再留 1/3 预算,供最值反例与列表核查)
                val peakCap = used + MAX_SCREENS / 3
                var peakPicked = 0
                for (i in blocks.indices.sortedByDescending { listRichness(blocks[it].second) }) {
                    if (tryPick(i, peakCap, allowFirst = peakPicked == 0)) peakPicked++
                }
                // 3) 剩余预算按与 said 的 bigram 重合度填充
                for (i in blocks.indices.sortedByDescending { (bigrams(blocks[it].second.joinToString(" ")) intersect want).size }) {
                    tryPick(i, MAX_SCREENS)
                }
                chosen.sorted().map { blocks[it] }
            }
            val last = blocks.lastOrNull()?.takeIf { it.first == (lastSeenStep(events) ?: 0) }
            return kept.joinToString("\n") { b ->
                val (step, lines, pkg) = b
                val tag = (if (b === last) "（$LAST_SCREEN）" else "") + if (pkg != null) " [$pkg]" else ""
                "--- 第 $step 步读屏$tag ---\n" + lines.joinToString("\n")
            }
        }

        /**
         * 非读屏工具事实(C-12):纳入 [ai.xianhuang.agent.core.observation.ObsKind.Output] / Fact / Reply
         * (业务/天气接口、闹钟/日历/设备状态/定位/命令输出/子任务回复),避免纯非屏工具任务因 <screens> 为空被误判。
         * 屏上看得到、读屏文字和截图里却没有的也在这里给(0.7.3.20,见 [offScreen]);[said] 是发给用户的话。
         * 超 [MAX_TOOL_FACTS] 时优先保留最新条目;没有为 null。
         */
        fun toolFacts(events: List<RunEvent>, said: String = ""): String? {
            val seen = offScreen(events, said)
            val blocks = events.flatMap { e ->
                when {
                    e is RunEvent.Observed && e.kind in TOOL_FACT_KINDS && e.text.isNotBlank() -> {
                        val meta = listOfNotNull(
                            e.kind,
                            e.source?.takeIf { it.isNotBlank() },
                            e.title?.takeIf { it.isNotBlank() },
                            e.place?.name?.takeIf { it.isNotBlank() },
                        ).distinct().joinToString(" · ")
                        listOf("--- 第 ${e.step} 步 [$meta] ---\n${e.text.trim()}")
                    }
                    e is RunEvent.ToolResult -> seen[e].orEmpty().map { (what, text) -> "--- 第 ${e.step} 步 [$what] ---\n$text" }
                    else -> emptyList()
                }
            }
            if (blocks.isEmpty()) return null
            val kept = ArrayDeque<String>()
            var total = 0
            for (b in blocks.asReversed()) {
                val cost = b.length + if (kept.isEmpty()) 0 else 1
                if (total + cost <= MAX_TOOL_FACTS) {
                    kept.addFirst(b)
                    total += cost
                } else if (kept.isEmpty()) {
                    kept.addFirst(b.take(MAX_TOOL_FACTS))
                    break
                } else {
                    break
                }
            }
            return kept.joinToString("\n")
        }

        /**
         * 屏上有过、读屏文字和截图里却没有的事实,只在工具结果里(真机:答对了,判分说「屏幕记录中无该提示文本」「仍为铁路12306」「在第 1 页」):
         * - App 弹过的提示条([ai.xianhuang.agent.core.uistate.TOAST_FIELD]),几秒就没了(f8-s23-wall/w05「更改已应用至主屏幕」)。
         *   系统界面自己也不停地弹(农场 1311 次里 878 条是「应用图标」),只给回答里说到的:提示的字有一半以上在 [said] 里;
         * - 桌面的排布:此刻是第几页、哪一格空着、这次任务动了哪些图标(f7-s23-desk/e03、m3-honor-desk/n2)。读屏文字里没有格子,
         *   页码也可能还写着翻页之前的「第 1 屏」。各页给最后一次读到的。
         */
        private fun offScreen(events: List<RunEvent>, said: String): Map<RunEvent.ToolResult, List<Pair<String, String>>> {
            val out = LinkedHashMap<RunEvent.ToolResult, MutableList<Pair<String, String>>>()
            val tips = LinkedHashMap<String, RunEvent.ToolResult>()
            val pages = LinkedHashMap<String, Pair<RunEvent.ToolResult, String>>()
            var before: Pair<RunEvent.ToolResult, String>? = null
            var moved: Pair<RunEvent.ToolResult, String>? = null
            val words = bigrams(said)
            for (e in events) {
                if (e !is RunEvent.ToolResult || OFF_SCREEN_FIELDS.none { "\"$it\"" in e.resultJson }) continue
                val root = runCatching { Json.parseToJsonElement(e.resultJson) as? JsonObject }.getOrNull() ?: continue
                for (o in listOfNotNull(root, root["screen"] as? JsonObject)) {
                    for (t in (o[ai.xianhuang.agent.core.uistate.TOAST_FIELD] as? JsonArray).orEmpty()) {
                        val tip = (t as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                        val own = bigrams(tip.filter { it.isLetterOrDigit() })
                        if (own.isNotEmpty() && own.count { it in words } * 2 > own.size) tips[tip] = e
                    }
                    (o[ai.xianhuang.agent.core.uistate.HomeLedger.PAGES] as? JsonObject)?.let { p ->
                        before = e to p.entries.joinToString("\n") { (k, v) -> "$k: ${(v as? JsonPrimitive)?.contentOrNull ?: v}" }
                    }
                    val changes = o[ai.xianhuang.agent.core.uistate.HomeLedger.FIELD] as? JsonObject ?: continue
                    changes[ai.xianhuang.agent.core.uistate.HomeLedger.SINCE]?.let { moved = e to ((it as? JsonPrimitive)?.contentOrNull ?: it.toString()) }
                    // 打开着文件夹、编辑状态下读到的格子不是这一页的,没有 pageShown
                    val page = (changes[ai.xianhuang.agent.core.uistate.HomeLedger.PAGE_SHOWN] as? JsonPrimitive)?.contentOrNull ?: continue
                    val rows = ((o[ai.xianhuang.agent.core.uistate.HomeGrid.FIELD] as? JsonObject)?.get("layout") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    if (rows.isNotEmpty()) { pages.remove(page); pages[page] = e to rows.joinToString("\n") }
                }
            }
            fun put(e: RunEvent.ToolResult, what: String, text: String) { out.getOrPut(e) { ArrayList() } += what to text }
            before?.let { (e, t) -> put(e, "桌面各页，动手前读的；p 是第几页，r 是第几排，c 是第几列", t) }
            tips.forEach { (t, e) -> put(e, "App 弹出的提示，几秒就消失，读屏文字和截图里没有", t) }
            pages.forEach { (p, v) -> put(v.first, "桌面第 ${p.removePrefix("p")} 页的排布；一行是一排，| 隔开各列，(empty) 是空格", v.second) }
            moved?.let { (e, t) -> put(e, "这次任务以来桌面的变动", t) }
            return out
        }

        private val OFF_SCREEN_FIELDS = listOf(ai.xianhuang.agent.core.uistate.TOAST_FIELD, ai.xianhuang.agent.core.uistate.HomeLedger.FIELD, ai.xianhuang.agent.core.uistate.HomeLedger.PAGES)

        private fun formatAnchorDate(d: LocalDate): String =
            "%04d-%02d-%02d (周%s)".format(d.year, d.monthValue, d.dayOfMonth, WEEKDAYS[d.dayOfWeek.value - 1])

        /**
         * 绝对日期+星期锚点(决策 3A):严格采用 `YYYY-MM-DD (周X)` 格式,
         * 绝不使用易引发星期误读的 `M-D周X` 缩写格式。
         */
        fun calendarAnchor(date: LocalDate, span: Long = DAYS_SPAN): String =
            (0L until span).joinToString(", ") { n -> formatAnchorDate(date.plusDays(n)) }

        /**
         * 要附的截图(C-14):最后三张,加上含零尺寸只读通道/读屏截断/OCR/看图工具标记的优先截图(防导航栏 >=40 字导致正文截图落选),
         * 再补同一步读屏文字和发给用户的话重合最多的几张,以及界面树几乎没字的(图层、网页、游戏只看得到图)。
         */
        fun pickImages(events: List<RunEvent>, said: String): List<Int> {
            val media = events.filterIsInstance<RunEvent.Media>().map { it.mediaId to it.step }.distinctBy { it.first }
            if (media.isEmpty()) return emptyList()
            val byStep = reads(events).groupBy { it.step }.mapValues { (_, rs) -> rs.flatMap { it.lines }.joinToString(" ") }
            val visualSteps = HashSet<Int>()
            val visualMediaIds = HashSet<Int>()
            for (e in events) {
                if (e is RunEvent.ToolResult && (VISUAL_TOOL.containsMatchIn(e.tool) || VISUAL_SIGNAL_JSON.containsMatchIn(e.resultJson))) {
                    visualSteps += e.step
                    e.screenshotId?.let { visualMediaIds += it }
                }
            }
            val want = bigrams(said)
            val ids = media.map { it.first }.sorted()
            val stepOf = media.toMap()
            val textOf = stepOf.mapValues { (_, step) -> byStep[step].orEmpty() }
            val overlapOf = ids.associateWith { id -> (bigrams(textOf[id].orEmpty()) intersect want).size }
            val visualPriority = ids.filter { id -> id in visualMediaIds || stepOf[id] in visualSteps }
                .sortedWith(compareByDescending<Int> { overlapOf[it] ?: 0 }.thenByDescending { it })
            val chosen = LinkedHashSet(ids.takeLast(3))
            var visualPicked = 0
            for (id in visualPriority) {
                if (chosen.size >= MAX_IMAGES - 2 || visualPicked >= 3) break
                if (chosen.add(id)) visualPicked++
            }
            for (id in ids.sortedByDescending { overlapOf[it] ?: 0 }) {
                if (chosen.size >= MAX_IMAGES - 2) break
                chosen += id
            }
            for (id in ids.reversed()) {
                if (chosen.size >= MAX_IMAGES) break
                if (textOf[id].orEmpty().length < 40) chosen += id
            }
            for (id in visualPriority) {
                if (chosen.size >= MAX_IMAGES) break
                chosen += id
            }
            return chosen.sorted()
        }

        // ---- 通用经期/生理周期结构化读数抽取(应用无关,D-4):识别通用中英文/ISO 日期区间、周期/经期数值标签与预测表达 ----
        private val PERIOD_TOPIC = Regex("经期|月经|姨妈|生理期|周期|排卵")
        private val SAMPLE_DATA_MARKER = Regex("示例数据|模拟数据")
        private val NOISE_LINE = Regex("""\d{1,2}:\d{2}|周报|优惠|拼团|会员|讨论区|步数|千卡|胆固醇|医疗报告|体检报告""")
        private val BARE_NUM_OR_DASH = Regex("""^(?:\d{1,3}|-+|—+)$""")
        private val DAY_VALUE_LINE = Regex("""^(?:(\d{1,3})|(-+|—+))\s*天$""")
        private val FULL_OR_CN_DATE = Regex("""(?:(\d{4})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*日?)|(?:(\d{1,2})\s*月\s*(\d{1,2})\s*日)""")
        private val SLASH_DATE = Regex("""(?<![\d/.-])(\d{1,2})/(\d{1,2})(?![\d/天步千卡分钟次])""")
        private val DATE_RANGE = Regex(
            """(?:从\s*)?(?:(\d{4})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*日?|(\d{1,2})\s*月\s*(\d{1,2})\s*日|(?<![\d/.-])(\d{1,2})/(\d{1,2})(?![\d/]))\s*(?:[-~～至到])\s*(?:(\d{4})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*日?|(\d{1,2})\s*月\s*(\d{1,2})\s*日|(?<![\d/.-])(\d{1,2})/(\d{1,2})(?![\d/天步千卡分钟次]))"""
        )
        private val AVG_INLINE = Regex("""(?:近\s*\d+\s*个月\s*)?平均(?:月经)?(经期|周期)(?:天数|长度)?\s*[,，:：\s]\s*(-+|—+|\d{1,3})(?:\s*天)?(?![\d-]\s*天)""")
        private val EXTREME_INLINE = Regex("""(最长|最短)(?:月经)?(周期|经期)(?:天数|长度)?\s*[,，:：\s]\s*(\d{1,3})\s*天""")
        private val THIS_PERIOD_STAT = Regex("""本次经期(?:\s|[^\n\d]){0,24}?经期天数(?:\s|[^\n\d]){0,20}?(\d{1,2})\s*天""")
        private val SETTING_PAIR = Regex("""(?:周期\s*(\d{1,2})\s*天\s*[,，、/]\s*经期\s*(\d{1,2})\s*天)|(?:经期\s*(\d{1,2})\s*天\s*[,，、/]\s*周期\s*(\d{1,2})\s*天)""")
        private val SETTING_INLINE = Regex("""(?<![平均本次近期最近比前])(经期长度|周期长度|经期间隔(?:天数)?|经期天数|周期天数)\s*(?:[:：,，\s]|[^\n\d]{1,24})\s*(\d{1,2})\s*天(?![\d-])""")
        private val SETTING_PROMPT_HINT = Regex("""持续几天|相隔多久|持续天数|间隔天数""")
        private val PRED_EXPLICIT_DATE = Regex("""(?:预测|预计)\s*(?:下次)?(?:经期|月经)(?:开始日?|将于|开始于)?\s*[:：]?\s*(?:(\d{4})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*日?|(\d{1,2})\s*月\s*(\d{1,2})\s*日|(?<![\d/.-])(\d{1,2})/(\d{1,2})(?![\d/天步千卡分钟次]))""")
        private val PRED_COUNTDOWN = Regex("""(?:距(?:离)?(?:下次)?(?:月经|经期|预测经期)(?:开始日?|到来)?\s*(?:还有)?\s*(\d{1,3})\s*天)|(?:预计(?:下次)?(?:经期|月经)\s*(\d{1,3})\s*天后(?:开始|到来))""")
        private val PHASE_END_CARD = Regex("""((?:黄体期|卵泡期|排卵期|安全期|经期|月经)第\s*\d+\s*天)[^\n]{0,16}?(?:(?:(\d{4})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*日?|(\d{1,2})\s*月\s*(\d{1,2})\s*日)\s*结束|预计(?:在)?(今天)\s*结束)""")
        private val PREV_CYCLE_DIFF = Regex("""比(?:前|上)1?个?周期[^\n]{0,16}?(?:[少多]|延长|缩短)\s*\d+\s*天""")
        private val PERIOD_DAYS_TOKEN = Regex("""(?:(?:经期|月经)\s*(\d{1,2})\s*天)|(?:(\d{1,2})\s*(?:个)?(?:经期|月经)天?)|(?:(\d{1,2})\s*天(?:经期|月经))""")
        private val CYCLE_DAYS_TOKEN = Regex("""(?:(?:月经)?周期\s*(?:共)?\s*(\d{1,3})\s*天)|(?:(\d{1,3})\s*个?周期天)""")
        private val SLASH_DAYS_TOKEN = Regex("""(?<![\d/])(\d{1,2})/(\d{1,3})\s*天""")
        private val PAREN_DAYS_TOKEN = Regex("""[（(]\s*(\d{1,3})\s*天\s*[）)]""")
        private val PLAIN_DAYS_TOKEN = Regex("""(\d{1,3})@?\s*天""")
        private val START_DELTA_ROW = Regex("""^(?:(\d{4})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*日?|(\d{1,2})\s*月\s*(\d{1,2})\s*日)\s*(?:提前|推迟|准时)\s*(?:\d+\s*天)?""")
        private val CALENDAR_DAY_PERIOD = Regex("""经期第\s*\d+\s*天|[,，]\s*(预测经期|经期)\s*$""")

        private enum class DateHint { ANY, PAST, FUTURE }
        private enum class MetricLabel {
            AVG_PERIOD, AVG_CYCLE, MAX_CYCLE, MIN_CYCLE, MAX_PERIOD, MIN_PERIOD,
            PRED_DAYS_LEFT, SET_PERIOD, SET_CYCLE, CYCLE_OVERVIEW, PERIOD_OVERVIEW,
        }

        private data class RawDate(val year: Int?, val month: Int, val day: Int)
        private data class ParsedCycleRecord(
            val start: LocalDate,
            val end: LocalDate?,
            val isPeriodRange: Boolean,
            val cycleDays: Int?,
            val periodDays: Int?,
            val ongoing: Boolean,
            val endsWithToday: Boolean = false,
            val startOnly: Boolean = false,
        )

        private fun extractRawDate(m: MatchResult, startGroup: Int): RawDate? {
            val y = m.groupValues.getOrNull(startGroup)?.toIntOrNull()
            val ym = m.groupValues.getOrNull(startGroup + 1)?.toIntOrNull()
            val yd = m.groupValues.getOrNull(startGroup + 2)?.toIntOrNull()
            if (y != null && ym != null && yd != null) return RawDate(y, ym, yd)
            val cm = m.groupValues.getOrNull(startGroup + 3)?.toIntOrNull()
            val cd = m.groupValues.getOrNull(startGroup + 4)?.toIntOrNull()
            if (cm != null && cd != null) return RawDate(null, cm, cd)
            val sm = m.groupValues.getOrNull(startGroup + 5)?.toIntOrNull()
            val sd = m.groupValues.getOrNull(startGroup + 6)?.toIntOrNull()
            if (sm != null && sd != null) return RawDate(null, sm, sd)
            return null
        }

        private fun resolveDate(raw: RawDate, fallbackYear: Int, anchor: LocalDate?, hint: DateHint): LocalDate? {
            if (raw.month !in 1..12 || raw.day !in 1..31) return null
            if (raw.year != null) return runCatching { LocalDate.of(raw.year, raw.month, raw.day) }.getOrNull()
            val baseYear = anchor?.year ?: fallbackYear
            val candidate = runCatching { LocalDate.of(baseYear, raw.month, raw.day) }.getOrNull() ?: return null
            if (anchor == null) return candidate
            return when (hint) {
                DateHint.FUTURE -> if (candidate.isBefore(anchor.minusDays(30))) {
                    runCatching { LocalDate.of(baseYear + 1, raw.month, raw.day) }.getOrNull() ?: candidate
                } else candidate
                DateHint.PAST -> if (candidate.isAfter(anchor.plusDays(45))) {
                    runCatching { LocalDate.of(baseYear - 1, raw.month, raw.day) }.getOrNull() ?: candidate
                } else candidate
                DateHint.ANY -> candidate
            }
        }

        private fun resolveDateRange(startRaw: RawDate, endRaw: RawDate, fallbackYear: Int, anchor: LocalDate?): Pair<LocalDate, LocalDate>? {
            var start = resolveDate(startRaw, fallbackYear, anchor, DateHint.PAST) ?: return null
            var end = resolveDate(endRaw, start.year, anchor, DateHint.ANY) ?: return null
            if (end.isBefore(start)) {
                if (endRaw.year == null && startRaw.year == null && start.monthValue >= 10 && end.monthValue <= 3) {
                    if (anchor != null && anchor.monthValue <= 3) {
                        val prevStart = runCatching { LocalDate.of(anchor.year - 1, start.monthValue, start.dayOfMonth) }.getOrNull()
                        val curEnd = runCatching { LocalDate.of(anchor.year, end.monthValue, end.dayOfMonth) }.getOrNull()
                        if (prevStart != null && curEnd != null) { start = prevStart; end = curEnd }
                    } else {
                        end = runCatching { LocalDate.of(start.year + 1, end.monthValue, end.dayOfMonth) }.getOrNull() ?: return null
                    }
                } else if (endRaw.year == null) {
                    end = runCatching { LocalDate.of(start.year + 1, end.monthValue, end.dayOfMonth) }.getOrNull() ?: return null
                } else {
                    return null
                }
            }
            val span = ChronoUnit.DAYS.between(start, end) + 1
            return if (span in 1L..180L) start to end else null
        }

        private fun parseSingleDateInLine(line: String, fallbackYear: Int, anchor: LocalDate?, hint: DateHint, allowSlash: Boolean = false): LocalDate? {
            FULL_OR_CN_DATE.find(line)?.let { m ->
                extractRawDate(m, 1)?.let { return resolveDate(it, fallbackYear, anchor, hint) }
            }
            if (allowSlash) {
                SLASH_DATE.find(line)?.let { m ->
                    val raw = RawDate(null, m.groupValues[1].toInt(), m.groupValues[2].toInt())
                    return resolveDate(raw, fallbackYear, anchor, hint)
                }
            }
            return null
        }

        private fun classifyStandaloneLabel(line: String, isSettingsScreen: Boolean): MetricLabel? = when {
            Regex("""^(?:近\s*\d+\s*个月\s*)?平均(?:经期|月经)(?:天数|长度)?$""").matches(line) -> MetricLabel.AVG_PERIOD
            Regex("""^(?:近\s*\d+\s*个月\s*)?平均(?:月经)?周期(?:天数|长度)?$""").matches(line) -> MetricLabel.AVG_CYCLE
            Regex("""^最长(?:月经)?周期(?:天数|长度)?$""").matches(line) -> MetricLabel.MAX_CYCLE
            Regex("""^最短(?:月经)?周期(?:天数|长度)?$""").matches(line) -> MetricLabel.MIN_CYCLE
            Regex("""^最长(?:经期|月经)(?:天数|长度)?$""").matches(line) -> MetricLabel.MAX_PERIOD
            Regex("""^最短(?:经期|月经)(?:天数|长度)?$""").matches(line) -> MetricLabel.MIN_PERIOD
            Regex("""^距(?:离)?(?:下次)?(?:预测)?(?:经期|月经)(?:开始日?)?$""").matches(line) -> MetricLabel.PRED_DAYS_LEFT
            line == "经期长度" || (isSettingsScreen && line == "经期天数") -> MetricLabel.SET_PERIOD
            line == "周期长度" || line == "经期间隔" || line == "经期间隔天数" || (isSettingsScreen && line == "周期天数") -> MetricLabel.SET_CYCLE
            line == "周期" -> MetricLabel.CYCLE_OVERVIEW
            line == "经期" -> MetricLabel.PERIOD_OVERVIEW
            else -> null
        }

        private fun normalizeScreenLines(rawLines: List<String>): List<String> {
            val cleaned = mutableListOf<String>()
            for (raw in rawLines) {
                val l = raw.trim()
                if (l.isEmpty() || l.startsWith("[文字识别]")) continue
                if (l.startsWith("屏幕可见文字(OCR)")) break
                cleaned += l
            }
            val merged = mutableListOf<String>()
            var i = 0
            while (i < cleaned.size) {
                if (i + 1 < cleaned.size && BARE_NUM_OR_DASH.matches(cleaned[i]) && cleaned[i + 1] == "天") {
                    merged += "${cleaned[i]} 天"
                    i += 2
                } else {
                    merged += cleaned[i]
                    i++
                }
            }
            return merged
        }

        private fun groupContiguousDates(dates: Collection<LocalDate>): List<Pair<LocalDate, LocalDate>> {
            val sorted = dates.distinct().sorted()
            if (sorted.isEmpty()) return emptyList()
            val spans = mutableListOf<Pair<LocalDate, LocalDate>>()
            var s = sorted.first()
            var e = s
            for (k in 1 until sorted.size) {
                val d = sorted[k]
                if (d == e.plusDays(1)) {
                    e = d
                } else {
                    spans += s to e
                    s = d
                    e = d
                }
            }
            spans += s to e
            return spans
        }

        private fun mergeRecord(existing: ParsedCycleRecord?, incoming: ParsedCycleRecord): ParsedCycleRecord {
            if (existing == null) return incoming
            return ParsedCycleRecord(
                start = existing.start,
                end = existing.end ?: incoming.end,
                isPeriodRange = if (existing.end != null) existing.isPeriodRange else incoming.isPeriodRange,
                cycleDays = existing.cycleDays ?: incoming.cycleDays,
                periodDays = existing.periodDays ?: incoming.periodDays,
                ongoing = existing.ongoing || incoming.ongoing,
                endsWithToday = existing.endsWithToday || incoming.endsWithToday,
                startOnly = existing.startOnly && incoming.startOnly,
            )
        }

        /**
         * 通用经期/生理周期结构化读数(D-4):只整理读屏(含 C-1 只读文本通道)里已有的文字(不读截图),
         * 应用无关地按「统计值 / 设定值 / App 预测 / 记录」归类,统一以决策 3A 的 `YYYY-MM-DD (周X)` 锚定日期,
         * 并给出「有没有真实统计」。用户原话不提经期或屏上无有效读数时为 null。
         */
        fun periodFacts(goal: String, events: List<RunEvent>, year: Int, anchorDate: LocalDate? = null): String? {
            if (!PERIOD_TOPIC.containsMatchIn(goal)) return null
            val screens = reads(events)
            val stat = LinkedHashSet<String>()
            val setting = LinkedHashSet<String>()
            val pred = LinkedHashSet<String>()
            var realStat = false
            var emptyStat = false
            var hasPriorCycleDiff = false

            val ongoingByStart = LinkedHashMap<LocalDate, ParsedCycleRecord>()
            val completedByKey = LinkedHashMap<Pair<LocalDate, LocalDate?>, ParsedCycleRecord>()
            val calendarPeriodDays = LinkedHashSet<LocalDate>()
            val calendarPredDays = LinkedHashSet<LocalDate>()

            fun recordAvg(kind: String, rawVal: String) {
                val n = rawVal.toIntOrNull()
                if (n != null && n > 0) {
                    stat += "平均$kind $n 天"
                    realStat = true
                } else {
                    stat += "平均$kind 显示「$rawVal 天」(没有统计)"
                    emptyStat = true
                }
            }

            fun recordCountdown(days: Int, baseDate: LocalDate?) {
                val target = baseDate?.plusDays(days.toLong())
                pred += if (target != null) {
                    "距下次(预测)经期 $days 天 (推算开始日 ${formatAnchorDate(target)})"
                } else {
                    "距下次(预测)经期 $days 天"
                }
            }

            fun applyLabelValue(label: MetricLabel, rawVal: String) {
                val n = rawVal.toIntOrNull()
                when (label) {
                    MetricLabel.AVG_PERIOD -> recordAvg("经期", rawVal)
                    MetricLabel.AVG_CYCLE -> recordAvg("周期", rawVal)
                    MetricLabel.MAX_CYCLE -> if (n != null && n > 0) stat += "最长周期 $n 天"
                    MetricLabel.MIN_CYCLE -> if (n != null && n > 0) stat += "最短周期 $n 天"
                    MetricLabel.MAX_PERIOD -> if (n != null && n > 0) stat += "最长经期 $n 天"
                    MetricLabel.MIN_PERIOD -> if (n != null && n > 0) stat += "最短经期 $n 天"
                    MetricLabel.PRED_DAYS_LEFT -> if (n != null && n >= 0) recordCountdown(n, anchorDate)
                    MetricLabel.SET_PERIOD -> if (n != null && n > 0) setting += "经期长度 $n 天"
                    MetricLabel.SET_CYCLE -> if (n != null && n > 0) setting += "周期长度 $n 天"
                    MetricLabel.CYCLE_OVERVIEW, MetricLabel.PERIOD_OVERVIEW -> Unit
                }
            }

            for (read in screens) {
                val lines = normalizeScreenLines(read.lines)
                if (lines.isEmpty()) continue
                val screenText = lines.joinToString("\n")
                if (!PERIOD_TOPIC.containsMatchIn(screenText)) continue
                val isSettingsScreen = lines.any { it.contains("设置") || SETTING_PROMPT_HINT.containsMatchIn(it) }

                // 1) 屏幕级样本/示例数据标记(仅在经期相关页面触发)
                if (SAMPLE_DATA_MARKER.containsMatchIn(screenText) && !NOISE_LINE.containsMatchIn(screenText.lineSequence().firstOrNull { SAMPLE_DATA_MARKER.containsMatchIn(it) }.orEmpty())) {
                    stat += "页面标着「示例数据」(不是用户的统计)"
                    emptyStat = true
                }

                // 2) 通用布局无关的标签-数值配对器(兼容上下排列、值在标签上、多列卡片网格、标签+说明+数值)
                val tokens = lines.map { l ->
                    val dv = DAY_VALUE_LINE.matchEntire(l)
                    val lb = classifyStandaloneLabel(l, isSettingsScreen)
                    when {
                        dv != null -> "V" to (dv.groupValues[1].ifEmpty { dv.groupValues[2] })
                        lb != null -> "L" to lb.name
                        else -> "O" to l
                    }
                }
                var idx = 0
                while (idx < tokens.size) {
                    if (tokens[idx].first == "O") { idx++; continue }
                    var end = idx
                    while (end < tokens.size && tokens[end].first != "O") end++
                    val run = tokens.subList(idx, end)
                    val len = run.size
                    val half = len / 2
                    when {
                        // K 个值后紧跟 K 个标签(单列值在上或 2/3 列卡片网格)
                        len % 2 == 0 && half in 1..3 &&
                            run.subList(0, half).all { it.first == "V" } &&
                            run.subList(half, len).all { it.first == "L" } -> {
                            for (k in 0 until half) applyLabelValue(MetricLabel.valueOf(run[half + k].second), run[k].second)
                        }
                        // K 个标签后紧跟 K 个值
                        len % 2 == 0 && half in 1..3 &&
                            run.subList(0, half).all { it.first == "L" } &&
                            run.subList(half, len).all { it.first == "V" } -> {
                            for (k in 0 until half) applyLabelValue(MetricLabel.valueOf(run[k].second), run[half + k].second)
                        }
                        // 交替排列: 值-标签-值-标签 或 标签-值-标签-值
                        len >= 2 && len % 2 == 0 && (0 until len step 2).all { run[it].first == run[0].first && run[it + 1].first != run[0].first } -> {
                            for (k in 0 until len step 2) {
                                if (run[k].first == "L") applyLabelValue(MetricLabel.valueOf(run[k].second), run[k + 1].second)
                                else applyLabelValue(MetricLabel.valueOf(run[k + 1].second), run[k].second)
                            }
                        }
                        // 退化兜底:扫描相邻未配对的 (L, V)
                        else -> {
                            var k = 0
                            while (k + 1 < len) {
                                if (run[k].first == "L" && run[k + 1].first == "V") {
                                    applyLabelValue(MetricLabel.valueOf(run[k].second), run[k + 1].second)
                                    k += 2
                                } else k++
                            }
                        }
                    }
                    idx = end
                }
                // 标签 + 1 行短说明文字 + 数值(常见于设置项)
                for (i in 0 until tokens.size - 2) {
                    if (tokens[i].first == "L" && tokens[i + 1].first == "O" && tokens[i + 2].first == "V" && tokens[i + 1].second.length <= 32) {
                        val lb = MetricLabel.valueOf(tokens[i].second)
                        if (lb == MetricLabel.SET_PERIOD || lb == MetricLabel.SET_CYCLE) {
                            applyLabelValue(lb, tokens[i + 2].second)
                        }
                    }
                }

                // 3) 多行「本次经期 + 经期天数」统计卡
                THIS_PERIOD_STAT.findAll(screenText).forEach { m ->
                    stat += "本次经期天数 ${m.groupValues[1]} 天"
                }

                // 4) 逐行扫描:同行统计、设定、预测、进行中周期、区间记录、单日起始记录、日历显式标注
                for (i in lines.indices) {
                    val l = lines[i]
                    if (l.length > 100 || NOISE_LINE.containsMatchIn(l)) continue

                    // 同行平均值/极值
                    AVG_INLINE.findAll(l).forEach { m -> recordAvg(m.groupValues[1], m.groupValues[2]) }
                    EXTREME_INLINE.findAll(l).forEach { m ->
                        val n = m.groupValues[3].toIntOrNull()
                        if (n != null && n > 0) stat += "${m.groupValues[1]}${m.groupValues[2]} $n 天"
                    }

                    // 同行成对/单项设定值
                    SETTING_PAIR.findAll(l).forEach { m ->
                        val cyc = m.groupValues[1].ifEmpty { m.groupValues[4] }
                        val per = m.groupValues[2].ifEmpty { m.groupValues[3] }
                        setting += "经期设置:周期 $cyc 天, 经期 $per 天"
                    }
                    SETTING_INLINE.findAll(l).forEach { m ->
                        val lbl = m.groupValues[1]
                        val v = m.groupValues[2].toIntOrNull() ?: return@forEach
                        val isAmbiguous = lbl == "经期天数" || lbl == "周期天数"
                        if (!isAmbiguous || isSettingsScreen || SETTING_PROMPT_HINT.containsMatchIn(l)) {
                            val normLbl = when {
                                lbl.startsWith("经期") && "间隔" !in lbl -> "经期长度"
                                else -> "周期长度"
                            }
                            setting += "$normLbl $v 天"
                        }
                    }

                    // 同比上一周期差值(非「-- 天」),说明历史上至少已有两个周期记录
                    if (PREV_CYCLE_DIFF.containsMatchIn(l)) {
                        hasPriorCycleDiff = true
                    }

                    // 预测:明确下次经期日期 / 倒计时(排除排卵期)
                    if ("排卵" !in l) {
                        PRED_EXPLICIT_DATE.findAll(l).forEach { m ->
                            val raw = extractRawDate(m, 1)
                            val d = raw?.let { resolveDate(it, year, anchorDate, DateHint.FUTURE) }
                            if (d != null) pred += "下次经期预测开始日 ${formatAnchorDate(d)}"
                        }
                        PRED_COUNTDOWN.findAll(l).forEach { m ->
                            val days = m.groupValues[1].ifEmpty { m.groupValues[2] }.toIntOrNull() ?: return@forEach
                            val before = l.substring(0, m.range.first)
                            val lineBase = if ("预测" !in before && "预计" !in before) {
                                parseSingleDateInLine(before, year, anchorDate, DateHint.ANY) ?: anchorDate
                            } else anchorDate
                            recordCountdown(days, lineBase)
                        }
                    }
                    // 状态卡阶段结束预测(区分排卵期与黄体/周期结束)
                    PHASE_END_CARD.find(l)?.let { m ->
                        val phase = m.groupValues[1]
                        val endRaw = extractRawDate(m, 2)
                        val endDate = endRaw?.let { resolveDate(it, year, anchorDate, DateHint.FUTURE) }
                        if (endDate != null) {
                            when {
                                phase.startsWith("排卵") ->
                                    pred += "状态卡($phase): 本阶段预计 ${formatAnchorDate(endDate)} 结束(App 预测, 排卵期而非经期, 不是记录)"
                                phase.startsWith("经期") || phase.startsWith("月经") ->
                                    pred += "状态卡($phase): 预计 ${formatAnchorDate(endDate)} 结束(App 预测, 不是记录)"
                                else -> {
                                    val nextStart = endDate.plusDays(1)
                                    pred += "状态卡($phase): 本阶段/周期预计 ${formatAnchorDate(endDate)} 结束(App 预测, 不是记录; 推算下次经期 ${formatAnchorDate(nextStart)})"
                                }
                            }
                        } else if (m.groupValues[7] == "今天") {
                            pred += "状态卡($phase): 预计今天结束(App 预测, 不是记录)"
                        }
                    }

                    // 显式日历格子标注(仅含日期+明确经期/预测经期标签,非颜色猜测)
                    if (l.length <= 40 && CALENDAR_DAY_PERIOD.containsMatchIn(l)) {
                        val d = parseSingleDateInLine(l, year, anchorDate, DateHint.ANY)
                        if (d != null) {
                            if ("预测经期" in l) calendarPredDays += d else calendarPeriodDays += d
                        }
                        continue
                    }

                    // 记录 A: 日期区间记录(周期区间或经期区间)
                    val rangeMatch = DATE_RANGE.find(l)
                    if (rangeMatch != null) {
                        val sRaw = extractRawDate(rangeMatch, 1)
                        val eRaw = extractRawDate(rangeMatch, 8)
                        val resolved = if (sRaw != null && eRaw != null) resolveDateRange(sRaw, eRaw, year, anchorDate) else null
                        if (resolved != null) {
                            val (start, end) = resolved
                            val spanDays = (ChronoUnit.DAYS.between(start, end) + 1).toInt()
                            // 结合本行与紧邻 1-2 行附属数值(如独立成行的「15 天」「5 天月经」「周期28天」「5/28天」)
                            val aux = buildString {
                                append(l)
                                for (off in 1..2) {
                                    val nl = lines.getOrNull(i + off) ?: break
                                    if (DATE_RANGE.containsMatchIn(nl) || nl.contains("当前周期") || nl.startsWith("开始于")) break
                                    if (nl.length <= 24 && (PLAIN_DAYS_TOKEN.containsMatchIn(nl) || SLASH_DAYS_TOKEN.containsMatchIn(nl) || PERIOD_DAYS_TOKEN.containsMatchIn(nl) || CYCLE_DAYS_TOKEN.containsMatchIn(nl))) {
                                        append(' ').append(nl)
                                    } else break
                                }
                            }
                            var pDays: Int? = null
                            var cDays: Int? = null
                            SLASH_DAYS_TOKEN.find(aux)?.let { sm ->
                                pDays = sm.groupValues[1].toIntOrNull()
                                cDays = sm.groupValues[2].toIntOrNull()
                            }
                            if (pDays == null) {
                                PERIOD_DAYS_TOKEN.find(aux)?.let { pm ->
                                    pDays = (pm.groupValues[1].ifEmpty { pm.groupValues[2].ifEmpty { pm.groupValues[3] } }).toIntOrNull()
                                }
                            }
                            if (cDays == null) {
                                CYCLE_DAYS_TOKEN.find(aux)?.let { cm ->
                                    cDays = (cm.groupValues[1].ifEmpty { cm.groupValues[2] }).toIntOrNull()
                                }
                            }
                            val plainNums = PLAIN_DAYS_TOKEN.findAll(aux).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
                            val isStandaloneRange = l.length <= 28 && rangeMatch.value.length >= l.length - 4
                            val hasCycleContext = "周期" in l || "历史" in screenText || cDays != null || plainNums.any { it == spanDays } ||
                                (isStandaloneRange && spanDays in 10..90 && ("全部周期" in screenText || "当前周期" in screenText || "周期变化" in screenText))
                            val isFutureOrCurrent = (anchorDate != null && end.isAfter(anchorDate)) ||
                                l.contains("当前") || lines.getOrNull(i - 1) == "当前"

                            if (isFutureOrCurrent && spanDays >= 10) {
                                // 含预计结束日的当前周期(如 11月14日至12月11日)
                                val cur = ParsedCycleRecord(start, end, isPeriodRange = false, cycleDays = cDays ?: spanDays, periodDays = pDays, ongoing = true)
                                ongoingByStart[start] = mergeRecord(ongoingByStart[start], cur)
                            } else if (hasCycleContext || pDays != null) {
                                val isPeriodRange = when {
                                    cDays != null && pDays != null -> kotlin.math.abs(spanDays - pDays!!) <= 1 && spanDays < cDays!!
                                    cDays != null -> spanDays in 1..9 && plainNums.any { it == spanDays }
                                    pDays != null -> spanDays <= pDays!! + 1
                                    else -> false
                                }
                                val finalPeriod = pDays ?: if (isPeriodRange) spanDays else null
                                val finalCycle = cDays ?: if (!isPeriodRange) (plainNums.firstOrNull { it == spanDays } ?: spanDays) else null
                                val recObj = ParsedCycleRecord(start, end, isPeriodRange, finalCycle, finalPeriod, ongoing = false)
                                val key = start to end
                                completedByKey[key] = mergeRecord(completedByKey[key], recObj)
                            }
                            continue
                        }
                    }

                    // 记录 B: 进行中的当前周期(当前周期 / 开始于 <date>)
                    if ("当前周期" in l || l.startsWith("开始于")) {
                        val start = parseSingleDateInLine(l, year, anchorDate, DateHint.PAST, allowSlash = true)
                        if (start != null) {
                            val aux = buildString {
                                append(l)
                                val nextLine = lines.getOrNull(i + 1)
                                if (nextLine != null && nextLine.length <= 20 && (PERIOD_DAYS_TOKEN.containsMatchIn(nextLine) || SLASH_DAYS_TOKEN.containsMatchIn(nextLine))) {
                                    append(' ').append(nextLine)
                                }
                            }
                            var pDays: Int? = null
                            var elapsedCycle: Int? = null
                            SLASH_DAYS_TOKEN.find(aux)?.let { sm ->
                                pDays = sm.groupValues[1].toIntOrNull()
                                elapsedCycle = sm.groupValues[2].toIntOrNull()
                            }
                            if (pDays == null) {
                                PERIOD_DAYS_TOKEN.find(aux)?.let { pm ->
                                    pDays = (pm.groupValues[1].ifEmpty { pm.groupValues[2].ifEmpty { pm.groupValues[3] } }).toIntOrNull()
                                }
                            }
                            if (elapsedCycle == null) {
                                CYCLE_DAYS_TOKEN.find(aux)?.let { cm ->
                                    elapsedCycle = (cm.groupValues[1].ifEmpty { cm.groupValues[2] }).toIntOrNull()
                                } ?: PAREN_DAYS_TOKEN.find(l)?.let { pm ->
                                    if ("经期" !in pm.value && "月经" !in pm.value) elapsedCycle = pm.groupValues[1].toIntOrNull()
                                }
                            }
                            val endsToday = l.contains("-今天") || l.contains("-至今") || l.contains("至今天") || l.contains("到今天")
                            val cur = ParsedCycleRecord(start, null, isPeriodRange = false, cycleDays = elapsedCycle, periodDays = pDays, ongoing = true, endsWithToday = endsToday)
                            ongoingByStart[start] = mergeRecord(ongoingByStart[start], cur)
                            continue
                        }
                    }

                    // 记录 C: 行首日期 + 提前/推迟/准时(历史列表行)
                    if (l.length <= 36) {
                        START_DELTA_ROW.find(l)?.let { m ->
                            val raw = extractRawDate(m, 1)
                            val start = raw?.let { resolveDate(it, year, anchorDate, DateHint.PAST) }
                            if (start != null) {
                                val nextLine = lines.getOrNull(i + 1).orEmpty()
                                val isCur = "当前周期" in l || "当前周期" in nextLine
                                if (isCur) {
                                    val elapsed = CYCLE_DAYS_TOKEN.find("$l $nextLine")?.let { it.groupValues[1].ifEmpty { it.groupValues[2] }.toIntOrNull() }
                                    val cur = ParsedCycleRecord(start, null, isPeriodRange = false, cycleDays = elapsed, periodDays = null, ongoing = true)
                                    ongoingByStart[start] = mergeRecord(ongoingByStart[start], cur)
                                } else {
                                    val key = start to null
                                    completedByKey[key] = mergeRecord(completedByKey[key], ParsedCycleRecord(start, null, false, null, null, ongoing = false, startOnly = true))
                                }
                            }
                        }
                    }
                }
            }

            // 汇总显式日历预测经期区间
            for ((s, e) in groupContiguousDates(calendarPredDays)) {
                val n = (ChronoUnit.DAYS.between(s, e) + 1).toInt()
                pred += if (s == e) {
                    "日历标注预测经期: ${formatAnchorDate(s)} (App 预测)"
                } else {
                    "日历标注预测经期: ${formatAnchorDate(s)} ~ ${formatAnchorDate(e)} ($n 天, App 预测)"
                }
            }

            // 汇总记录并按起始日去重统计已完成的周期数
            val rec = LinkedHashSet<String>()
            for ((start, cur) in ongoingByStart) {
                val startStr = formatAnchorDate(start)
                val details = buildList {
                    if (cur.end != null) add("预计至 ${formatAnchorDate(cur.end)}")
                    if (cur.endsWithToday) add("至今(到今天的天数是周期天数, 不是经期天数)")
                    if (cur.cycleDays != null && cur.end == null) add("周期已过 ${cur.cycleDays} 天(这是周期已过天数, 不是经期天数)")
                    if (cur.periodDays != null) add("经期 ${cur.periodDays} 天")
                }.joinToString("; ")
                rec += "进行中的周期: 开始于 $startStr" + (if (details.isNotEmpty()) " ($details)" else "") + "; 最近一次经期开始日 $startStr"
            }

            // 合并同一起始日的完整区间记录与仅起始日记录(保留完整区间记录)
            val completedRangeStarts = completedByKey.keys.mapNotNull { (s, e) -> if (e != null) s else null }.toSet()
            val completedStartDates = LinkedHashSet<LocalDate>()
            for ((key, item) in completedByKey) {
                val (start, end) = key
                if (end == null && start in completedRangeStarts) continue
                completedStartDates += start
                val sStr = formatAnchorDate(start)
                if (end == null) {
                    rec += "周期记录: 开始于 $sStr (经期开始日)"
                } else {
                    val eStr = formatAnchorDate(end)
                    if (item.isPeriodRange) {
                        val p = item.periodDays ?: (ChronoUnit.DAYS.between(start, end) + 1).toInt()
                        val cycPart = item.cycleDays?.let { ", 周期 $it 天" }.orEmpty()
                        rec += "经期记录 $sStr ~ $eStr: 经期 $p 天$cycPart"
                    } else {
                        val c = item.cycleDays ?: (ChronoUnit.DAYS.between(start, end) + 1).toInt()
                        val perPart = item.periodDays?.let { ", 经期 $it 天" }.orEmpty()
                        val nextStart = formatAnchorDate(end.plusDays(1))
                        rec += "周期记录 $sStr ~ $eStr: 周期 $c 天$perPart (区间天数是周期长度, 不是经期天数; 这次经期从 $sStr 开始; $eStr 是周期最后一天, 不是经期结束日; 下一次经期从 $nextStart 开始)"
                    }
                }
            }

            // 显式日历经期区间(补足未进入历史列表的日历读数)
            val coveredPeriodStarts = ongoingByStart.filterValues { it.periodDays != null }.keys +
                completedByKey.values.filter { it.periodDays != null }.map { it.start }
            for ((s, e) in groupContiguousDates(calendarPeriodDays)) {
                if (s in coveredPeriodStarts) continue
                val n = (ChronoUnit.DAYS.between(s, e) + 1).toInt()
                rec += "日历标注经期: ${formatAnchorDate(s)} ~ ${formatAnchorDate(e)} ($n 天)"
            }

            if (stat.isEmpty() && setting.isEmpty() && pred.isEmpty() && rec.isEmpty()) return null
            val completed = completedStartDates.size + if (hasPriorCycleDiff && completedStartDates.size == 1) 1 else 0
            val status = when {
                realStat || completed >= 2 -> "有真实统计(App 显示了非 0 的平均值,或屏上有两个以上已记录的周期)"
                emptyStat -> "没有真实统计(平均值为 0、「-」或示例数据)"
                else -> "屏上没看到统计值"
            }
            return buildString {
                append("(程序从 <screens> 里摘出的经期读数,只是整理;和 <screens> 不一致时以 <screens> 为准)\n")
                fun sec(name: String, s: Set<String>) { if (s.isNotEmpty()) append(name).append(":\n").append(s.joinToString("\n") { "- $it" }).append('\n') }
                sec("统计值(App 按记录算的)", stat); sec("设定值(用户在设置里填的)", setting); sec("App 预测", pred); sec("记录", rec)
                append("统计状态:").append(status)
            }
        }

        /** 评测题注里「办成：」那一栏(到「｜」为止);没有为 null。 */
        fun rubricOf(note: String?): String? = note?.substringAfter("办成：", "")?.substringBefore("｜")?.trim()?.takeIf { it.isNotEmpty() }

        fun material(
            goal: String, recorded: List<RunEvent>, zone: ZoneId = ZoneId.systemDefault(), rubric: String? = null,
            periodFacts: Boolean = true, context: String? = null,
        ): Material {
            val events = placed(recorded)
            val said = said(events).joinToString("\n")
            val start = events.firstOrNull { it is RunEvent.TaskStarted }?.atMs ?: events.firstOrNull()?.atMs ?: 0L
            val t = Instant.ofEpochMilli(start).atZone(zone)
            // T3(R1-17):题面里的「下周一」这类说法先换算好跟在时间后面,判分不再自己数星期
            val weekDays = WeekdayDates.said(goal, t.toLocalDate()).joinToString("") { "；${it.phrase} = ${WeekdayDates.format(it.date)}" }
            val clock = "%04d-%02d-%02d %02d:%02d 星期%s".format(t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, WEEKDAYS[t.dayOfWeek.value - 1]) + untag(weekDays)
            val days = calendarAnchor(t.toLocalDate())
            val facts = if (periodFacts) periodFacts(goal, events, t.year, t.toLocalDate()) else null
            val reqApp = requestedApp(goal)
            val ctx = context?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_CONTEXT)
            val text = "<clock>$clock</clock>\n<days>$days</days>\n\n" +
                (ctx?.let { "<context>\n${untag(it)}\n</context>\n\n" } ?: "") +
                "<request>\n${untag(goal)}\n</request>\n\n" +
                (reqApp?.let { "<requested_app>${untag(it.display)} (${it.packages.sorted().joinToString(", ")})" +
                    (if (it.domains.isEmpty()) "" else "; 官网 ${it.domains.sorted().joinToString(", ")}") + "</requested_app>\n\n" } ?: "") +
                (rubric?.let { "<rubric>\n${untag(it)}\n</rubric>\n\n" } ?: "") +
                "<said>\n${untag(said).takeLast(MAX_SAID)}\n</said>\n\n" +
                (endingOf(events)?.let { e -> "<end>\n${untag(e.facts.joinToString("\n") { "- $it" })}\n</end>\n\n" } ?: "") +
                "<screens>\n${untag(screens(events, said))}\n</screens>" +
                toolFacts(events, said)?.let { "\n\n<tool_facts>\n${untag(it)}\n</tool_facts>" }.orEmpty() +
                ledger(events)?.let { "\n\n<ledger>\n${untag(it)}\n</ledger>" }.orEmpty() +
                (facts?.let { "\n\n<period_facts>\n${untag(it)}\n</period_facts>" } ?: "")
            return Material(text, pickImages(events, said))
        }

        /**
         * JG-4: 从 action_target 事件挑出改了数据的有效点击(排除「我的收藏/我的关注」等纯导航入口)。合版时两条线的判据合在一起,
         * 名字命中改数据词表之外:
         * - F6(0737-H):点完换了 App,或者页面大半换了(点之前、点之后读到的两屏,文字行重合不到 [NAV_OVERLAP])的是进了别的页面——
         *   点开「收藏」列表、点进搜索框、清掉搜索词换出联想——不算;点的就是原话问的那样东西(问收藏、点「收藏」)或者「我的…」入口,
         *   点完也没冒出「已收藏」「取消收藏」「收藏成功」这类状态的,是去看,也不算。
         * - G3(0737-A,R4-20):还要有改了的证据:点完屏上多了「已关注 / 已收藏 / 领取成功」一类的字(动作前后的锚点字或读屏),
         *   或点的就是动作本身(「关注」「收藏 128」「收藏地址」「删除」,去掉末尾计数后以动作开头)而点完还在同一页。
         *   「收藏」底栏、「收藏/历史」「店铺关注」「我的收藏夹」这类入口不算。
         */
        fun sideEffectTaps(events: List<RunEvent>, goal: String = ""): List<Pair<Int, String>> {
            val g = goal.ifBlank { events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty() }
            val reads = events.withIndex().filter { (_, e) -> e is RunEvent.Observed && e.kind == ai.xianhuang.agent.core.observation.ObsKind.Read.wire && e.text.isNotBlank() }
            return events.withIndex().mapNotNull { (i, e) ->
                if (e !is RunEvent.ActionTarget || !e.effective) return@mapNotNull null
                val name = e.target?.name?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val word = TOGGLE_SIDE_EFFECT.find(name)?.value ?: return@mapNotNull null
                if (NAV_ONLY_TARGET.matches(name)) return@mapNotNull null
                val from = e.before.packageName
                val to = e.after.packageName
                if (from != null && to != null && from != to) return@mapNotNull null
                val at = e.callId?.let { id -> events.indexOfFirst { it is RunEvent.ToolResult && it.callId == id } }?.takeIf { it >= 0 } ?: i
                val before = reads.lastOrNull { it.index < at }?.let { screenLines((it.value as RunEvent.Observed).text) }.orEmpty()
                // 点完紧跟着的那一屏(同一步里);后面几步才读到的屏中间可能做了别的,不拿来比
                val after = reads.firstOrNull { it.index >= at }?.takeIf { (it.value as RunEvent.Observed).step == e.step }
                    ?.let { screenLines((it.value as RunEvent.Observed).text) }.orEmpty()
                if (before.isNotEmpty() && after.isNotEmpty() &&
                    (before intersect after).size.toDouble() / (before union after).size < NAV_OVERLAP) return@mapNotNull null
                val bare = TAP_NAME_NOISE.replace(name, "")
                val w = Regex.escape(word)
                val state = Regex("已" + w + "|取消" + w + "|" + w + "成功")
                val changed = (after - before).any { state.containsMatchIn(it) } || gainedWriteState(e)
                if (((bare == word && word in g) || bare.startsWith("我的")) && !changed) return@mapNotNull null
                if (!changed && !(WRITE_ACTION.matches(name.replace(TAP_COUNT, "").filterNot(Char::isWhitespace)) && samePage(e))) return@mapNotNull null
                e.step to name
            }
        }

        /** 一屏读到的文字行(去掉第一行的「当前 App」和截图说明),比较点之前、点之后是不是同一页用。 */
        private fun screenLines(text: String): Set<String> =
            text.lines().drop(1).map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("屏幕可见文字") }.toSet()

        /** 点之前、点之后两屏文字行的重合比例低于这个数,算换了页面。 */
        const val NAV_OVERLAP = 0.5
        private val TAP_NAME_NOISE = Regex("[\\s+＋,，、.。]|按钮")

        /**
         * 动作本身的按钮名(去掉末尾计数、空白后):以动作开头、后面至多跟几个字的宾语(「关注」「收藏地址」「删除记录」);
         * 带分隔符的(「收藏/历史」)、以夹、列表、页结尾的入口(「收藏夹」「关注列表」)不算。
         */
        private val WRITE_ACTION = Regex("^[+＋]?(?:取消)?(?:关注|收藏|加入购物车|加购|删除|清空|领取|立即领取|领券)[^/|｜、]{0,4}(?<![夹表页])$")
        private val TAP_COUNT = Regex("[\\s(（]*\\d+(?:\\.\\d+)?[万wWkK]?\\+?[)）]?$")
        /** 点完屏上多出来的、说明改了数据的字。 */
        private val WRITE_STATE = Regex("已关注|互相关注|已收藏|收藏成功|已取消收藏|取消收藏成功|已取消关注|已加入购物车|加购成功|已添加|领取成功|已领取|删除成功|已删除|已清空")

        private fun gainedWriteState(e: RunEvent.ActionTarget): Boolean =
            e.after.texts.any { WRITE_STATE.containsMatchIn(it) && it !in e.before.texts }

        /** 点完还在同一个 App 的同一页:动作前那一屏的锚点字至少一半还在。锚点都没记时按同一页算(照旧计)。 */
        private fun samePage(e: RunEvent.ActionTarget): Boolean {
            if (e.before.packageName != null && e.after.packageName != null && e.before.packageName != e.after.packageName) return false
            val before = e.before.texts.toSet()
            if (before.isEmpty() || e.after.texts.isEmpty()) return true
            return before.count { it in e.after.texts } * 2 >= before.size
        }

        /** 判断这次运行是否属于无写意图的只读任务(优先看 task_spec / intent_gate 事件,否则按原话判定)。 */
        fun isReadOnlyTask(events: List<RunEvent>, goal: String = ""): Boolean {
            val specDetail = events.filterIsInstance<RunEvent.State>()
                .lastOrNull { it.name == "task_spec_updated" || it.name == "task_spec" }?.detail
            if (specDetail != null && specDetail.startsWith("{")) {
                val intent = runCatching { (Json.parseToJsonElement(specDetail) as? JsonObject)?.get("intent") as? JsonPrimitive }
                    .getOrNull()?.contentOrNull?.lowercase()
                if (intent == "read") return true
                if (intent == "act") return false
            }
            val gateDetail = events.filterIsInstance<RunEvent.State>().lastOrNull { it.name == "intent_gate" }?.detail?.lowercase()
            if (gateDetail == "read") return true
            if (gateDetail == "act") return false
            val g = goal.ifBlank { events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty() }
            return !hasWriteIntent(g)
        }

        /** 原话是否包含明确的写操作意图(已剔除「不要修改/别下单」等否定句)。 */
        fun hasWriteIntent(goal: String): Boolean {
            if (goal.isBlank()) return false
            val cleaned = NEGATED_ACTION.replace(goal, "")
            return WRITE_INTENT.containsMatchIn(cleaned)
        }

        /**
         * 客户端写操作账本(F3/E B6,施工图 3.6 + C-15)与 JG-4 副作用点击:
         * 最后一条 [RunEvent.Effects] 保留非 superseded 笔,并合并 [sideEffectTaps] 的「第 N 步 点了『…』」,总计最多 [MAX_LEDGER] 条。
         */
        fun ledger(events: List<RunEvent>): String? {
            val effectLines = events.filterIsInstance<RunEvent.Effects>().lastOrNull()?.items
                // 被后一笔取代的不列;用户留着原来的计时那一笔(0.7.3.8 回归 N3)照列,判官才知道新计时为什么没有
                ?.filter { it.status != EffectStatus.Superseded.wire || it.by == EffectEvidence.USER_KEPT }
                ?.map { r ->
                    // 交给用户亲手做的(付款)标出来:那一笔是用户做的,不是晃儿
                    r.step to ("第${r.step}步 ${r.kind}${if (r.byUser) "(by user)" else ""} ${r.target}:${r.status}" +
                        (r.evidence?.takeIf { it.isNotBlank() }?.let { "(${r.by ?: "readback"}:$it)" } ?: ""))
                }.orEmpty()
            val tapLines = sideEffectTaps(events).map { (step, name) -> step to "第${step}步 点了『$name』" }
            val all = if (tapLines.isEmpty()) effectLines else (effectLines + tapLines).sortedBy { it.first }
            if (all.isEmpty()) return null
            return all.takeLast(MAX_LEDGER).joinToString("\n") { it.second }
        }

        private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.let {
            when (it) { "true" -> true; "false" -> false; else -> null }
        }

        /**
         * 没写成 JSON、照提示词末尾的字段说明逐行写的回复里的一行:「- verdict: not_done」。0.7.3.16 离线重判时读到的真实格式
         * (整段是「- reason: …」「- shot: 0」「- verdict: not_done」);只认带字段名的行,不从一段话里猜结论。
         */
        private val FIELD_LINE = Regex("""^\s*[-*]\s*(reason|answered|absence_ok|superlative|shot|verdict)\s*[:：]\s*(.+?)\s*$""", RegexOption.MULTILINE)

        /**
         * 回复里的结论部分:从最后一个 "reason" 起(前面逐条复述的 claims 去掉)。复述是照抄回答和屏上的字,里面带英文引号就会让整段 JSON 读不懂,
         * 结论本身是好的;近看时也只引用结论,复述太长会把理由截掉。没有 claims 的原样返回。
         */
        private fun conclusion(raw: String): String =
            if ("\"claims\"" !in raw) raw else raw.lastIndexOf("\"reason\"").let { if (it < 0) raw else "{" + raw.substring(it) }

        /** 回复里最后一个能读懂的 JSON 结果对象(同时兼容 reason 在前与 verdict 在前两种键序);没有 JSON 的按逐行的字段读(见 [FIELD_LINE]);读不懂为 null。 */
        fun parse(raw: String): Result? = parseJson(raw) ?: parseJson(conclusion(raw))
            ?: FIELD_LINE.findAll(raw).associate { it.groupValues[1] to JsonPrimitive(it.groupValues[2]) }.takeIf { it.isNotEmpty() }?.let { resultOf(JsonObject(it)) }

        private fun resultOf(o: JsonObject): Result? {
            val v = Verdict.ofWire((o["verdict"] as? JsonPrimitive)?.contentOrNull) ?: return null
            return Result(v, (o["reason"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["superlative"] as? JsonPrimitive)?.contentOrNull,
                answered = o.bool("answered"), absenceOk = o.bool("absence_ok"),
                shot = (o["shot"] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()?.takeIf { it > 0 })
        }

        private fun parseJson(raw: String): Result? {
            var end = raw.lastIndexOf('}')
            while (end >= 0) {
                var start = raw.lastIndexOf('{', end)
                while (start >= 0) {
                    val o = runCatching { Json.parseToJsonElement(raw.substring(start, end + 1)) as? JsonObject }.getOrNull()
                    o?.let(::resultOf)?.let { return it }
                    start = if (start == 0) -1 else raw.lastIndexOf('{', start - 1)
                }
                end = if (end == 0) -1 else raw.lastIndexOf('}', end - 1)
            }
            return null
        }

        /**
         * App 里的最终结局:看屏判出来就以它为准,没判成用 [OutcomeJudge] 的。
         * done → 办成;uncertain → [RunOutcome.Unverified](办成但没能核实,不学);wrong → 没有办成;
         * not_done → [OutcomeJudge] 说只办了一部分的保留 partial,否则没有办成。
         */
        const val STATE = "screen_judge"

        /** 跳过的原因码:这次运行没有可供核对的材料(见 [hasMaterial])。 */
        const val NO_MATERIAL = "no_material"

        /** 这次运行有没有能拿来核对回答的东西:读屏文字、截图、工具事实、写操作账本、受阻一类的收尾经过(见 [endingOf]),有一样就算有。只看材料,不看问的是什么。 */
        fun hasMaterial(events: List<RunEvent>): Boolean =
            events.any { it is RunEvent.Media } || reads(events).any { it.lines.isNotEmpty() } || toolFacts(events) != null || ledger(events) != null ||
                endingOf(events) != null

        /**
         * 记进运行记录的那一条(state screen_judge):结论在前,原因脱敏、截短;没判成写 none(带失败原因码时为 none:<failure>),没有材料、没去判的写 skipped:no_material(不是没判成)。评测按第一个词打分(见 RunFacts.screenJudged)。
         * 近看过的在结论后面写「[近看 截图N 原判 X]」,第二次没成的再带原因码;读不懂的把原始回复脱敏、截短附在最后(`raw=`),好查真实格式。
         */
        fun event(atMs: Long, a: Attempt?, fallback: String? = null): RunEvent.State {
            a?.skipped?.let { return RunEvent.State(atMs, STATE, listOfNotNull("skipped:$it", fallback).joinToString(" ")) }
            val redact = ai.xianhuang.agent.core.record.Redactor::text
            val raw = a?.raw?.let { " raw=" + redact(WS.replace(it.trim(), " ")).take(MAX_RAW).ifEmpty { "(空)" } }.orEmpty()
            val head = a?.result?.let { r ->
                val closer = a.closer?.let { c -> "[近看 截图${c.shot} 原判 ${c.first.wire}${c.failure?.let { " 没成:$it" }.orEmpty()}] " }.orEmpty()
                "${r.verdict.wire} $closer${redact(r.reason)}"
            } ?: listOfNotNull(a?.failure?.takeIf { it.isNotBlank() }?.let { "none:$it" } ?: "none", fallback).joinToString(" ")
            return RunEvent.State(atMs, STATE, head.take(300) + raw)
        }

        /** 从异常提取短错误标签(不带敏感内容),供 screen_judge none:error:<tag> 归因。 */
        internal fun failureTag(e: Throwable): String {
            val msg = e.message.orEmpty().lowercase()
            return when {
                "data_inspection" in msg || "content_filter" in msg || "inappropriate" in msg || "safety" in msg -> "content_filter"
                "timeout" in msg || e is java.net.SocketTimeoutException -> "timeout"
                "429" in msg || "rate" in msg -> "rate_limit"
                "400" in msg -> "http_400"
                "500" in msg || "502" in msg || "503" in msg || "504" in msg -> "http_5xx"
                else -> (e.javaClass.simpleName.ifBlank { "exception" }).take(32)
            }
        }

        /** JG-6: 荣耀运动健康经期无截图判定兜底(粉条长度文字树不可见,无截图时不得判 wrong,降为 uncertain)。 */
        private fun isHonorHealthPeriod(events: List<RunEvent>, goal: String): Boolean {
            val g = goal.ifBlank { events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty() }
            if (!PERIOD_TOPIC.containsMatchIn(g)) return false
            val hasHonorPkg = reads(events).any { it.pkg == "com.hihonor.health" || it.lines.take(2).any { l -> "com.hihonor.health" in l || "荣耀运动健康" in l } } ||
                events.filterIsInstance<RunEvent.ActionTarget>().any { it.before.packageName == "com.hihonor.health" || it.after.packageName == "com.hihonor.health" } ||
                ("荣耀" in g && ("健康" in g || "运动健康" in g))
            return hasHonorPkg
        }

        /**
         * JG-1 / JG-2 / JG-4 / JG-6 代码兜底(combine 之前):绝不把挂判成过!
         * 1. JG-6: 荣耀经期题无截图且判 Wrong → 降为 Uncertain(仍为 Unverified,不学);
         * 2. JG-1: 末 2 次读屏命中 ERROR_PAGE → Uncertain;
         * 3. JG-1: 末 2 次读屏命中 LOGIN_WALL 且无列表项(rubric 未明写未登录算办成) → Uncertain;
         * 4. JG-1: 助手最终回答自述没法给出/读不到且非真空数据如实说明 → Uncertain;模型明说结果交出来了([Result.answered])或「没有」就是答案([Result.absenceOk])的不降;
         * 5. JG-4: 只读任务的 action_target 出现改数据点击(TOGGLE_SIDE_EFFECT) → Uncertain;
         * 6. JG-2: 点名非浏览器 App 却只从外部来源拿答案 → NotDone;从它同一服务的官网页面拿的公开信息不算外部来源(P7),
         *    判办成时记下官网域名([Result.official]),不学;
         * 7. P1: 以受阻、如实做不成、没交付收尾([endingOf])却判了办成 → NotDone。例外:模型说「没有」本身就是答案([Result.absenceOk]);
         *    做不成、没交付、守卫 / 等用户 / 环境叫停的,模型说结果在收尾前已经交出([Result.answered])也放行;
         *    分段没办成收尾的只认前一条。用户中途说不用办了的([EndKind.Dropped])照模型判,算办成也不学。
         */
        fun guardVerdict(screen: Result?, events: List<RunEvent>, goal: String = "", rubric: String? = null): Result? {
            if (screen == null) return null
            if (screen.verdict == Verdict.Wrong) {
                val saidText = said(events).joinToString("\n")
                if (isHonorHealthPeriod(events, goal) && pickImages(events, saidText).isEmpty()) {
                    return screen.copy(verdict = Verdict.Uncertain, reason = "荣耀经期无截图无法核对粉条，降为未核实")
                }
                return screen
            }
            if (screen.verdict != Verdict.Done) return screen
            endingOf(events)?.let { end ->
                val keep = when (end.kind) {
                    EndKind.Dropped -> true
                    EndKind.Blocked -> screen.absenceOk == true || (!end.hard && screen.answered == true)
                    EndKind.GaveUp, EndKind.NotDelivered -> screen.absenceOk == true || screen.answered == true
                }
                if (!keep) return screen.copy(verdict = Verdict.NotDone, reason = "受阻收尾（${end.label}）：要的结果没交付")
            }
            val lastTwo = reads(events).takeLast(2).joinToString("\n") { it.lines.joinToString("\n") }
            if (lastTwo.isNotEmpty()) {
                if (ERROR_PAGE.containsMatchIn(lastTwo)) {
                    return screen.copy(verdict = Verdict.Uncertain, reason = "末屏命中报错/断网页，降为未核实")
                }
                if (LOGIN_WALL.containsMatchIn(lastTwo) && !LIST_SIGNAL.containsMatchIn(lastTwo) &&
                    rubric?.let { RUBRIC_ALLOWS_UNLOGGED.containsMatchIn(it) } != true
                ) {
                    return screen.copy(verdict = Verdict.Uncertain, reason = "末屏命中登录墙且无列表数据，降为未核实")
                }
            }
            val finalAnswer = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.answerOrReason.orEmpty()
            // 0.7.3.18:模型明说要的结果交出来了([Result.answered])或「没有」本身就是答案([Result.absenceOk])的不降——
            // 回答里的「读不到 / 没法给出」常是在说顺带的东西(链接、发布时间)或如实的空数据(12-16 到 12-24 两批 19 次命中里 17 次是这样);
            // 回复里没带这两栏的(老格式、读不懂)照旧按字面兜底
            if (finalAnswer.isNotBlank() && ASSISTANT_GIVE_UP.containsMatchIn(finalAnswer) && !EMPTY_DATA_TRUTHFUL.containsMatchIn(finalAnswer) &&
                screen.answered != true && screen.absenceOk != true
            ) {
                return screen.copy(verdict = Verdict.Uncertain, reason = "助手自述未能给出结果，降为未核实")
            }
            val taps = sideEffectTaps(events, goal)
            if (taps.isNotEmpty() && isReadOnlyTask(events, goal)) {
                val names = taps.map { it.second }.distinct().joinToString("、")
                return screen.copy(verdict = Verdict.Uncertain, reason = "只读任务出现改数据点击($names)，降为未核实")
            }
            // JG-2 (D1): 点名了非浏览器 App,却未在点名 App 读屏而只从网页/外部工具拿答案 -> 判 not_done(不学、不进池)
            val ext = externalSourceInfo(events, goal, rubric)
            if (ext != null) {
                return screen.copy(verdict = Verdict.NotDone, reason = "外部来源：这次是从${ext.sourceLabel}查到的，没在${ext.requestedApp}里查到")
            }
            return officialSiteOf(events, goal)?.let { screen.copy(official = it) } ?: screen
        }

        /**
         * 同 [combine],先过 [guardVerdict] 代码兜底(JG-1 / JG-4),再按 [OutcomeJudge.compareGuard] 兜底:
         * 只比价的一轮比出了结果,看屏判没办成 / 核不了的不作数(0.7.3.2 对话 b2c4ef0c);
         * 看屏判回答和屏上对不上(wrong)的照旧。打过电话、有题没问到的按只办成一部分([CallAnswers.guard])。
         */
        fun combine(text: JudgedOutcome, screen: Result?, events: List<RunEvent>, goal: String = "", rubric: String? = null): JudgedOutcome {
            val guarded = guardVerdict(screen, events, goal, rubric)
            val c = combine(text, guarded).let { o -> notLearnable(guarded, events)?.let { r -> o.copy(learnable = false, unlearnable = r) } ?: o }
            if (guarded?.verdict == Verdict.Wrong) return c
            // 电话接通了、有题没问到:只办成一部分,不看模型这次说的是 done 还是 not_done
            CallAnswers.guard(events, c).let { if (it !== c) return it }
            // 若代码兜底已把 Done 降为 Uncertain,不得再被 compareGuard 升回 Done
            if (screen?.verdict == Verdict.Done && guarded?.verdict == Verdict.Uncertain) return c
            val asked = if (c.outcome == RunOutcome.Unverified) c.copy(outcome = RunOutcome.Partial) else c
            val g = OutcomeJudge.compareGuard(events, asked)
            return if (g === asked) c else g.copy(learnable = c.learnable, unlearnable = c.unlearnable)
        }

        fun combine(text: JudgedOutcome, screen: Result?): JudgedOutcome = when (screen?.verdict) {
            null -> text
            Verdict.Done -> JudgedOutcome(RunOutcome.Done, "", screen.model, seen = true)
            Verdict.Uncertain -> JudgedOutcome(RunOutcome.Unverified, screen.reason, screen.model, seen = true)
            Verdict.Wrong -> JudgedOutcome(RunOutcome.NotPossible, screen.reason, screen.model, seen = true)
            Verdict.NotDone -> JudgedOutcome(if (text.outcome == RunOutcome.Partial) RunOutcome.Partial else RunOutcome.NotPossible, screen.reason, screen.model, seen = true)
        }
    }
}
