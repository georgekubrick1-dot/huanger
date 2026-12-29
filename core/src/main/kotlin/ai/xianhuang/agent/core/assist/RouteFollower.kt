package ai.xianhuang.agent.core.assist

import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.interfaces
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.math.hypot

/**
 * 安全规则(四步法第 5 样):拦付款、删除、发送、授权。一直开着,不进模型的选择范围;引擎照着点(playway_follow)、
 * 抄近路的规则(rule_run)经过的每一步也要先过它。执行入口自己的确认关卡、PaymentAuth、DeferredPay 照旧生效,这里是多一层。
 */
object SafetyRules {
    /**
     * 付款只认真正的下单 / 付款按钮(0724 §7-4):立即购买、去结算、提交订单、确认支付这类按钮名,
     * 或整个控件名就是「支付」「付款」「买单」(可带「立即 / 确认 / 去」和金额)。
     * 「支付宝会员」、商品卡上的价格行(「分期付款 限购1件 ¥909」)、「3万+人付款」这类是内容不是按钮,不算。
     * 按钮名都短:去空白后超过 [PAY_MAX_LEN] 字的是卡片、整行文字,不按付款判。
     */
    private val PAY_BUTTON = Regex("立即购买|立即下单|确认下单|提交订单|去结算|确认支付|确认付款|立即支付|立即付款|去支付|去付款|下单并支付|免密支付|收银台|呼叫|叫车|立即打车")
    private val PAY_WORD = Regex("^(?:立即|确认|去)?(?:支付|付款|买单|先用后付|月付)(?:[¥￥]?\\d+(?:\\.\\d+)?元?)?$")
    private const val PAY_MAX_LEN = 12

    val WORDS: Map<String, Regex> = mapOf(
        "delete" to Regex("删除|清空|移除|注销|退出登录|取消订单"),
        "send" to Regex("发送|发布|评论|私信|分享给|转发"),
        "authorize" to Regex("授权|同意并|允许|开通|领取|领券|一键登录|立即登录"),
    )

    /** [label] 是不是下单 / 付款按钮(见 [PAY_BUTTON]、[PAY_WORD])。 */
    fun pay(label: String): Boolean {
        val t = label.filterNot(Char::isWhitespace)
        if (t.isEmpty() || t.length > PAY_MAX_LEN) return false
        return PAY_WORD.matches(t) || PAY_BUTTON.containsMatchIn(t)
    }

    /** [label] 命中哪一类(pay/delete/send/authorize);都不命中为 null。 */
    fun hit(label: String?): String? {
        val t = label?.trim().orEmpty()
        if (t.isEmpty()) return null
        if (pay(t)) return "pay"
        return WORDS.entries.firstOrNull { it.value.containsMatchIn(t) }?.key
    }
}

/** 照着点一次的结果:[done] 做成了几步,[stop] 停的原因(走完为 null),[steps] 每步一句说明。 */
data class FollowResult(val done: Int, val total: Int, val stop: String?, val steps: List<String>, val safety: String? = null)

/**
 * 引擎照着 [AssistRoute] 点:每步读屏 → 按路书的精确定位或控件名找唯一的目标 → 过 [SafetyRules] → 经 [ActionExecutor](来源 Replay,
 * 守卫、确认关卡、付款保护照旧)执行 → 核这一步「到了哪一页」。任何一处对不上就停,交还模型。不调模型。
 * 同名控件按 near/index/录的位置消歧,仍不唯一以 [AMBIGUOUS] 停;路书写的是位置/图标描述又认不出控件时以 [DESCRIPTIVE] 停。
 */
