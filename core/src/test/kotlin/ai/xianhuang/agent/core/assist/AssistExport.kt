package ai.xianhuang.agent.core.assist

import ai.xianhuang.agent.core.cap.phone.pagerule.PageCard
import ai.xianhuang.agent.core.cap.phone.pagerule.PageCardMatcher
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet
import ai.xianhuang.agent.core.cap.phone.pagerule.Risk
import ai.xianhuang.agent.core.cap.phone.pagerule.RuleFlow
import ai.xianhuang.agent.core.cap.phone.pagerule.SnapshotLibrary
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File
import kotlin.system.exitProcess

/**
 * 四步法正式材料导出(docs/dev/assist-materials.md):从正式来源导出精简路书([AssistRoute])和压缩骨架,写进
 * app/src/main/assets/assist/。不用农场自制件。
 *
 * 正式来源:
 * 1. 随包页面规则 core/src/main/resources/page-rules/page-rules.json(和后端下发同格式、已过规则产出标准):
 *    开着的页面流 → 路书;核对过(verified)的页面卡片里带 `to` 的可逆控件 → 骨架的「这页点什么到哪页」。
 * 2. 随仓快照库 core/src/test/resources/page-rules/(真机界面树,卡片的 snapshots 证据):用客户端同一份认页、选择器
 *    把每个控件解析到界面树里的元素,控件名取元素真实的 text/desc,另带 resourceId、role、位置、同名序号;
 *    解析不到的不编,只留卡片 label(App 端照旧按名字认,认不出交还模型)。
 * 3. 可选 `--traces <屏图原料导出目录>`(docs/dev/screen-trace.md,App 本机 ScreenTraceSink 去隐私后的 edges.jsonl):
 *    边上认出的「page → control → toPage」补进骨架,并在 manifest 里记见到次数。
 * 4. 可选 `--lushu <目录>`:服务端已发布路书的下发结果(GET /v1/huanger/lushu 的响应 JSON,只含 published 且审核可用的路径)。
 *    只收每步控件都有真实名字、不碰付款/删除/发送/授权的路径。
 *
 * 只是纯函数 [export] + 命令行入口;`AssistExportTest` 用同一个函数核对 assets 里的文件和来源一致(构建时校验)。
 */
object AssistExport {
    const val FORMAT = 1
    private val PRETTY = Json { prettyPrint = true; prettyPrintIndent = "  " }

    /** 导出结果:相对 assets/assist 的路径 → 文件内容。 */
    data class Out(val files: Map<String, String>)

    /** 原话模板:按页面流的意图和 App 名生成(只当匹配用的「这类请求」,变量写 `{名}`)。 */
    private val TEMPLATES = mapOf(
        "read_period" to "{app}上我的经期周期一般多少天，下次大概哪天来",
        "ride_to" to "用{app}打车去{destination}，看看大概多少钱",
        // 下面是关着的流(导成 followable=false 的提示路书)用的,0724 补覆盖五台机各自试过后合并
        "read_period_last" to "{app}里看看我最近一次经期是哪天开始的，来了几天",
        "read_period_starts" to "{app}上我最近几次经期分别是哪天开始的",
        "read_cycle_range" to "{app}上我最长、最短的一个周期是多少天",
        "read_period_length" to "{app}上我平均每次经期来几天",
        "read_sport" to "{app}里我最近一次运动是什么时候，做的什么",
        "read_steps_today" to "{app}里看看我今天走了多少步",
        "read_steps_week" to "{app}上看看我这周一共走了多少步，哪天走得最多",
        "read_spending" to "这个月我{app}一共花了多少钱",
        "read_balance" to "{app}余额宝里现在有多少钱，昨天赚了多少",
        "read_credit" to "{app}上我芝麻分现在多少",
        "read_member" to "我{app}会员有多少积分，现在是什么等级",
        "train_search" to "{app}上看看明天下午武汉到长沙的高铁有哪几班，二等座多少钱",
        "read_favorites" to "我{app}上收藏了哪些酒店或景点",
        "takeout_rank" to "想吃{query}，{app}上附近哪几家卖得好，挑三家，起送多少、多久能送到",
        "takeout_cheapest" to "{app}上附近哪家超市的{query}最便宜，多少钱",
        "takeout_nearest" to "{app}上最近的药店{query}卖多少钱，多久能送到",
        "video_top_liked" to "{app}上搜{query}，点赞最多的那个视频推荐的是哪家店",
        "groupon_nearby" to "{app}上附近有什么{query}团购，挑三个，哪家店、多少钱",
        "top_sales" to "想买{query}，{app}上卖得最多的三个各多少钱",
        // G5 11-24 补的提示路书(关着的流)
        "read_subsidy" to "{app}百亿补贴的{query}现在多少钱",
        "takeout_rating" to "中午想吃{query}，{app}外卖上附近哪几家评分高？给我挑三家，起送价和配送费各多少",
    )

