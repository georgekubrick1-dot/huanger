package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.lushu.PrivacyRules
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.UUID

/**
 * 把一次办成的运行记成路线。只看 [RunEvent.ActionTarget] 与接管、追问、确认、障碍、结局一类事件;
 * 有任何一项说明这次不该记(要用户出手、付款(含付款验证页被拦、点了「确认支付」)、密码框、防截屏、用了浏览器工具、
 * 会改东西的沙箱或别的能力的工具),返回 null。只读的辅助调用(查业务数据、只读的沙箱命令,见 [auxiliary])不算,也不进路线。
 */
object RouteRecorder {
    /** 用过就说明这次做法离不开用户或别的通道,照着回放不安全。 */
    private val NO_ROUTE_VERBS = setOf(Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser)
    private val WAITING_STATES = setOf("waiting_input", "waiting_takeover", "no_answer")
    /** 不作废路线的确认决定:用户同意、引擎拦下没执行、只是申报。 */
    private val CONFIRM_KEEPS = setOf(null, "approved", "required", "mismatch")
    private val SEARCH_ENTRY = Regex("搜索|search", RegexOption.IGNORE_CASE)
    private val MONEY_OR_OUTWARD = setOf("pay", "order", "send", "submit")
    private val APPROVED = Regex(""""approved"\s*:\s*true""")
    private val PROTECTED = Regex("\"protected\"\\s*:\\s*true|\"state\"\\s*:\\s*\"protected\"")
    private val NOT_SECRET = Regex("\"secret\"\\s*:\\s*false")
    /** 付款身份验证页上被拦下的动作(`payment_auth_required`):走到过这一步的运行不记。 */
    private val PAYMENT_AUTH = Regex("\"error\"\\s*:\\s*\"payment_auth_required\"")
    /** 页面流停下交还读结果(`steps=N reason=stop:read…` / `stop:results are on screen now: answer…`)。 */
    private val READ_STOP = Regex("reason=stop:[^\\n]*(?i:\\bread|answer)")
    /**
     * 付款本身那一下(收银台上的「确认支付」「立即支付」一类):只差付款也算办成(2026-11-08)之后,路线照旧不记付款这一步,
     * 点过它的运行整条不记。「去支付」「提交订单」是生成订单那一步,不在此列。
     */
    private val PAY_BUTTON = Regex("^(确认|立即)(支付|付款)|^(确认|立即)?(使用)?(指纹|面容|刷脸)(支付|付款)")

    /** [name] 是不是付款本身那一下(见 [PAY_BUTTON]);录制路书用同一口径拒收点过它的示范。 */
    fun isPayButton(name: String?): Boolean = name?.trim()?.let { PAY_BUTTON.containsMatchIn(it) } == true

    /** 底栏/导航上的公共说法:和原话重合也不算参数(见 [isNavLabel])。 */
    private val NAV_LABELS = setOf("我", "我的", "首页", "消息", "记录")

    /**
     * 点的是常见导航词:不和原话比对,照原样按名字认。只认这张表——别的单字和原话重合时照旧走私有片段核查
     * (「写个字写」里点「写」仍整条不记,见 RouteRecorderTest)。
     */
    internal fun isNavLabel(name: String): Boolean = name.trim() in NAV_LABELS

    /** 槽值至少这么长:太短的字在原话里容易碰巧出现。 */
    private const val MIN_SLOT = 2

    /** 搜索词里分词的空白(半角、全角空格)。 */
    private val WORDS = Regex("[\\s\\u3000]+")

    /** [record] / [recordScene] 记不下时报的原因码(playway_learn 里写成 `skipped:<码>`)。只为取证,改判定不必改这里。 */
    val SKIP_CODES = setOf(
        "not_succeeded", "spoiled", "incomplete_step", "no_ui_steps", "too_many_steps", "protected_step", "bad_args",
        "masked_input", "input_unconfirmed", "input_maybe_secret", "slot_mismatch", "fixed_input_private", "target_name_private",
        "slot_overlap", "read_page_unreached", "too_large", "single_segment", "too_few_ui_steps", "single_package",
        "unlearnable", "captcha", "error_page", "permission_dialog",
    )

    /**
     * 去环(DESIGN §3):同一页(动作前锚点相同:同包、锚点文字集合相同且至少 2 段)在路线里出现两次,删掉中间绕的那一段
     * (A→B→…→A 折成 A)。S1 美柚做种录进了「所有记录 → 两次无名点 → 返回 → 我」的绕路,回放照样走一遍。
     */
    internal fun foldLoops(steps: List<RouteStep>): List<RouteStep> {
        // 只折读类路线(没有输入、开链接):写类任务里「点进去再返回」常是有意的一步
        if (steps.any { it.tool == "phone_type_text" || it.tool == "phone_open_link" }) return steps
        fun key(s: RouteStep) = s.before.texts.toSet().takeIf { it.size >= 2 }?.let { s.before.packageName to it }
        val out = steps.toMutableList()
        var i = 0
        while (i < out.size) {
            val k = key(out[i])
            val j = if (k == null) -1 else out.indices.lastOrNull { it > i && key(out[it]) == k } ?: -1
            // 只折「看了一圈又退回来」的绕路:中间要有返回,且没有输入、开链接(那些会改页面状态)
            val seg = if (j > i) out.subList(i, j) else emptyList()
            val detour = seg.any { it.tool == "phone_back" } && seg.none { it.tool == "phone_type_text" || it.tool == "phone_open_link" }
            if (j > i && detour) repeat(j - i) { out.removeAt(i) }
            i++
        }
        return out
    }
    /** 已识别按钮上的完整通用动作名不是用户参数;保留它才能让分享审核和回放辨认操作。 */
    private val ACTION_BUTTONS = setOf("新建", "保存", "完成", "确定", "取消", "删除", "移除", "提交", "发送", "发布", "注销", "提交订单", "确认下单")

    internal fun isPublicActionButton(role: String, name: String): Boolean =
        role.substringAfterLast('.').equals("button", ignoreCase = true) && name in ACTION_BUTTONS