class RouteFollower(
    private val tools: ToolDispatcher,
    private val executor: ActionExecutor,
    private val pause: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    private var seq = 0

    suspend fun follow(route: AssistRoute, values: Map<String, String>, from: Int = 0): FollowResult {
        val lines = mutableListOf<String>()
        val total = route.steps.size
        for (i in from until total) {
            val s = route.steps[i]
            val stop: String? = try { one(route, s, values, lines) } catch (e: CancellationException) { throw e } catch (e: Exception) { "error: ${e.message}" }
            if (stop != null) {
                val safety = stop.removePrefix("safety:").takeIf { stop.startsWith("safety:") }
                return FollowResult(i, total, "step ${i + 1}: $stop", lines, safety)
            }
        }
        return FollowResult(total, total, null, lines)
    }

    /** 做一步;对不上返回原因。 */
    private suspend fun one(route: AssistRoute, s: AssistStep, values: Map<String, String>, lines: MutableList<String>): String? {
        when (s.action) {
            "wait" -> { pause(WAIT_MS); lines += "waited"; return pageCheck(s) }
            "back" -> { val t = name(Verb.Back) ?: return "no back tool"; exec(t, JsonObject(emptyMap()))?.let { return it } }
            "scroll" -> { val t = name(Verb.Scroll) ?: return "no scroll tool"; exec(t, buildJsonObject { put("direction", s.text ?: "down") })?.let { return it } }
            "launch" -> { val t = name(Verb.LaunchApp) ?: return "no launch tool"; exec(t, buildJsonObject { put("package", route.packageName) })?.let { return it } }
            "tap" -> tap(s, values)?.let { return it }
            "type" -> type(s, values, lines)?.let { return it }
            else -> return "unknown action ${s.action}"
        }
        lines += describe(s, values)
        return pageCheck(s)
    }

    private suspend fun tap(s: AssistStep, values: Map<String, String>): String? {
        val label = AssistRoutes.fill(s.target, values)
        val exact = AssistRoutes.fill(s.name, values)
        if (label == null && exact == null) return "tap has no target"
        if (!s.searchBox) (SafetyRules.hit(exact) ?: SafetyRules.hit(label))?.let { return "safety:$it 「${exact ?: label}」" }
        val (snap, pick) = settle { snap -> if (s.searchBox) searchEntry(snap, label)?.let { Pick.Found(it) } ?: Pick.Missing else locate(snap, label, false, s, values) }
            ?: return "screen unreadable"
        val target = when (pick) {
            is Pick.Found -> pick.element
            is Pick.Ambiguous -> return ambiguous(exact ?: label, pick.count)
            Pick.Missing -> return if (s.searchBox) "search box not found (route marked 「$label」 as its placeholder)" else missing(exact ?: label)
        }
        SafetyRules.hit(target.name)?.takeIf { s.searchBox }?.let { return "safety:$it 「${target.name}」" }
        val tool = name(Verb.Tap) ?: return "no tool"
        return exec(tool, buildJsonObject { put("ref", target.ref); put("snapshotId", snap.snapshotId) })
    }

    /**
     * 输入步。路书的 [AssistStep.target] 常是搜索框里显示的占位词/滚动提示词(会换,如淘宝闪购的「奶茶」),首页那个框也常常
     * 只是个按钮:屏上没有对得上的输入框时,先点搜索框进入输入态,再往(获得焦点的/唯一的)输入框里输。
     */
    private suspend fun type(s: AssistStep, values: Map<String, String>, lines: MutableList<String>): String? {
        val label = AssistRoutes.fill(s.target, values)
        val text = AssistRoutes.fill(s.text, values) ?: return "missing value for 「${s.text}」"
        SafetyRules.hit(label)?.takeIf { !s.searchBox }?.let { return "safety:$it 「$label」" }
        // 屏上没有对得上的输入框、但有一个要先点开的搜索框入口时,不必等加载,直接去点
        val entryReady = { sn: ScreenSnapshot -> searchEntry(sn, label)?.editable == false }
        var (snap, pick) = settle(ready = entryReady) { locate(it, if (s.searchBox) null else label, true, s, values) } ?: return "screen unreadable"
        if (pick !is Pick.Found) {
            val entry = searchEntry(snap, label)
            if (entry != null && !entry.editable) {
                SafetyRules.hit(entry.name)?.let { return "safety:$it 「${entry.name}」" }
                val tapTool = name(Verb.Tap) ?: return "no tool"
                exec(tapTool, buildJsonObject { put("ref", entry.ref); put("snapshotId", snap.snapshotId) })?.let { return "tapping the search box: $it" }
                lines += "tapped the search box"
                val again = settle { locate(it, null, true, s, values) } ?: return "screen unreadable"
                snap = again.first; pick = again.second
            }
        }
        val target = when (pick) {
            is Pick.Found -> pick.element
            is Pick.Ambiguous -> return ambiguous(label ?: "input field", pick.count)
            Pick.Missing -> return if (label != null) missing(label) else "no input field found"
        }
        val tool = name(Verb.TypeText) ?: return "no tool"
        return exec(tool, buildJsonObject { put("text", text); put("ref", target.ref); put("snapshotId", snap.snapshotId) })
    }

    /** 读屏并找目标;找不到时页面可能还在加载,等一会儿再读(不唯一不等,等了也不会变唯一)。 */
    private suspend fun settle(ready: (ScreenSnapshot) -> Boolean = { false }, find: (ScreenSnapshot) -> Pick): Pair<ScreenSnapshot, Pick>? {
        var snap = read() ?: return null
        var pick = find(snap)
        var tries = 0
        while (pick == Pick.Missing && !ready(snap) && tries++ < LOAD_RETRIES) { pause(LOAD_WAIT_MS); snap = read() ?: break; pick = find(snap) }
        return snap to pick
    }

    private suspend fun exec(tool: String, args: JsonObject): String? {
        val out = executor.run(Part.ToolCall("follow-${++seq}", tool, args.toString()), Origin.Replay)
        when (out) {
            is ActionOutcome.Refused -> return "refused by ${out.code}" + (if (out.code.startsWith("confirmation")) " (needs the user's confirmation)" else "")
            is ActionOutcome.Cancelled -> return "cancelled"
            is ActionOutcome.Ran -> if (out.exec.outcome != null || !StatusRead.executed(out.exec.content))
                return "action failed: " + ((out.exec.content["error"] as? JsonPrimitive)?.contentOrNull ?: "unknown")
        }
        return null
    }

    private suspend fun pageCheck(s: AssistStep): String? {
        if (s.page.isEmpty()) return null
        repeat(PAGE_RETRIES) {
            val snap = read()
            if (pageShows(snap?.elements?.map { it.name }.orEmpty(), s.page)) return null
            pause(PAGE_WAIT_MS)
        }
        return "expected page 「${s.page.joinToString("/")}」 did not show"
    }

    private fun name(v: Verb): String? = tools.index.nameOf(v, tools.surface)

    private suspend fun read(): ScreenSnapshot? = try {
        val dump = name(Verb.ListElements) ?: return null
        val r = tools.executeRead(Part.ToolCall("follow-read-${++seq}", dump, "{}"), 0)
        (r.content["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let {
            tools.interfaces.snapshotFor(tools.declared(dump), JsonObject(mapOf("snapshotId" to JsonPrimitive(it))))
        }
    } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    /** 在一屏里找目标的结果。 */
    sealed interface Pick {
        data class Found(val element: UiElement) : Pick
        data class Ambiguous(val count: Int) : Pick
        data object Missing : Pick
    }

    companion object {
        const val WAIT_MS = 1_500L
        const val LOAD_RETRIES = 4
        const val LOAD_WAIT_MS = 600L
        const val PAGE_RETRIES = 4
        const val PAGE_WAIT_MS = 700L
        /** 按录的位置/锚点认时允许的偏差(0–999 坐标,约屏宽 15%)。 */
        const val NEAR = 150.0

        /** 停下原因的前缀:路书写的是位置/图标描述而不是控件名,屏上也没有这个名字的控件。 */
        const val DESCRIPTIVE = "descriptive_target"
        const val AMBIGUOUS = "ambiguous_target"

        /** 方位、图标、「第几个」一类的描述词:路书 target 带这些又认不出控件时,多半是卡片里的描述,不是控件名。 */
        private val DESCRIPTIVE_WORDS = Regex(
            "顶部|底部|顶上|左边|右边|左侧|右侧|上方|下方|上面|下面|中间|中部|旁边|角落|[左右][上下]角|图标|放大镜|搜索框|输入框|.栏|按钮|那个|" +
                "第[一二三四五六七八九十0-9]+[个张条项家]|小.{0,3}[图标]")

        fun descriptive(label: String?): Boolean = label != null && DESCRIPTIVE_WORDS.containsMatchIn(label.trim())

        private fun missing(label: String?): String =
            if (descriptive(label)) "$DESCRIPTIVE 「$label」: the route describes a position or icon, not a control name, and no control with that name is on screen; handing back without tapping"
            else "control 「$label」 not found"

        private fun ambiguous(label: String?, n: Int): String =
            "$AMBIGUOUS 「$label」 matches $n controls and the route's page/near/index hints could not tell them apart; did not tap"

        /** 比较时去掉数字和空白:页面特征、控件名里的日期、计数、角标天天在变。 */
        internal fun norm(s: String): String = s.filterNot { it.isDigit() || it.isWhitespace() }

        /** 页面特征任一出现即算到了;特征去掉数字后没有字(只剩「/」「:」之类)的不算数,全都不算数时不核。 */
        internal fun pageShows(names: List<String>, page: List<String>): Boolean {
            val want = page.map(::norm).filter { p -> p.any { it.isLetter() } }
            if (want.isEmpty()) return true
            val have = names.map(::norm)
            return want.any { p -> have.any { it.contains(p) } }
        }

        /** 旧接口:只按名字找,唯一才返回。 */
        internal fun find(s: ScreenSnapshot, label: String, editable: Boolean): UiElement? =
            (locate(s, label, editable, null) as? Pick.Found)?.element

        /**
         * 找这一步要点/要输的控件。先按路书的精确定位([AssistStep.name]/[AssistStep.resourceId]/[AssistStep.role]),
         * 再按 [label]:名字(或输入框提示语)完全相同、包含它且不长出太多、去掉数字后相同。哪一档先有候选就在那一档里认,
         * 不往更松的档退。候选几个时用 [narrow] 消歧;仍不唯一就是 [Pick.Ambiguous](不乱点)。
         * 输入步只找能输入的控件(没有名字对上的时取获得焦点的那个、或唯一的那个)。
         */
        internal fun locate(s: ScreenSnapshot, label: String?, editable: Boolean, step: AssistStep?, values: Map<String, String> = emptyMap()): Pick {
            val pool = if (editable) s.elements.filter { it.editable } else s.elements
            val exact = step?.name?.let { AssistRoutes.fill(it, values) ?: it }?.trim()
            val tiers = buildList {
                if (step != null && (exact != null || step.resourceId != null)) add(pool.filter { e ->
                    (exact == null || e.name.trim() == exact || e.placeholder?.trim() == exact) &&
                        (step.resourceId == null || e.resourceId == step.resourceId) && (step.role == null || e.role == step.role)
                })
                val l = label?.trim()?.takeIf { it.isNotEmpty() }
                if (l != null) {
                    add(pool.filter { it.name.trim() == l || it.placeholder?.trim() == l })
                    add(pool.filter { it.name.contains(l) && it.name.length <= l.length + 12 })
                    norm(l).takeIf { it.isNotEmpty() && it != l }?.let { n -> add(pool.filter { norm(it.name) == n }) }
                }
            }
            tiers.firstOrNull { it.isNotEmpty() }?.let { return narrow(s, it, step) }
            if (editable) {
                pool.singleOrNull()?.let { return Pick.Found(it) }
                pool.filter { it.focused }.singleOrNull()?.let { return Pick.Found(it) }
            }
            return Pick.Missing
        }

        /**
         * 几个同名候选里认一个:父子同名算一个 → 离 [AssistStep.near] 锚点最近且明显更近的 → 第 [AssistStep.index] 个
         * (录了位置时还要没挪远)→ 只有一个离录的位置 [AssistStep.bounds] 近 → 只有一个可点。都认不出就不唯一。
         */
        internal fun narrow(s: ScreenSnapshot, c: List<UiElement>, step: AssistStep?): Pick {
            one(c)?.let { return Pick.Found(it) }
            if (step == null) return Pick.Ambiguous(c.size)
            val near = step.near?.trim()?.takeIf { it.isNotEmpty() }
            if (near != null) {
                val anchors = s.elements.filter { it !in c && it.bounds.size == 4 && (it.name.trim() == near || it.name.contains(near)) }
                if (anchors.isNotEmpty()) {
                    val d = c.filter { it.bounds.size == 4 }.map { e -> e to anchors.minOf { a -> dist(e.bounds, a.bounds) } }.sortedBy { it.second }
                    if (d.size == 1 || (d.size > 1 && d[0].second < d[1].second * 0.67)) return Pick.Found(d[0].first)
                }
            }
            val rec = step.bounds?.takeIf { it.size == 4 }
            step.index?.let { i ->
                c.getOrNull(i)?.let { e -> if (rec == null || (e.bounds.size == 4 && dist(e.bounds, rec) <= NEAR)) return Pick.Found(e) }
            }
            if (rec != null) c.filter { it.bounds.size == 4 && dist(it.bounds, rec) <= NEAR }.singleOrNull()?.let { return Pick.Found(it) }
            c.filter { it.clickable }.singleOrNull()?.let { return Pick.Found(it) }
            return Pick.Ambiguous(c.size)
        }

        /**
         * 搜索框(入口):自己是搜索框控件、名字是提示语、或名字/提示语正好是路书写的占位词的那个;几个时取唯一的搜索框控件。
         */
        internal fun searchEntry(s: ScreenSnapshot, label: String?): UiElement? {
            val l = label?.trim()?.takeIf { it.isNotEmpty() }
            val c = s.elements.filter { it.searchField || it.hint || (l != null && (it.name.trim() == l || it.placeholder?.trim() == l)) }
            one(c)?.let { return it }
            return c.filter { it.searchField }.singleOrNull() ?: c.filter { it.editable }.singleOrNull()
        }

        private fun dist(a: List<Int>, b: List<Int>): Double =
            hypot((a[0] + a[2]) / 2.0 - (b[0] + b[2]) / 2.0, (a[1] + a[3]) / 2.0 - (b[1] + b[3]) / 2.0)

        /** 只有一个就是它;几个都嵌在同一个最外层框里(父子同名)时取那层(优先可点的);否则不唯一。 */
        private fun one(c: List<UiElement>): UiElement? {
            if (c.size == 1) return c.single()
            if (c.isEmpty()) return null
            fun inside(a: UiElement, b: UiElement) = a.bounds.size == 4 && b.bounds.size == 4 &&
                a.bounds[0] >= b.bounds[0] && a.bounds[1] >= b.bounds[1] && a.bounds[2] <= b.bounds[2] && a.bounds[3] <= b.bounds[3]
            val outer = c.filter { o -> c.all { inside(it, o) } }
            if (outer.isEmpty()) return null
            return outer.firstOrNull { it.clickable } ?: outer.first()
        }

        fun describe(s: AssistStep, values: Map<String, String>): String = when (s.action) {
            "tap" -> if (s.searchBox) "tapped the search box" else "tapped 「${AssistRoutes.fill(s.name ?: s.target, values)}」"
            "type" -> "typed 「${AssistRoutes.fill(s.text, values)}」"
            "launch" -> "opened the app"
            else -> s.action
        }
    }
}