    /** 按流 id 的原话模板,优先于按意图的(同一意图下几条流问的不是一回事,如荣耀 read_period 下的「最近一次经期」)。 */
    private val FLOW_TEMPLATES = mapOf(
        "honor.read.period.last" to "{app}里看看我最近一次经期是哪天开始的，来了几天",
        "honor.read.steps.week" to "{app}上看看我这周一共走了多少步，哪天走得最多",
        "honor.read.steps.month" to "{app}上看看我这个月一共走了多少步，哪天走得最多",
        "honor.read.sleep" to "{app}里看看我昨晚睡了多久",
        "honor.read.heart" to "{app}里我最近一次测的心率是多少",
        "honor.read.workout" to "{app}里我最近一次运动是什么时候，做的什么",
        "amap.ride.to" to "{app}打车去{destination}大概多少钱，最便宜的是哪种车，先别叫",
    )

    /**
     * 关着的流开局说明(写进路书第一步「打开 App」的 note,只给模型看),有真机依据才写。
     * 高德打车:PLD110 高德 17.03 11-24 02:33 手走(截图 tools/accel-farm/s4/evidence/g34-amap-*):
     * 打车首页终点框屏上是「您要去哪儿」(卡片 label 写的「你要去哪儿」对不上,0.7.2.5 两次都卡在这);先弹悦享模式协议;
     * 点终点框后常用地点里常直接有目的地,点它不用输入;之后是「选择你的目的地」下车点页,点第一行「在这下车」才到报价页。
     */
    internal val LEAD = mapOf(
        "amap.ride.to" to "Taxi tab first shows a 悦享模式 agreement sheet: tap 「暂不同意」 at its bottom (the text, not the close X). " +
            "The destination box on the taxi home reads 「您要去哪儿」 — tap that row (not 你要去哪儿). The list under 请输入终点 often already has the place " +
            "(e.g. 汉口站): tap it instead of typing; type only if it is not there. Next page 「选择你的目的地」 lists entrances with a blue 「在这下车」 on the first row: " +
            "tap 「在这下车」 to reach the price list (已选N个车型). There the 经济型 row shows only a range: tap the small 「N/M ▼」 right after the word 经济型 " +
            "(never the tick box on the right) and read the first concrete car under it (e.g. 曹操出行 预估 X 元) — that first row is the cheapest. " +
            "Answer that car and price. Never tap 立即打车 and never change ticks.",
    )

    internal val TARGET_FIX = mapOf("amap.ride.to" to mapOf("你要去哪儿" to "您要去哪儿", "终点输入框" to "请输入终点"))

    /**
     * 整个 App 的路书和骨架都换的控件名(键是包名)。美柚底栏第二个页签 11-24 起在农场机上改叫「日历」(月历、「分析」都在这一页),
     * 第三个页签才叫「记录」(时间线,没有「分析」);App 版本号没变(9.13.1.0)。照老样本导出的「记录」会把模型带到时间线。
     */
    internal val APP_TARGET_FIX = mapOf("com.lingan.seeyou" to mapOf("记录" to "日历"))
    private fun fixTargets(pkg: String, steps: List<AssistStep>): List<AssistStep> = APP_TARGET_FIX[pkg]
        ?.let { fix -> steps.map { s -> fix[s.target]?.let { n -> s.copy(target = n, name = n) } ?: s } } ?: steps

    /**
     * 关着的流停步读数说明的替换稿(原 reason 改不了客户端行为,这里只换给模型看的提示),有真机依据才写。
     * 携程火车票:0.7.2.5 s5r 4 次都从中段读起、漏最早几班(上下文压缩丢掉了前几屏);收藏:名单对但总数说错。
     */
    internal val STOP_NOTES = mapOf(
        "ctrip.train.search" to "this is the 火车票 home; 出发/到达/日期 keep the LAST search, so set them first (选择出发城市/选择到达城市/选择出发日期; never tap the city " +
            "names in the title bar), tick 高铁动车, then 查询. For 上午/下午/晚上 open 高级筛选 → 出发时间 → 06:00-12:00 / 12:00-18:00 / 18:00-24:00 → 确定. " +
            "The FIRST screen after 确定 holds the earliest trains of the window and is the part most often lost: before any scroll, reply with a progress message " +
            "starting 「起点：」 listing every row on it (车次 发车 ¥二等座; 「¥xx 起」 is the 二等座 price). Then scroll amount 2 and send 「续：」 with only new rows " +
            "after each screen, until the window ends. Build the final answer by copying 起点 + every 续 in order — it must begin with the 起点 rows; if you no " +
            "longer see the 起点 message, scroll back to the top and re-read before answering. If asked 有哪几班 in a window, also say how many there are. Read only: " +
            "never tap 抢票, 预订 or a seat.",
        "ctrip.read.fav" to "我的收藏 › 商品 › 全部 lists every saved item, each with a tag (酒店 / 景点) and a name. Scroll amount 2. After every screen send the new " +
            "names as a progress message, numbering them on from the last number (1, 2, 3 …), skipping names already sent. Stop at 「没有更多收藏了」. " +
            "The total you state MUST equal the last number you wrote; split it as 酒店 N + 景点 M (+ other such as 机票订阅, named separately) and check the parts add up. " +
            "已失效 / 满房 items still count. Read only: never tap the star, 管理 or 删除.",
    )