    /**
     * 输入的字是本次原话里恰好出现一次的片段时记成槽;原话里根本没有的,能当「固定输入词」的照原样记
     * (设置里搜「关于平板」:2–12 个字、没有数字、不命中敏感规则、不夹带槽值和原话里的私有/专有片段、
     * 输在搜索框里、不在聊天、联系人、短信、地图打车一类 App 里,见 [PrivacyRules.fixedInput]、[PrivacyRules.fixedInputAllowed]);
     * 在原话里却绑不成槽(太短、出现不止一次)的、当不了固定词的,整条不记。追问里用户答的话由调用方并进 [goal]
     * (见 [ai.xianhuang.agent.core.lushu.ShareGoal]),照样按槽认。目标元素的名字在原话里出现时也绑成槽,回放时按新原话认;
     * 已确认按钮上的完整通用动作名([ACTION_BUTTONS])保留字面量,不能把“删除”变成待填参数。
     * 系统设置的公共分类、导航按钮和设置搜索词另按 [PrivacyRules.publicSettingTarget]、[PrivacyRules.publicSettingSearch] 核对。
     * 办没办成由调用方按 [ai.xianhuang.agent.core.agent.LearnGate] 判过才来记,这里只看路线本身记不记得下。
     */
    /**
     * [appVersion] 按包名给手机上装的版本号(读不到为 null),记进 [Route.appVersions]:路线失效、视觉路书换版本时要用。
     * 坐标点击时模型写的「点的是什么」(target)和点 @vN 时并进来的屏上原文、视觉模型看到的字(label、seen)都留着(见 [ROUTE_NOTES]),
     * 回放时不传给工具,分享时不上传原文、只进视觉路书的提炼。
     */
    /**
     * 路书分段取(跨 App 的一次运行按段分别记,不记成一本跨 App 的路线):第 [n] 段([packages] 是这段的 App)自己那份事件。
     * 动作按它落在哪个 App 分(动作前那屏的 App;从桌面、别的 App 打开这段的 App 的那一下按动作后的 App 算);
     * 状态、确认、接管、追问等非动作事件只留这一段时间窗里的(哪段要用户出手那一段不记,别的段照记);开头、结局照留;
     * 这一段动作的工具结果按调用 id 留(输入回读要用)。
     * 时间窗按 [SEGMENT_EVENT] 事件(`n=K …`)切:从第 K 段那条起,到下一段那条前。
     */
    fun segmentEvents(events: List<RunEvent>, n: Int, packages: Collection<String>): List<RunEvent> {
        val marks = events.filterIsInstance<RunEvent.State>().filter { it.name == SEGMENT_EVENT }
            .mapNotNull { e -> SEG_N.find(e.detail)?.groupValues?.get(1)?.toIntOrNull()?.let { it to e.atMs } }
            .distinctBy { it.first }.sortedBy { it.second }
        val mark = marks.firstOrNull { it.first == n }?.second
        // 0721:没交接过的段(并行比价的子任务替它读的价):没有自己的时间窗,只留这段 App 的动作、它们的回执和开头结局
        val from = if (n == 1) Long.MIN_VALUE else mark ?: Long.MAX_VALUE
        val until = if (n != 1 && mark == null) Long.MIN_VALUE else marks.firstOrNull { it.second > from && it.first != n }?.second ?: Long.MAX_VALUE
        fun mine(a: RunEvent.ActionTarget): Boolean {
            val b = a.before.packageName
            if (b != null && b in packages) return true
            if (a.after.packageName in packages && (b == null || switches(a))) return true
            // 打开这一段的 App 那一下,动作后那屏还读不到(开屏、窗口没起来,前后的 App 都是空):按调用里写的包名算这一段的。
            // 2026-11-22 荣耀:漏了这一下,记下的路线第 1 步就是 App 里的点击,回放时 App 还没开,第 1 步就断
            return switches(a) && a.after.packageName == null && launched(a) in packages
        }
        val window = from until until
        val calls = events.filterIsInstance<RunEvent.ActionTarget>().filter(::mine).mapNotNull { it.callId }.toSet()
        // 0721:别的段里的确认、接管、回复只算那一段的(以前照留,闲鱼段清一次搜索框要确认,五段一条都没记下);
        // 结局、开头照留;这一段动作的工具结果(输入回读是不是密码框)按调用 id 留
        return events.filter { e ->
            when (e) {
                is RunEvent.ActionTarget -> mine(e)
                is RunEvent.TaskStarted, is RunEvent.TaskEnded -> true
                is RunEvent.ToolResult -> e.atMs in window || e.callId in calls
                else -> e.atMs in window
            }
        }
    }

    /** 打开 App / 直达链接:从别的 App 换到这一段的 App 的那一下,算这一段的。 */
    private fun switches(a: RunEvent.ActionTarget): Boolean = a.tool.endsWith("launch_app") || a.tool.endsWith("open_link")

    private fun launched(a: RunEvent.ActionTarget): String? = (parse(a.argsJson)?.get("package") as? JsonPrimitive)?.contentOrNull

    const val SEGMENT_EVENT = "segment_handoff"
    private val SEG_N = Regex("^n=(\\d+)")

    /**
     * 跨 App 分段的场景路书(0721,方案 §2.2 segments):各段单独都成不了路书时(0.7.3.9 起不设步数门槛,只剩各段单独记不下、
     * 或单独没有界面操作这种情况),把各段([segments],每段一组包名、按段的顺序)各自截好的动作按段拼成一条,原话用整句([goal],含问答回答);
     * 上传时 [ai.xianhuang.agent.core.lushu.ShareTrace.segments] 按包名切回各段。拼出来还是一步界面操作都没有的
     * ([ai.xianhuang.agent.core.lushu.UiSteps.hasUiStep],原因码沿用 `too_few_ui_steps`)、只有一个 App 的为 null。
     */
    fun recordScene(goal: String, events: List<RunEvent>, segments: List<Pair<Int, Collection<String>>>, nowMs: Long, tools: ToolIndex,
                    appVersion: (String) -> String? = { null }, why: ((String) -> Unit)? = null): Route? {
        if (segments.size < 2) return null.also { why?.invoke("single_segment") }
        val parts = segments.map { (n, pk) -> segmentEvents(events, n, pk) }
        // 哪一段要用户出手(作废)就整张不出:场景卡少一段照着走会走错
        val ids = parts.flatMap { p -> p.filterIsInstance<RunEvent.ActionTarget>() }.toSet()
        val route = record(goal, events, nowMs, tools, allowAsk = true, appVersion = appVersion,
            sceneParts = parts.map { p -> p.filterIsInstance<RunEvent.ActionTarget>().filter { it in ids } }, why = why) ?: return null
        if (!ai.xianhuang.agent.core.lushu.UiSteps.hasUiStep(route)) return null.also { why?.invoke("too_few_ui_steps") }
        if (route.packages.size < 2) return null.also { why?.invoke("single_package") }
        return route
    }