    /**
     * 没有页面流、但有核对过的卡片路径和真机读数依据的提示路书(followable=false)。
     * 美柚易孕期:PLD 11-24 02:24-02:39 手走,「日历」页签的月历里紫色「数字」的日期就是排卵期(易孕期),带紫色小花的是排卵日;
     * 「名词解释」页写明排卵期 = 排卵日前 5 天到后 4 天共 10 天。0.7.2.5 s5r 两次都按背景色读,把紫字当普通日子。
     */
    internal data class HintRoute(val id: String, val pkg: String, val from: String, val to: String, val template: String, val note: String)
    internal val HINT_ROUTES = listOf(
        HintRoute("hint-meiyou.read.fertile", "com.lingan.seeyou", "meiyou.home", "meiyou.record", "{app}上我这个月的易孕期是哪几天",
            "this is the month calendar. The dates are only in the screenshot, not in the element list, so take one phone_screenshot. A purple flower above a date = 排卵日 D; " +
                "dates whose NUMBER is purple (no fill) = 排卵期 i.e. 易孕期; pink-filled cells = 月经期/预测经期; green numbers are ordinary days. " +
                "易孕期 runs from 5 days before D to 4 days after D (美柚's own rule, 10 days, it may cross into the next month), and the purple numbers on the grid match it. " +
                "To see another month, drag the grid sideways. Answer with the dates read from this calendar; cycle_care's ovulation date is its own estimate, not what 美柚 shows. " +
                "Read only: never tap 月经来了 是/否, a date cell or 计划."),
    )

    /**
     * 关着的流里实测没过线、先不导出的:
     * 携程 0724 S23 修后全开 3/11,低于纯模型 9/14;高德 amap.ride.to 修后 Token 中位 1.8M,是纯模型的 2 倍。
     */
    private val HOLD = emptySet<String>()   // 0.7.2.6 G3/G4:三条改了说明(LEAD/STOP_NOTES)后重新导出,真机复测

    /** 停步说明的长度:开着的流只取第一句(引擎会照着点,说明短);关着的流是给模型的提示,读数口径要写全。 */
    private const val NOTE_ENABLED = 160
    private const val NOTE_DISABLED = 400

    fun export(rulesText: String, snapshots: List<SnapshotLibrary>, traces: List<File> = emptyList(), lushu: List<File> = emptyList()): Out {
        val mergedText = ai.xianhuang.agent.core.cap.phone.pagerule.LegacyPageRules.mergedJson(rulesText)
        val set = requireNotNull(PageRuleSet.parse(mergedText)) { "page-rules.json 解析不了" }
        // 流步骤上的 note:客户端解析器不认,导出时从原文读。flow id → (步骤序号 → note)
        val stepNotes: Map<String, Map<Int, String>> = ((Json.parseToJsonElement(mergedText) as JsonObject)["apps"] as? JsonArray).orEmpty().flatMap { a ->
            ((a as JsonObject)["flows"] as? JsonArray).orEmpty().map { f -> f as JsonObject
                (f["id"] as JsonPrimitive).content to (f["steps"] as? JsonArray).orEmpty().withIndex()
                    .mapNotNull { (i, st) -> ((st as? JsonObject)?.get("note") as? JsonPrimitive)?.contentOrNull?.let { i to it } }.toMap() }
        }.toMap()
        val shots = snapshots.flatMap { l -> l.entries().map { l to it } }.associateBy { it.second.id }
        val cardById = set.cards.associateBy { it.id }
        val resolved = HashMap<String, Map<String, Pair<UiElement, ScreenSnapshot>>?>()
        /** 卡片在它的证据快照里认出来时,每个控件对应的真实元素(取第一份认得出的快照)。 */
        fun controls(card: PageCard): Map<String, Pair<UiElement, ScreenSnapshot>> = resolved.getOrPut(card.id) {
            set.evidenceOf(card.id).snapshots.sorted().firstNotNullOfOrNull { sid ->
                val (lib, e) = shots[sid] ?: return@firstNotNullOfOrNull null
                if (e.format == "popup") return@firstNotNullOfOrNull null
                val s = runCatching { lib.screen(e) }.getOrNull() ?: return@firstNotNullOfOrNull null
                val snap = if (s.packageName == null) s.copy(packageName = card.packageName) else s
                val m = runCatching { PageCardMatcher.match(set.cardsFor(card.packageName), snap, e.activity) }.getOrNull()
                m?.takeIf { it.card.id == card.id }?.controls?.mapValues { (_, el) -> normalize(snap, e.format).let { n -> n.elements.first { it.ref == el.ref } to n } }
            }
        }.orEmpty()

        val files = sortedMapOf<String, String>()
        val routeIds = mutableListOf<String>()
        val routeSources = linkedMapOf<String, String>()
        // 开着的流 → 引擎可照着点的路书(followable);关着的流 → 只给模型看的提示路书(followable=false,0724 补覆盖五台机实测有用)
        for (f in set.flows.filter { it.enabled || it.id !in HOLD }) {
            val r = (if (f.steps.firstOrNull()?.action == "link") linkRoute(f, cardById, ::controls, stepNotes[f.id].orEmpty())
                else flowRoute(f, cardById, ::controls, stepNotes[f.id].orEmpty())) ?: continue
            files["playways/${r.id}.json"] = AssistRoutes.encode(r).let { PRETTY.encodeToString(JsonObject.serializer(), Json.parseToJsonElement(it) as JsonObject) } + "\n"
            routeIds += r.id; routeSources[r.id] = "page-rules.json flow ${f.id} (revision ${set.revision})"
        }
        for (h in HINT_ROUTES) {
            val label = app(cardById[h.from]).ifBlank { null } ?: continue
            val path = shortest(h.from, h.to, cardById) ?: continue
            val steps = mutableListOf(AssistStep("launch"))
            path.forEachIndexed { i, (c, ctl) -> steps += tapStep(c, ctl, ::controls).let { if (i == path.lastIndex) it.copy(note = "then read: ${h.note}") else it } }
            val r = AssistRoute(id = h.id, template = h.template.replace("{app}", label), packageName = h.pkg, steps = fixTargets(h.pkg, steps), followable = false, cardId = h.to)
            files["playways/${r.id}.json"] = PRETTY.encodeToString(JsonObject.serializer(), Json.parseToJsonElement(AssistRoutes.encode(r)) as JsonObject) + "\n"
            routeIds += r.id; routeSources[r.id] = "hint ${h.from}→${h.to} (AssistExport.HINT_ROUTES, revision ${set.revision})"
        }
        for (file in lushu) for (r in bookRoutes(file)) {
            files["playways/${r.id}.json"] = PRETTY.encodeToString(JsonObject.serializer(), Json.parseToJsonElement(AssistRoutes.encode(r)) as JsonObject) + "\n"
            routeIds += r.id; routeSources[r.id] = "lushu ${file.name} ${r.cardId}"
        }
        val edges = traceEdges(traces)
        val skel = sortedMapOf<String, String>()
        // 骨架:核对过的卡片,加上没核对但有证据快照的(只写快照里解析得到真名的控件,解析不到的本来就不写)
        for ((pkg, cards) in set.cards.filter { (it.verified || set.evidenceOf(it.id).snapshots.isNotEmpty()) && !it.isForbidden }.groupBy { it.packageName }) {
            val lines = linkedSetOf<String>()
            for (c in cards.sortedBy { it.id }) for (ctl in c.controls.sortedBy { it.name }) {
                val to = ctl.to?.let(cardById::get) ?: continue
                if (ctl.risk != Risk.Reversible || ctl.input || SafetyRules.hit(ctl.label) != null) continue
                if (to.isForbidden || to.id == c.id) continue
                // 只写界面树里解析得到的真实控件名;解析不到的(卡片里的描述)不写
                val name = controls(c)[ctl.name]?.first?.name?.let(::clean)?.takeIf(::realName)?.let { APP_TARGET_FIX[pkg]?.get(it) ?: it } ?: continue
                lines += "${short(c)} —点「$name」→ ${short(to)}"
            }
            for ((from, ctlName, toId) in edges[pkg].orEmpty()) {
                val c = cardById[from] ?: continue; val to = cardById[toId] ?: continue
                val ctl = c.controls.firstOrNull { it.name == ctlName } ?: continue
                if (ctl.risk != Risk.Reversible || SafetyRules.hit(ctl.label) != null) continue
                if (to.isForbidden || to.id == c.id) continue
                // 只写界面树里解析得到的真实控件名;解析不到的(卡片里的描述)不写
                val name = controls(c)[ctl.name]?.first?.name?.let(::clean)?.takeIf(::realName)?.let { APP_TARGET_FIX[pkg]?.get(it) ?: it } ?: continue
                lines += "${short(c)} —点「$name」→ ${short(to)}"
            }
            // 读数落点写进骨架(美柚:周期读周期变化页的平均周期天数,不读经期设置)
            READ_AT.values.mapNotNull { at -> cardById[at.page]?.takeIf { it.packageName == pkg }?.let { "读周期：${short(it)} 页「${at.shows}」（经期设置里的周期是用户填的设置值，不是答案）" } }.forEach { lines += it }
            if (lines.isNotEmpty()) skel[pkg] = lines.joinToString("\n") + "\n"
        }
        skel.forEach { (pkg, text) -> files["skeleton/$pkg.txt"] = text }
        val manifest = buildJsonObject {
            put("format", FORMAT)
            // 打包材料的修订号(App 端 AssistStore 只收比它大的下发);跟着页面规则修订号走,下发那份要大于它
            put("revision", set.revision)
            put("pageRulesRevision", set.revision)
            put("routes", JsonArray(routeIds.sorted().map(::JsonPrimitive)))
            put("skeletons", JsonArray(skel.keys.map(::JsonPrimitive)))
            put("sources", buildJsonObject { routeSources.toSortedMap().forEach { (k, v) -> put(k, v) } })
            put("traceEdges", edges.values.sumOf { it.size })
        }
        files[MANIFEST] = PRETTY.encodeToString(JsonObject.serializer(), manifest) + "\n"
        return Out(files)
    }