    fun record(goal: String, all: List<RunEvent>, nowMs: Long, tools: ToolIndex, allowAsk: Boolean = false, appVersion: (String) -> String? = { null },
               /** 场景路书:各段的动作分别截(盲点、读价截断只截那一段),再按段拼起来;为 null 时整条一起截。 */
               sceneParts: List<List<RunEvent.ActionTarget>>? = null,
               /**
                * 槽值在原话里出现不止一次也绑成槽,模板里每一处都换成同一个 `{n}`(回放时 [TemplateSlots] 按同号同值抠回)。
                * 只给并行子任务用(见 [ChildRoutes]):它的目标是模型写给这块屏的说明,常把搜索词写两三遍
                * (「搜索「瑞幸咖啡」…最近的瑞幸咖啡门店」),按「恰好一次」整条记不下(0.7.2.2 公共机 s830qf)。
                * 用户自己的原话照旧只认恰好一次。其余规矩(敏感输入、固定词、私有片段、付款)不变,所有出现处都换掉,不留原值。
                */
               repeatedSlots: Boolean = false,
               /** 记不下时报一个原因码(只取证用,写进 playway_learn,不影响判定);见 [SKIP_CODES]。 */
               why: ((String) -> Unit)? = null): Route? {
        fun no(code: String): Route? { why?.invoke(code); return null }
        val ended = all.lastOrNull { it is RunEvent.TaskEnded } as RunEvent.TaskEnded?
        if (ended?.outcome != "succeeded") return no("not_succeeded")
        // 如实停下的(用户说算了)和被标成不可学的不记(P1,见 LearnGate.learnable):调用方漏问了 LearnGate 这里也挡住
        if (ended.stop != null || !ended.unlearnable.isNullOrEmpty() ||
            all.any { it is RunEvent.State && it.name == ai.xianhuang.agent.core.agent.LearnGate.EVENT }) return no("unlearnable")
        // 途中碰到过验证码、出错 / 限制访问的页面、弹出来的系统权限框的不记(K5):下次不一定再出现,照着走就对不上
        obstacle(all, tools)?.let { return no(it) }
        // 0.7.2.7(fix/0727-rbshare):办成的任务里走到过花钱 / 对外那一步(下单确认卡、付款障碍、验密页、交给用户付款、点了「确认支付」)的,
        // 分享底稿([allowAsk])不再整条作废,截到那一步之前:路书只带「怎么走到下单前」,花钱那一下和之后的永远不进路线。
        // 以前整条不记,有下单的任务一律出不了「分享成路书」(11-24 R-S6-xc 携程 36 步只出技能草稿)
        val cutAt = if (allowAsk) moneyStepAt(all, tools) else null
        val events = if (cutAt == null) all else all.filter { it.atMs < cutAt || it is RunEvent.TaskStarted || it is RunEvent.TaskEnded }
        val aux = auxiliarySteps(events, tools)
        if (events.any { spoils(it, tools, allowAsk, aux) }) return no("spoiled")
        if (events.any { it is RunEvent.ActionTarget && it.incomplete }) return no("incomplete_step")

        // 读类任务:页面流在「读结果」处停下交还(rule_flow_end reason=stop:…read/answer…)之后,模型读价阶段的滚动、筛选、进详情、返回
        // 都是这一次的探索,不进路线(S3 京东 C 组:整条沉淀后回放绕路,比 B 组还慢)。只截到第一次这样的停下
        val readStopAt = events.firstOrNull { it is RunEvent.State && it.name == "rule_flow_end" && READ_STOP.containsMatchIn(it.detail) }?.atMs
        fun cut(all: List<RunEvent.ActionTarget>) = all.filter { it.effective && tools[it.tool]?.routable == true }
            .filter { readStopAt == null || it.atMs <= readStopAt }
            .let(::safePrefix)
            .let { blindTapCut(it, tools) }
            .let { readCut(events, it, tools) }
            .let { fold(it, tools, readSteps(events)) }
            .let { launchThenLink(it, tools) }
        val acts = sceneParts?.flatMap { cut(it) } ?: cut(events.filterIsInstance<RunEvent.ActionTarget>())
        if (acts.isEmpty()) return no("no_ui_steps")
        if (acts.size > MAX_ROUTE_STEPS) return no("too_many_steps")
        if (acts.any { it.protected }) return no("protected_step")
        val results = events.filterIsInstance<RunEvent.ToolResult>()

        // 槽值按第一次用到的先后编号
        val slots = mutableListOf<String>()
        fun bind(v: String): Boolean {
            if (v in slots) return true
            val n = occurrences(goal, v)
            if (v.trim().length < MIN_SLOT || n < 1 || (n != 1 && !repeatedSlots)) return false
            // 和已有的槽在原话里重叠(「电池」和「电池养护」):绑不成(每一处都比)
            val mine = slotRanges(goal, v)
            if (slots.any { s -> slotRanges(goal, s).any { o -> mine.any { r -> o.first <= r.last && r.first <= o.last } } }) return false
            slots += v
            return true
        }
        /** 空格隔开的几段各绑一个槽;有一段绑不成就整串不算(已绑的这几个撤回),返回带槽号的输入。 */
        fun bindWords(text: String): String? {
            val words = text.trim().split(WORDS).filter { it.isNotEmpty() }
            if (words.size < 2) return null
            val before = slots.size
            if (!words.all { bind(it) }) { while (slots.size > before) slots.removeAt(slots.size - 1); return null }
            return words.joinToString(" ") { "{${slots.indexOf(it) + 1}}" }
        }
        val args = mutableListOf<JsonObject>()
        val targets = mutableListOf<Selector?>()
        // 原话里没有的输入:先照原样留着,槽都定下来后再按固定输入词的规则核一遍
        val fixed = mutableListOf<String>()
        // 在原话里却绑不成槽、照原样留下的目标名字
        val kept = mutableListOf<String>()
        var prev: RunEvent.ActionTarget? = null
        for (a in acts) {
            // 搜索框常是点了「搜索栏」后弹出的无名输入框:按刚点的那个搜索入口认它是搜索框(0721 京东段)
            val searchTarget = a.target?.takeIf { it.name.isBlank() && it.resourceId.isNullOrBlank() }?.let { t ->
                prev?.target?.takeIf { p -> tools.verb(prev!!.tool) == Verb.Tap && p.name.isNotBlank() &&
                    prev!!.after.packageName == a.before.packageName && SEARCH_ENTRY.containsMatchIn(p.name) }?.let { t.copy(name = it.name) }
            } ?: a.target
            prev = a
            val o = parse(a.argsJson) ?: return no("bad_args")
            var cleaned = o.filterKeys { it != "ref" && it != "snapshotId" }
            if (tools.verb(a.tool) == Verb.TypeText) {
                val text = (o["text"] as? JsonPrimitive)?.contentOrNull ?: return no("bad_args")
                // 端口没明确说不是密码框的输入一律不记
                if (text == Redactor.MASK) return no("masked_input")
                val r = a.callId?.let { id -> results.lastOrNull { it.callId == id } } ?: return no("input_unconfirmed")
                if (!NOT_SECRET.containsMatchIn(r.resultJson)) return no("input_maybe_secret")
                if (PrivacyRules.publicSettingSearch(listOf(a.before.packageName, a.after.packageName), a.target, text) &&
                    PrivacyRules.fixedInput(text, PrivacyRules.fixedInputFragments(goal, emptyList())) != null) fixed += text
                else if (bind(text)) cleaned = cleaned + ("text" to JsonPrimitive("{${slots.indexOf(text) + 1}}"))
                // 0.7.2.12(fix/0732-route-noshare):模型把原话里的几处词用空格拼成搜索词(「江汉路 西餐厅」「盘龙城 湖北菜」),
                // 整串在原话里没有、地图类 App 又不许固定词,以前整条不记(11-30 14U S1/S4)。每一段都是原话里恰好一次的片段时
                // 各绑一个槽,输入记成「{1} {2}」:值全部来自原话、全部换成槽,规矩和单槽一样,不多留任何原值
                else if (bindWords(text)?.let { t -> cleaned = cleaned + ("text" to JsonPrimitive(t)) } != null) Unit
                else if (text.trim() !in goal && PrivacyRules.fixedInput(text, emptyList(),
                        listOf(a.before.packageName, a.after.packageName), a.target) != null) fixed += text
                // 电商搜索框里带原话数字的词(0721 467408fc:京东搜「iPhone Duo 512G」,512 出自原话):去掉数字核
                else if (text.trim() !in goal && PrivacyRules.fixedInput(text, emptyList(),
                        listOf(a.before.packageName, a.after.packageName), searchTarget) != null) fixed += text
                else if (PrivacyRules.goalDigits(text, goal)?.let { PrivacyRules.fixedInput(it, emptyList(),
                        listOf(a.before.packageName, a.after.packageName), searchTarget) } != null) fixed += text
                else return no("slot_mismatch")
            }
            // 直达搜索链接的关键词(引擎开局直达、模型照参考资料开的):原话里恰好一段的记成槽,回放时换成新原话里的词;
            // 原话里没有的(模型自己改写的词)照原样留着(0.7.1.2 s45)
            if (tools.verb(a.tool) == Verb.OpenLink) {
                val kw = (o["keyword"] as? JsonPrimitive)?.contentOrNull?.trim()
                if (kw != null && kw.isNotEmpty() && bind(kw)) cleaned = cleaned + ("keyword" to JsonPrimitive("{${slots.indexOf(kw) + 1}}"))
            }
            args += JsonObject(cleaned)
            val commerce = PrivacyRules.commerceApp(a.before.packageName) || PrivacyRules.commerceApp(a.after.packageName)
            targets += a.target?.let { t ->
                val n = t.name
                when {
                    n.isEmpty() -> t
                    tools.verb(a.tool) == Verb.Tap && isPublicActionButton(t.role, n) -> t
                    tools.verb(a.tool) == Verb.Tap && PrivacyRules.publicSettingTarget(a.before, a.after, t) &&
                        PrivacyRules.fixedInput(n, PrivacyRules.fixedInputFragments(goal, emptyList())) != null -> t
                    // 电商类 App 里原话没有的控件名(商品名、店名、搜索历史和推荐词,可能是上一个任务搜的):不按名字认(XH2-011),
                    // 电商类 App 从严:商品名、店名不进分享底稿
                    commerce && n !in goal && !PrivacyRules.commerceUiName(n, t.role) -> t.copy(name = "", uniqueAtRecord = false)
                    // 在原话里出现不止一次、或和已有的槽重叠的(「浏览器」在「默认浏览器改成系统自带的浏览器」里两次,
                    // 「电池」在已绑成槽的「电池养护」里):是界面上的固定说法,照原样按名字认,
                    // 槽定下来后按固定输入词的规则核一遍(人名、店名、敏感片段照旧整条不记)
                    // 底栏导航词(我、我的、首页、消息、记录)碰巧和原话重合(「告诉我」里的「我」)不算参数,也不进私有片段核查,
                    // 照原样按名字认(S1 美柚点「我」整条作废)
                    isNavLabel(n) -> t
                    n in goal -> if (bind(n)) t.copy(name = "{${slots.indexOf(n) + 1}}") else { kept += n; t }
                    // 名字里夹着本次的参数(如「发给张三」):不按名字认
                    slots.any { it in n } -> t.copy(name = "", uniqueAtRecord = false)
                    else -> t
                }
            }
        }
        val fragments = PrivacyRules.fixedInputFragments(goal, slots)
        if (fixed.any { PrivacyRules.fixedInput(PrivacyRules.goalDigits(it, goal) ?: it, fragments) == null }) return no("fixed_input_private")
        // 名字本来就是原话里的字,不和槽比(「电池」本就在槽「电池养护」里),只挡原话里的人名、店名、敏感片段
        val proper = PrivacyRules.fixedInputFragments(goal, emptyList())
        if (kept.any { PrivacyRules.fixedInput(it, proper) == null }) return no("target_name_private")
        // 槽在原话里的位置不能互相重叠(短的被长的吞掉就没法单独换);[repeatedSlots] 时每一处都算、都换
        val ranges = slots.flatMapIndexed { i, v -> slotRanges(goal, v).map { i to it } }
        if (ranges.indices.any { i -> ranges.indices.any { j -> i < j && ranges[i].second.first <= ranges[j].second.last && ranges[j].second.first <= ranges[i].second.last } }) return no("slot_overlap")
        var template = goal
        ranges.sortedByDescending { it.second.first }.forEach { (i, r) -> template = template.replaceRange(r, "{${i + 1}}") }

        fun keep(xs: List<String>, target: Selector?) = xs.map(String::trim).filter { s ->
            RouteAnchors.stable(s) && s != target?.name?.trim() && slots.none { it.trim() in s }
        }.distinct().take(RouteAnchors.MAX)
        // 整屏固定记号(pageScore 开着才有):带本次参数的字不留;资源名、选中的标签不按文字的长短规矩筛。
        // 目标自己的名字留着(见 PageScore.frame)
        fun frame(xs: List<String>) = xs.map(String::trim).filter { s ->
            (!PageScore.isText(s) || RouteAnchors.stable(s)) && slots.none { it.trim() in s }
        }.distinct().take(PageScore.FRAME_MAX)
        fun anchors(a: Anchors, target: Selector?) = Anchors(a.packageName, keep(a.texts, target), keep(a.ocr, target), frame(a.frame))

        // 卡片去环(fold)认不出的页(没卡的美柚):再按锚点去一次带返回的绕路
        val steps = foldLoops(acts.mapIndexed { i, a -> RouteStep(a.tool, args[i].toString(), targets[i], anchors(a.before, a.target),
            anchors(a.after, null).copy(frame = emptyList()), page = a.page, control = a.control, toPage = a.toPage) })
        val readAt = readSpec(events, acts)?.let { r -> r.copy(anchors = anchors(r.anchors, null)) }
        if (!reachesReadPage(steps, readAt)) return no("read_page_unreached")
        val packages = (acts.mapNotNull { a -> if (tools.verb(a.tool) == Verb.LaunchApp || tools.verb(a.tool) == Verb.OpenLink) parse(a.argsJson)?.get("package")?.let { (it as? JsonPrimitive)?.contentOrNull } else null } +
            acts.flatMap { listOfNotNull(it.before.packageName, it.after.packageName) }).distinct()
        val versions = packages.mapNotNull { p -> runCatching { appVersion(p) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { p to it } }.toMap()
        val route = Route(UUID.randomUUID().toString(), template, slots.size, packages, versions, steps, lastUsedMs = nowMs, readAt = readAt)
        if (RouteCodec.encode(route).toByteArray().size <= MAX_ROUTE_BYTES) return route
        // 整屏固定文字是锦上添花:带着它超了大小上限就不带(回放退回老办法认页),别让长路线因此记不下
        if (steps.none { it.before.frame.isNotEmpty() }) return no("too_large")
        val bare = route.copy(steps = steps.map { it.copy(before = it.before.copy(frame = emptyList())) })
        return bare.takeIf { RouteCodec.encode(it).toByteArray().size <= MAX_ROUTE_BYTES } ?: no("too_large")
    }

    /**
     * Refresh only a share draft from the same run. Old files and their disabled/version/history metadata stay intact.
     * A missing legacy name is recoverable only from a matching recorded public settings target, never from the goal.
     */
    fun refreshForShare(original: Route, goal: String, events: List<RunEvent>, tools: ToolIndex): Route {
        if (original.disabled || original.packages != listOf("com.android.settings")) return original
        val started = events.filterIsInstance<RunEvent.TaskStarted>().singleOrNull()?.goal ?: return original
        if (goal != started && !(goal.startsWith("$started（") && goal.endsWith("）"))) return original
        val oldValues = PrivacyRules.slotValues(original.template, goal, original.slots) ?: return original
        val fresh = record(goal, events, original.lastUsedMs, tools, allowAsk = true, appVersion = original.appVersions::get) ?: return original
        val newValues = PrivacyRules.slotValues(fresh.template, goal, fresh.slots) ?: return original
        if (fresh.packages != original.packages || fresh.steps.size != original.steps.size) return original
        val refs = Regex("\\{(\\d+)\\}")
        fun expand(text: String, values: List<String>) = refs.replace(text) { m ->
            values.getOrNull((m.groupValues[1].toIntOrNull() ?: 0) - 1) ?: m.value
        }
        fun args(raw: String, values: List<String>): JsonObject? {
            val parsed = parse(raw) ?: return null
            return JsonObject(parsed.mapValues { (_, value) ->
                val primitive = value as? JsonPrimitive ?: return null
                if (primitive.isString) JsonPrimitive(expand(primitive.content, values)) else primitive
            })
        }
        fun anchors(old: Anchors, new: Anchors): Boolean = old.packageName == new.packageName &&
            old.texts.all { it in new.texts } && old.ocr.all { it in new.ocr }
        val publicSlots = mutableSetOf<Int>()
        for ((old, new) in original.steps.zip(fresh.steps)) {
            val oldArgs = args(old.argsJson, oldValues) ?: return original
            if (old.tool != new.tool || oldArgs != args(new.argsJson, newValues) ||
                !anchors(old.before, new.before) || !anchors(old.after, new.after)) return original
            val oldText = (parse(old.argsJson)?.get("text") as? JsonPrimitive)?.contentOrNull
            val newText = (parse(new.argsJson)?.get("text") as? JsonPrimitive)?.contentOrNull
            if (oldText != null && newText != null && refs.containsMatchIn(oldText) && !refs.containsMatchIn(newText)) {
                if (!PrivacyRules.publicSettingSearch(listOf(new.before.packageName, new.after.packageName), new.target, newText)) return original
                publicSlots += PrivacyRules.slotNumbers(oldText)
            }
            val a = old.target
            val b = new.target
            if (a == null || b == null) {
                if (a != b) return original
            } else {
                if (a.copy(name = "", uniqueAtRecord = false) != b.copy(name = "", uniqueAtRecord = false)) return original
                if (refs.containsMatchIn(a.name) && !refs.containsMatchIn(b.name)) {
                    if (old.tool != "phone_tap" || !PrivacyRules.publicSettingTarget(new.before, new.after, b)) return original
                    publicSlots += PrivacyRules.slotNumbers(a.name)
                }
                if (expand(a.name, oldValues) != expand(b.name, newValues)) {
                    if (a.name.isNotEmpty() || old.tool != "phone_tap" ||
                        !PrivacyRules.publicSettingTarget(new.before, new.after, b)) return original
                } else if (a.uniqueAtRecord != b.uniqueAtRecord) return original
            }
        }
        // A template-only old slot has no public UI evidence; never restore its private value by regeneration.
        if (oldValues.indices.any { oldValues[it] !in newValues && it + 1 !in publicSlots }) return original
        return original.copy(template = fresh.template, slots = fresh.slots, steps = fresh.steps)
    }


    /**
     * 规则的安全语义套到录制上(0.7.1.2 §2):踩到禁区页、禁点控件、提交 / 不可逆类卡片控件的那一步之前截断,危险步不进路书。
     */
    internal fun safePrefix(acts: List<RunEvent.ActionTarget>): List<RunEvent.ActionTarget> {
        val i = acts.indexOfFirst { it.forbidden || it.deny || it.controlRisk == "commit" || it.controlRisk == "irreversible" }
        return if (i < 0) acts else acts.take(i)
    }

    /**
     * 回放认不回来的点:目标没有名字、没有资源 id、也没挂上卡片控件(平板饿了么 / 抖音里模型按坐标点的店铺卡、图片区)。
     * 回放到这一步必定对不上(0.7.1.2 s45:s4a C 组每次都在这一步交还,前面那几步白做了核对)。从第一个这样的点起不录,
     * 留下前面认得回来的那段(直达链接、滚动、点名字的标签)当路书;后面交给模型。整条只剩打开 App 的不算路线(见 [MIN_USEFUL])。
     */
    internal fun blindTapCut(all: List<RunEvent.ActionTarget>, tools: ToolIndex): List<RunEvent.ActionTarget> {
        // 0.7.2.12(fix/0732-route-noshare):开屏 / 浮层广告上按坐标点的「×」不是做法的一步(广告下次不一定弹,
        // 回放时由页面规则和模型处理),去掉这一下、不从这里截断。以前打开携程后第一下就是关广告,截完只剩打开 App,整条不记(11-30 14U S6)
        val acts = all.filterNot { adDismiss(it, tools) }
        val i = acts.indexOfFirst { a ->
            tools.verb(a.tool) == Verb.Tap && a.control == null &&
                (a.target == null || (a.target.name.isBlank() && a.target.resourceId.isNullOrBlank() && a.target.role.substringAfterLast('.') in BLIND_ROLES))
        }
        if (i < 0) return acts
        val kept = acts.take(i)
        return if (kept.count { tools.verb(it.tool) != Verb.LaunchApp } < MIN_USEFUL) emptyList() else kept
    }

    /**
     * 关广告的盲点:点的控件没名字、没 id、没挂卡片控件,动作前那屏有「广告」字样,模型写的说明(reason / target)是关闭、跳过。
     * 只认这一种;别的盲点照旧截断。
     */
    internal fun adDismiss(a: RunEvent.ActionTarget, tools: ToolIndex): Boolean {
        if (tools.verb(a.tool) != Verb.Tap || a.control != null) return false
        val t = a.target
        if (t != null && (t.name.isNotBlank() || !t.resourceId.isNullOrBlank())) return false
        if ((a.before.texts + a.before.ocr).none { AD.containsMatchIn(it) }) return false
        val o = parse(a.argsJson) ?: return false
        val note = listOf("reason", "target").mapNotNull { (o[it] as? JsonPrimitive)?.contentOrNull }.joinToString(" ")
        return AD_CLOSE.containsMatchIn(note)
    }

    private val AD = Regex("广告")
    private val AD_CLOSE = Regex("关闭|关掉|跳过|×")

    /** 没名字、没 id 时回放靠位置也找不准的容器类控件(整块列表、卡片外框、图片区)。TextView、Button 这类留给按位置找。 */
    private val BLIND_ROLES = setOf("View", "ViewGroup", "FrameLayout", "LinearLayout", "RelativeLayout", "RecyclerView", "ImageView")

    /** 截完至少还要有这么多步打开 App 以外的动作,才值得记成路线。 */
    private const val MIN_USEFUL = 1

    /** 回答的来源指回的最后一步(只算读到的界面,见 [RunEvent.Sources]);没有为 null。 */
    private fun sourceStep(events: List<RunEvent>): Int? =
        events.filterIsInstance<RunEvent.Sources>().lastOrNull()?.items?.filter { it.kind == "read" && it.step > 0 }?.maxOfOrNull { it.step }

    /** 截掉之后不改东西的动作:点、返回、滚动一类(打字、拨开关不算)。 */
    private fun navOnly(a: RunEvent.ActionTarget, tools: ToolIndex) = a.setting == null && tools.verb(a.tool).let { it != Verb.TypeText && it != Verb.ClearText }

    /**
     * 读类任务按答案出处截断(0.7.1.2 §3):回答取自第 N 步读到的那一屏,第 N 步之后的滚动、返回、进详情都是这一次的探索,不录。
     * 只在截掉的那一段全是导航(没打字、没拨开关)、这次没做过对外动作时截;写类任务的最后一步通常就在来源之前,不受影响。
     */
    internal fun readCut(events: List<RunEvent>, acts: List<RunEvent.ActionTarget>, tools: ToolIndex): List<RunEvent.ActionTarget> {
        val n = sourceStep(events) ?: return acts
        if (events.any { it is RunEvent.AnswerCheck && it.outward } || events.any { it is RunEvent.Approval }) return acts
        val kept = acts.filter { it.step <= n }
        val dropped = acts.drop(kept.size)
        if (kept.isEmpty() || dropped.isEmpty() || acts.take(kept.size) != kept || !dropped.all { navOnly(it, tools) }) return acts
        return kept
    }

    /** 认页的键:有卡片用卡片 id;没有时用包名 + 至少 2 段锚点文字。认不出为 null(不参与去环)。 */
    /** 去环只按卡片认页:锚点太弱(设置首页这类「挨个看几页再回来」的任务,回到首页是本意,不是绕路)。 */
    private fun pageKey(a: RunEvent.ActionTarget): String? = a.page

    /** 这次回答引用过的读屏步(去环不删这些步所在的那一段:那是去看答案的,不是绕路)。 */
    private fun readSteps(events: List<RunEvent>): Set<Int> =
        events.filterIsInstance<RunEvent.Sources>().flatMap { s -> s.items.filter { it.kind == "read" && it.step > 0 }.map { it.step } }.toSet()

    /**
     * 去环(0.7.1.2 §3):同一页在路线里出现两次,中间那段绕路(A→B→A:筛选、进详情再返回)删掉,只留第二次从 A 出发的做法。
     * 中间至少到过一个别的页,而且那一段全是导航(没打字、没拨开关);同一页上连着几步(先滚再点)不算环。
     * 只按卡片认页;那一段里读过回答引用的屏([read],读屏步号)时不删。
     */
    internal fun fold(acts: List<RunEvent.ActionTarget>, tools: ToolIndex, read: Set<Int> = emptySet()): List<RunEvent.ActionTarget> {
        var cur = acts
        while (true) {
            val keys = cur.map(::pageKey)
            var cut: IntRange? = null
            loop@ for (j in cur.indices) {
                val k = keys[j] ?: continue
                for (i in 0 until j) {
                    if (keys[i] != k) continue
                    val seg = i until j
                    val sawAnswer = read.any { it >= cur[i].step && it < cur[j].step }
                    if (!sawAnswer && seg.any { keys[it] != null && keys[it] != k } && seg.all { navOnly(cur[it], tools) }) { cut = seg; break@loop }
                }
            }
            val c = cut ?: return cur
            cur = cur.filterIndexed { idx, _ -> idx !in c }
        }
    }

    /**
     * 开 App 紧接着开同一个 App 的直达链接(冷启动时规则流的 link 步、模型自己先开 App 再开链接):链接本身就会拉起 App,
     * 前面那步开 App 只是多等一次冷启动,不录(0.7.1.2 scenes x4 美团:C 组回放先开 App 再开链接,比 B 组慢约 5 秒)。
     * 只看紧挨着的两步、包名一致;链接没写包名的不动。
     */
    internal fun launchThenLink(acts: List<RunEvent.ActionTarget>, tools: ToolIndex): List<RunEvent.ActionTarget> {
        fun pkg(a: RunEvent.ActionTarget) = (parse(a.argsJson)?.get("package") as? JsonPrimitive)?.contentOrNull
        val drop = acts.indices.filter { i ->
            i + 1 < acts.size && tools.verb(acts[i].tool) == Verb.LaunchApp && tools.verb(acts[i + 1].tool) == Verb.OpenLink &&
                pkg(acts[i]) != null && pkg(acts[i]) == pkg(acts[i + 1])
        }.toSet()
        return if (drop.isEmpty()) acts else acts.filterIndexed { i, _ -> i !in drop }
    }

    /**
     * 读法(0.7.1.2 §3):答案来源那一屏是哪张卡(那一步读屏记下的 pageCard.reads 里最后认出的卡),那一屏的锚点
     * (下一步动作前的锚点,没有下一步时取最后一步动作后的)。region 留空:回放时用卡片的内容区或规则流在这页的 read。
     */
    internal fun readSpec(events: List<RunEvent>, acts: List<RunEvent.ActionTarget>): ReadSpec? {
        // 引擎(规则流)替模型走完、在读数页 stop:read 停下的:来源步都是 0,答案页就是最后一步落到的那张卡
        val n = sourceStep(events) ?: return ruleReadSpec(events, acts)
        val all = events.filterIsInstance<RunEvent.ActionTarget>()
        val card = events.filterIsInstance<RunEvent.ToolResult>().filter { it.step == n }
            .flatMap { r -> CARD.findAll(r.resultJson).map { it.groupValues[1] }.toList() }.lastOrNull()
            ?: all.firstOrNull { it.step > n }?.page ?: acts.lastOrNull()?.toPage
        val anchors = all.firstOrNull { it.step > n }?.before ?: acts.lastOrNull()?.after ?: return null
        return ReadSpec(card, Anchors(anchors.packageName, anchors.texts))
    }

    /**
     * 读类路线要走得到答案那一页:整条只有「打开 App」(热启动时 App 已停在答案页),或最后一步是打开、动作后没认出页,
     * 这条路线冷启动回放到不了答案页,不记。S1 OPPO 做种 r2–r4 录成了只有打开一步的路线,
     * C 组 7/8 回放落空、交回规则流。没有读法、或认不出页时照旧。
     */
    internal fun reachesReadPage(steps: List<RouteStep>, readAt: ReadSpec?): Boolean {
        if (readAt?.page == null) return true
        // 只有「打开」一步就到了 App 里面的答案页:那是 App 原本就停在那一页(热启动),冷启动回放到不了
        if (steps.all { it.tool == "phone_launch_app" }) return false
        val last = steps.last()
        return last.toPage == readAt.page || !(last.tool == "phone_launch_app" && last.toPage == null)
    }

    /** 规则流在读数页停下(rule_flow_end … stop:read)、最后一步落到认得出的卡上:读法 = 那张卡的内容区,锚点 = 最后一步动作后的。 */
    private fun ruleReadSpec(events: List<RunEvent>, acts: List<RunEvent.ActionTarget>): ReadSpec? {
        if (events.none { it is RunEvent.State && it.name == "rule_flow_end" && READ_STOP.containsMatchIn(it.detail) }) return null
        val last = acts.lastOrNull() ?: return null
        val page = last.toPage ?: return null
        return ReadSpec(page, Anchors(last.after.packageName, last.after.texts))
    }

    private val CARD = Regex("\"card\"\\s*:\\s*\"([a-z0-9][a-z0-9._-]{2,63})\"")

    /** [v] 在 [s] 里每一处(不重叠,从左往右)的位置。 */
    private fun slotRanges(s: String, v: String): List<IntRange> {
        if (v.isEmpty()) return emptyList()
        val out = mutableListOf<IntRange>()
        var i = s.indexOf(v)
        while (i >= 0) { out += i until i + v.length; i = s.indexOf(v, i + v.length) }
        return out
    }

    private fun occurrences(s: String, v: String): Int {
        var n = 0; var i = s.indexOf(v)
        while (i >= 0) { n++; i = s.indexOf(v, i + 1) }
        return n
    }

    /**
     * 途中碰到的、下次不一定再有的障碍(K5 第 ② 条);没有为 null,有就是记不下的原因码。只看引擎和模型在运行记录里明说的,不按屏上的字猜:
     * - `captcha`:模型报了验证码障碍(handle_obstacle),或执行入口因验证码把这一步交还了;
     * - `error_page`:模型报了出错、限制访问的页面(access_blocked);
     * - `permission_dialog`:用某个 App 用到一半弹出系统权限框、在框上动过手又回到这个 App(权限给过之后下次就不弹了)。
     *   整个任务就在安全中心、权限设置里办的不算。
     */
    internal fun obstacle(events: List<RunEvent>, tools: ToolIndex): String? {
        for (e in events) when (e) {
            is RunEvent.Barrier -> when (e.kind) {
                "captcha" -> return "captcha"
                "access_blocked" -> return "error_page"
            }
            is RunEvent.ToolResult -> if (CAPTCHA_REFUSED.containsMatchIn(e.resultJson)) return "captcha"
            else -> Unit
        }
        return if (permissionDialogMidway(events.filterIsInstance<RunEvent.ActionTarget>(), tools)) "permission_dialog" else null
    }

    private fun permissionDialogMidway(targets: List<RunEvent.ActionTarget>, tools: ToolIndex): Boolean {
        // 每一下动作落在哪个 App:打开 App、直达链接按打开后的那个,其余按动作前那一屏
        val apps = targets.map { t ->
            val verb = tools.verb(t.tool)
            if (verb == Verb.LaunchApp || verb == Verb.OpenLink) t.after.packageName ?: launched(t) else t.before.packageName
        }
        fun dialog(p: String?) = ai.xianhuang.agent.core.uistate.PermissionDialogs.isDialogPackage(p)
        for ((k, app) in apps.withIndex()) {
            if (!dialog(app)) continue
            val before = apps.take(k).filter { it != null && !dialog(it) }.toSet()
            if (apps.drop(k + 1).any { it != null && !dialog(it) && it in before }) return true
        }
        return false
    }

    private val CAPTCHA_REFUSED = Regex("\"error\"\\s*:\\s*\"" + ai.xianhuang.agent.core.action.Refusals.CAPTCHA_HANDBACK + "\"")

    /**
     * [allowAsk]:中途问过用户、用户答了的照样记(结果卡片的分享底稿、补分享、「还没分享的」预判都这样记),
     * 答的话由调用方并进 [goal](见 [ai.xianhuang.agent.core.lushu.ShareGoal]),照样只有在原话(含回答)里出现的字才记成槽。
     * 没答上(no_answer)、接手、花钱确认、付款照旧不记。
     */
    private fun spoils(e: RunEvent, tools: ToolIndex, allowAsk: Boolean, aux: Set<Int>): Boolean = when (e) {
        is RunEvent.Takeover -> true
        // 0721:用户点了同意的确认、引擎拦下没做的那一步(required/mismatch,没执行)、申报(决定为空)不作废;
        // 不同意、超时、被顶替、用户自己动手的照旧作废。回放时照样经确认关卡,同意不会被带进路书
        // 花钱、下单、发出去的确认照旧整条不记(路书不带这类动作)
        is RunEvent.Confirmation -> e.decision !in CONFIRM_KEEPS || e.action in MONEY_OR_OUTWARD
        is RunEvent.ToolResult -> if (tools.verb(e.tool) == Verb.RequestConfirmation) !APPROVED.containsMatchIn(e.resultJson)
            else (barred(e.tool, tools, allowAsk) && !auxiliary(e.tool, null, tools) && !(tools.verb(e.tool) == Verb.RunCommand && e.step in aux)) ||
            PROTECTED.containsMatchIn(e.resultJson) || PAYMENT_AUTH.containsMatchIn(e.resultJson)
        is RunEvent.State -> e.name in WAITING_STATES && !(allowAsk && e.name == "waiting_input")
        is RunEvent.Barrier -> e.kind == "payment"
        // 申报确认那次调用按它的结果认(上面 ToolResult:同意了不作废)
        is RunEvent.ModelReply -> e.tool?.let { tools.verb(it) != Verb.RequestConfirmation && barred(it, tools, allowAsk) && !auxiliary(it, e.argsJson, tools) } == true
        is RunEvent.ActionTarget -> barred(e.tool, tools, allowAsk) || (e.effective && isPayButton(e.target?.name))
        else -> false
    }

    /**
     * 第一次走到花钱 / 对外那一步的时刻(见 [record] 的截断):下单、付款、发送、提交的确认(同意了的、被拦下没做的、申报),
     * 付款障碍、验密页被拦、交给用户付款(hand_to_user reason=payment 及随后的接管)、点了收银台上的「确认支付」一类。
     * 用户拒绝、超时这类确认不在此列(照旧整条作废)。没有为 null。
     */
    internal fun moneyStepAt(events: List<RunEvent>, tools: ToolIndex): Long? = events.firstOrNull { e ->
        when (e) {
            is RunEvent.Confirmation -> e.action in MONEY_OR_OUTWARD && e.decision in CONFIRM_KEEPS
            is RunEvent.Barrier -> e.kind == "payment"
            is RunEvent.ToolResult -> PAYMENT_AUTH.containsMatchIn(e.resultJson)
            is RunEvent.Takeover -> e.reason == "payment"
            is RunEvent.ModelReply -> tools.verb(e.tool ?: "") == Verb.HandToUser && PAY_REASON.containsMatchIn(e.argsJson.orEmpty())
            is RunEvent.ActionTarget -> e.effective && isPayButton(e.target?.name)
            else -> false
        }
    }?.atMs

    private val PAY_REASON = Regex("\"reason\"\\s*:\\s*\"payment\"")

    /** 路线只记能回放的那种界面上的做法:用过别的能力(网页、沙箱、业务)里会改东西的工具,照着回放不完整。 */
    private fun barred(tool: String, tools: ToolIndex, allowAsk: Boolean = false): Boolean {
        val t = tools[tool] ?: return false
        if (allowAsk && t.verb == Verb.AskUser) return false
        if (t.verb in NO_ROUTE_VERBS) return true
        val routed = tools.names.mapNotNull { tools[it]?.takeIf { i -> i.routable }?.capability }.toSet()
        return t.capability != null && t.capability !in routed
    }

    /**
     * 只读的辅助调用:不碰任何一块屏、声明只读的工具([ai.xianhuang.agent.core.tool.ToolInfo.readsOnly]:查业务数据、
     * biz_batch、读沙箱文件),和命令只读的 run_command(读系统设置值、列 App,见 [ReadOnlyCommand])。
     * 它们不进路线(本来就不能回放),也不让整条作废。run_command 要看命令([argsJson] 为 null 时不算)。
     */
    fun auxiliary(tool: String, argsJson: String?, tools: ToolIndex): Boolean {
        val t = tools[tool] ?: return false
        if (t.readsOnly) return true
        return t.verb == Verb.RunCommand && ReadOnlyCommand.argsReadOnly(argsJson, tools)
    }

    /**
     * 运行里命令只读的 run_command 在哪几步:运行记录里它的结果只有工具名,按步号对上那一步模型的调用(只读的命令沙箱里一次一个,
     * 不和别的调用并行)。同一步记过不止一次 run_command 回复的不认。
     */
    private fun auxiliarySteps(events: List<RunEvent>, tools: ToolIndex): Set<Int> {
        val replies = events.filterIsInstance<RunEvent.ModelReply>().filter { tools.verb(it.tool) == Verb.RunCommand }
        return replies.groupBy { it.step }.filterValues { rs -> rs.size == 1 && auxiliary(rs[0].tool!!, rs[0].argsJson, tools) }.keys
    }

    private fun parse(s: String): JsonObject? = try { Json.parseToJsonElement(s) as? JsonObject } catch (e: Exception) { null }
}