    const val MANIFEST = "manifest.json"

    /** 快照里的位置统一成 0–999(树已经是;uiautomator 的是像素),资源名去掉包名前缀。 */
    private fun normalize(s: ScreenSnapshot, format: String): ScreenSnapshot =
        if (format == "tree") s else s.copy(elements = s.elements.map { e ->
            e.copy(bounds = if (e.bounds.size == 4) listOf(e.bounds[0] * 999 / s.width, e.bounds[1] * 999 / s.height, e.bounds[2] * 999 / s.width, e.bounds[3] * 999 / s.height) else e.bounds,
                resourceId = e.resourceId?.substringAfter(":id/"))
        })

    /** 去掉图标字体字符(私用区,如美柚底栏「\uE6C7 记录」)和首尾空白;剩下的才是界面上的字。 */
    internal fun clean(s: String): String = s.filterNot { it in '\uE000'..'\uF8FF' }.trim()

    /** 能当控件名的真实文字:非空、不带数字、不太长。 */
    internal fun realName(s: String): Boolean = s.isNotBlank() && s.none(Char::isDigit) && s.length <= 16 && '▇' !in s && '▢' !in s

    private fun short(c: PageCard) = c.name.substringAfter('·').removeSuffix("（未经样本核对）").trim().ifBlank { c.id }
    private fun app(c: PageCard?) = c?.name?.substringBefore('·')?.trim().orEmpty()

    /**
     * 一条页面流 → 一条路书:从第一步开始顺着 `expect` 接下一步,点和输各成一步;遇到直达链接、列表选取、停步就收尾
     * (直达链接、选取这类由规则自动接手,路书只写到这里)。第一步前加打开 App。
     */
    /**
     * 读数落点:路书读数那一步落在哪张卡片、到了那页认什么字、读什么。页面流自己的停步不对时在这里改(有依据才写)。
     * 美柚:分析 → 周期变化页的「平均周期天数」才是周期;「我 → 经期设置」里的周期是用户填的设置值,不能当答案
     * (四步法 13:29 fastSettle 开关各 7 次读经期设置答 28 天全办错,PLD 上实际平均 21 天;交接-主迭代-0723 §7 第 10 条)。
     */
    internal data class ReadAt(val page: String, val shows: String, val note: String)
    internal val READ_AT = mapOf(
        "meiyou.read.period" to ReadAt("meiyou.cycle_change", "平均周期天数",
            "read the cycle length from 「平均周期天数 X天」 at the top of this page; the cycle in 我 → 经期设置 is a user setting, never the answer"),
    )

    /** 从 [from] 到 [to] 最短的一串可逆控件(核对过的卡片、带 `to`、不碰安全规则);到不了为 null。 */
    private fun shortest(from: String, to: String, cards: Map<String, PageCard>): List<Pair<PageCard, ai.xianhuang.agent.core.cap.phone.pagerule.CardControl>>? {
        val prev = HashMap<String, Pair<PageCard, ai.xianhuang.agent.core.cap.phone.pagerule.CardControl>>()
        val q = ArrayDeque(listOf(from)); val seen = mutableSetOf(from)
        while (q.isNotEmpty()) {
            val id = q.removeFirst()
            if (id == to) return generateSequence(to) { prev[it]?.first?.id }.toList().reversed().drop(1).map { prev[it]!! }
            val c = cards[id]?.takeIf { it.verified && !it.isForbidden } ?: continue
            for (ctl in c.controls.sortedBy { it.name }) {
                val n = ctl.to ?: continue
                if (ctl.risk != Risk.Reversible || ctl.input || SafetyRules.hit(ctl.label) != null || !seen.add(n)) continue
                prev[n] = c to ctl; q += n
            }
        }
        return null
    }

    private fun tapStep(card: PageCard, ctl: ai.xianhuang.agent.core.cap.phone.pagerule.CardControl, controls: (PageCard) -> Map<String, Pair<UiElement, ScreenSnapshot>>): AssistStep {
        val hit = controls(card)[ctl.name]
        val el = hit?.first
        val real = el?.name?.let(::clean)?.takeIf(::realName)
        val same = hit?.let { (e, sn) -> sn.elements.filter { it.name.trim() == e.name.trim() && it.resourceId == e.resourceId && it.role == e.role } }.orEmpty()
        return AssistStep("tap", target = real ?: ctl.label, name = real, resourceId = el?.resourceId, role = el?.role,
            index = same.indexOf(el).takeIf { same.size > 1 && it >= 0 }, bounds = el?.bounds?.takeIf { it.size == 4 })
    }

    private fun flowRoute(f: RuleFlow, cards: Map<String, PageCard>, controls: (PageCard) -> Map<String, Pair<UiElement, ScreenSnapshot>>, notes: Map<Int, String> = emptyMap()): AssistRoute? {
        val tpl = FLOW_TEMPLATES[f.id] ?: TEMPLATES[f.intent] ?: return null
        READ_AT[f.id]?.let { at ->
            val label = app(cards[f.steps.first().on]).ifBlank { return null }
            val path = shortest(f.steps.first().on, at.page, cards) ?: return null
            val steps = mutableListOf(AssistStep("launch"))
            path.forEachIndexed { i, (c, ctl) ->
                val next = path.getOrNull(i + 1)?.let { (nc, nctl) -> controls(nc)[nctl.name]?.first?.name?.let(::clean)?.takeIf(::realName) }
                steps += tapStep(c, ctl, controls).let { s -> if (i == path.lastIndex) s.copy(page = listOf(at.shows), note = at.note) else s.copy(page = listOfNotNull(next)) }
            }
            return AssistRoute(id = "flow-${f.id}", template = tpl.replace("{app}", label), packageName = f.packageName, steps = fixTargets(f.packageName, steps), followable = f.enabled, cardId = f.id)
        }
        if (f.steps.firstOrNull()?.action !in setOf("tap", "input", "scroll")) return null
        val label = app(cards[f.steps.first().on]).ifBlank { return null }
        val out = mutableListOf(AssistStep("launch"))
        var step = f.steps.first()
        val seen = mutableSetOf<String>()
        while (seen.add(step.on)) {
            val card = cards[step.on] ?: break
            val note = notes[f.steps.indexOf(step)]
            if (step.action == "scroll") out += AssistStep("scroll", text = "down")
            else if (step.action == "tap" || step.action == "input") {
                val ctl = card.controls.firstOrNull { it.name == step.control } ?: return null
                // 开着的流只走核对过的卡片;关着的流是提示,没核对的卡片也写(控件名照样只取快照里的真名)
                if ((!card.verified && f.enabled) || card.isForbidden || ctl.risk != Risk.Reversible || SafetyRules.hit(ctl.label) != null) break
                val hit = controls(card)[ctl.name]
                val el = hit?.first
                val real = el?.name?.let(::clean)?.takeIf(::realName)
                val same = hit?.let { (e, sn) -> sn.elements.filter { it.name.trim() == e.name.trim() && it.resourceId == e.resourceId && it.role == e.role } }.orEmpty()
                val slot = step.slot
                out += AssistStep(
                    action = if (step.action == "tap") "tap" else "type",
                    target = real ?: ctl.label,
                    text = slot?.let { "{$it}" },
                    name = real,
                    resourceId = el?.resourceId,
                    role = el?.role,
                    index = same.indexOf(el).takeIf { same.size > 1 && it >= 0 },
                    bounds = el?.bounds?.takeIf { it.size == 4 },
                    note = note,
                )
            } else break
            // expect 可以写卡片 id,也可以写页面类型(如 search_results)
            val next = f.steps.firstOrNull { s -> (s.on == step.expect || cards[s.on]?.type == step.expect) && s.on !in seen && s !== step } ?: break
            // 下一步要点的控件就是「到了这一页」的特征
            next.control?.let { cn -> cards[next.on]?.let { nc -> controls(nc)[cn]?.first?.name?.let(::clean)?.takeIf(::realName) } }?.let { p ->
                out[out.lastIndex] = out.last().copy(page = listOf(p))
            }
            if (next.action == "stop" || next.action == "pick" || next.action == "link") {
                val read = STOP_NOTES[f.id]?.takeIf { !f.enabled }
                    ?: next.reason?.removePrefix("read:")?.trim()?.let { if (f.enabled) it.substringBefore(';').take(NOTE_ENABLED) else it.take(NOTE_DISABLED) }
                out[out.lastIndex] = out.last().copy(note = listOfNotNull(out.last().note, read?.let { "then read: $it" }).joinToString(" ").ifBlank { null })
                break
            }
            step = next
        }
        if (out.size < 2) return null
        if (!f.enabled) LEAD[f.id]?.let { out[0] = out[0].copy(note = it) }
        // 关着的流提示里的控件名按真机实测改(卡片 sel 不动,客户端认页不变):高德打车终点框屏上是「您要去哪儿」
        if (!f.enabled) TARGET_FIX[f.id]?.let { fix -> out.replaceAll { s -> fix[s.target]?.let { n -> s.copy(target = n, name = n) } ?: s } }
        val template = tpl.replace("{app}", label)
        return AssistRoute(id = "flow-${f.id}", template = template, packageName = f.packageName, steps = fixTargets(f.packageName, out), followable = f.enabled, cardId = f.id)
    }

    /**
     * 开局是直达链接的关着的流 → 只有「打开 App」一步的提示路书,链接和后面的步骤都写进这一步的说明。
     * 不留可自动点的步骤:链接之后的页面在首页上认不出,playwayAuto 照点会点错(0724 vivo 抖音:首页把 ViewPager「视频」当成结果页的视频标签点了)。
     * 开着的链接流由规则引擎开局直达接手,不出路书。
     */
    private fun linkRoute(f: RuleFlow, cards: Map<String, PageCard>, controls: (PageCard) -> Map<String, Pair<UiElement, ScreenSnapshot>>, notes: Map<Int, String>): AssistRoute? {
        if (f.enabled) return null
        val tpl = FLOW_TEMPLATES[f.id] ?: TEMPLATES[f.intent] ?: return null
        val label = app(cards[f.steps.first().on]).ifBlank { return null }
        val link = f.steps.first()
        val parts = mutableListOf<String>()
        for ((i, st) in f.steps.withIndex().drop(1)) {
            val card = cards[st.on] ?: continue
            val note = notes[i]?.let { " — $it" }.orEmpty()
            when (st.action) {
                "scroll" -> parts += "scroll down$note"
                "tap", "input" -> {
                    val ctl = card.controls.firstOrNull { it.name == st.control } ?: return null
                    if (card.isForbidden || ctl.risk != Risk.Reversible || SafetyRules.hit(ctl.label) != null) return null
                    val name = controls(card)[ctl.name]?.first?.name?.let(::clean)?.takeIf(::realName) ?: ctl.label
                    parts += (if (st.action == "tap") "tap 「$name」" else "type 「{${st.slot ?: "query"}}」 into 「$name」") + (st.expect?.let(cards::get)?.let { " → ${short(it)}" } ?: "") + note
                }
                "stop" -> st.reason?.removePrefix("read:")?.trim()?.take(NOTE_DISABLED)?.let { parts += "then read: $it" }
            }
        }
        val head = "fastest: phone_open_link ${link.uri} (package ${link.linkPackage ?: f.packageName}, fill {keyword} with this request's ${link.slot ?: "keyword"}); it lands on the results directly"
        val note = (listOf(head) + notes[0].let(::listOfNotNull)).joinToString(". ") + (if (parts.isEmpty()) "" else ". After the link: " + parts.joinToString("; "))
        return AssistRoute(id = "flow-${f.id}", template = tpl.replace("{app}", label), packageName = f.packageName,
            steps = listOf(AssistStep("launch", note = note)), followable = false, cardId = f.id)
    }

    /** 屏图原料的边:包名 → (page, control, toPage)。只认卡片认出的、动作有效的 target 行。 */
    private fun traceEdges(dirs: List<File>): Map<String, Set<Triple<String, String, String>>> {
        val out = sortedMapOf<String, MutableSet<Triple<String, String, String>>>()
        for (d in dirs) d.walkTopDown().filter { it.name == "edges.jsonl" }.sortedBy { it.path }.forEach { f ->
            f.readLines().filter { it.isNotBlank() }.forEach { l ->
                val o = runCatching { Json.parseToJsonElement(l) as JsonObject }.getOrNull() ?: return@forEach
                fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
                if (s("kind") != "target" || s("effective") == "false") return@forEach
                val page = s("page") ?: return@forEach; val ctl = s("control") ?: return@forEach; val to = s("toPage") ?: return@forEach
                val pkg = page.substringBefore('.')
                out.getOrPut(pkg) { sortedSetOf(compareBy({ it.first }, { it.second }, { it.third })) } += Triple(page, ctl, to)
            }
        }
        return out
    }

    /** 服务端已发布路书(下发响应)→ 路书;任何一步名字被遮(▢/▇)、是空的、或命中安全规则的整条不要。 */
    private fun bookRoutes(file: File): List<AssistRoute> {
        val o = Json.parseToJsonElement(file.readText()) as JsonObject
        return (o["books"] as? JsonArray).orEmpty().mapNotNull { b ->
            b as JsonObject
            val task = (b["task"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            if ('▢' in task) return@mapNotNull null
            val path = (b["paths"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return@mapNotNull null
            val route = path["route"] as? JsonObject ?: return@mapNotNull null
            val pkg = ((route["packages"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val steps = (route["steps"] as? JsonArray).orEmpty().map { st ->
                st as JsonObject
                val tool = (st["tool"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val t = st["target"] as? JsonObject
                val name = (t?.get("name") as? JsonPrimitive)?.contentOrNull?.trim()
                when {
                    tool.endsWith("launch_app") -> AssistStep("launch")
                    tool.endsWith("back") -> AssistStep("back")
                    tool.endsWith("tap") && name != null && realName(name) && SafetyRules.hit(name) == null ->
                        AssistStep("tap", target = name, name = name, role = (t["role"] as? JsonPrimitive)?.contentOrNull,
                            resourceId = (t["resourceId"] as? JsonPrimitive)?.contentOrNull)
                    else -> return@mapNotNull null
                }
            }
            if (steps.size < 2) null else AssistRoute("rb-${(b["id"] as JsonPrimitive).content}", task, pkg, steps, cardId = (path["id"] as? JsonPrimitive)?.contentOrNull)
        }
    }

    /** 命令行:`--out 目录`(默认 app/src/main/assets/assist)`--traces 目录`… `--lushu 文件`… `--check`(只比对,不写)。 */
    @JvmStatic fun main(argv: Array<String>) {
        val root = File(System.getProperty("user.dir"))
        fun arg(k: String) = argv.withIndex().filter { it.value == "--$k" }.mapNotNull { argv.getOrNull(it.index + 1) }
        val outDir = File(root, arg("out").lastOrNull() ?: DEFAULT_OUT)
        val out = export(File(root, RULES).readText(), listOf(SnapshotLibrary.open(File(root, SnapshotLibrary.BUNDLED))),
            arg("traces").map { File(it) }, arg("lushu").map { File(it) })
        if ("--check" in argv) {
            val diff = diff(out, outDir)
            diff.forEach(::println)
            exitProcess(if (diff.isEmpty()) 0 else 1)
        }
        outDir.deleteRecursively()
        out.files.forEach { (p, t) -> File(outDir, p).apply { parentFile.mkdirs() }.writeText(t) }
        println("assist: ${out.files.keys.count { it.startsWith("playways/") }} playways, ${out.files.keys.count { it.startsWith("skeleton/") }} skeletons → $outDir")
    }

    const val RULES = "core/src/main/resources/page-rules/page-rules.json"
    const val DEFAULT_OUT = "app/src/main/assets/assist"

    /** [dir] 里的文件和导出结果对不上的地方;空 = 一致。 */
    fun diff(out: Out, dir: File): List<String> {
        val have = if (dir.isDirectory) dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path.replace('\\', '/') to it.readText() } else emptyMap()
        return (out.files.keys + have.keys).toSortedSet().mapNotNull { k ->
            when {
                k !in have -> "missing $k"
                k !in out.files -> "extra $k"
                have[k] != out.files[k] -> "differs $k"
                else -> null
            }
        }
    }
}
