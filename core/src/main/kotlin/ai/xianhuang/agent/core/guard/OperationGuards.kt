package ai.xianhuang.agent.core.guard

import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.prompt.Feedback
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.floor

enum class Severity(val wire: String) { Warn("warn"), Stop("stop") }

/**
 * 守卫的一条结论。提醒([Severity.Warn])带 [nudge]:说清卡在哪、给几条出路的一段话(发给模型);叫停的没有。
 */
data class GuardVerdict(val code: String, val severity: Severity, val evidence: JsonObject, val nudge: String? = null) {
    fun toJson(): JsonObject = buildJsonObject {
        put("code", code); put("severity", severity.wire); put("evidence", evidence)
        nudge?.let { put("nudge", it) }
    }
}

/** 键排序后的稳定序列化,使参数顺序不影响签名。 */
private fun stable(e: JsonElement): String = when (e) {
    is JsonObject -> e.keys.sorted().joinToString(",", "{", "}") { "${JsonPrimitive(it)}:${stable(e[it]!!)}" }
    is JsonArray -> e.joinToString(",", "[", "]") { stable(it) }
    else -> e.toString()
}

private fun num(e: JsonElement?): Double? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

private val SWIPE_KEYS = listOf("startX", "startY", "endX", "endY")

/** 动作签名:忽略 reason,坐标按 50 取整,滑动只记方向。 */
fun actionSignature(tool: String, args: JsonObject): String {
    val n = args.toMutableMap()
    n.remove("reason")
    val x = num(n["x"]); val y = num(n["y"])
    if (x != null && y != null) {
        n["x"] = JsonPrimitive(floor(x / 50).toLong())
        n["y"] = JsonPrimitive(floor(y / 50).toLong())
    }
    val s = SWIPE_KEYS.map { num(n[it]) }
    if (s.all { it != null }) {
        val dx = s[2]!! - s[0]!!; val dy = s[3]!! - s[1]!!
        val vertical = abs(dy) >= abs(dx)
        n["swipeDirection"] = JsonPrimitive("${if (vertical) "V" else "H"}${if ((if (vertical) dy else dx) < 0) "-" else "+"}")
        SWIPE_KEYS.forEach { n.remove(it) }
    }
    return "$tool|${stable(JsonObject(n))}"
}

/**
 * 每次任务一份的操作守卫。只有动作确实没有效果、重复读取没有新内容、工具连续失败,或同一屏上同一个落点做了又做界面总回到原样时才提醒并最终叫停。
 * 相同的点击/滚动和已见过的界面指纹本身不代表停滞；新的页面或读取内容会清掉无进展计数。
 */
class OperationGuards(
    private val stepBudget: Int? = null,
    /**
     * 兜圈提醒(开关 SpeedFlags.loopGuard,默认关):记下先后到过的状态,回到同一状态、在两三个状态之间兜圈时提醒并最终叫停。
     * 关着时不记轨迹,这两种提醒不出现,和 0.7.2.1 一致。移植自 Mika 826037f90(Apache-2.0)。
     */
    private val trackTrail: Boolean = false,
) {
    /**
     * 正常任务不设步数上限,传进来的是 Int.MAX_VALUE:按它算,兜圈、回到同一状态的安全网门槛是几亿,永远到不了
     * (0.7.2.1 run5 兜到 115 步没人叫停)。这种任务按 [GuardRules.DEFAULT_BUDGET] 算门槛。
     */
    private val unlimited = stepBudget == Int.MAX_VALUE
    private val budget: Int? = stepBudget?.takeIf { !unlimited }

    private var frameId: String? = null
    private var frameHash: Long? = null
    private var acted = false
    /** 上一个动作已按它报的实际效果记过「有没有效果」:接着的界面不再按指纹重复记。 */
    private var effectNoted = false

    /** 连续没有效果的动作数。 */
    private var unchanged = 0
    private var unchangedWarnedAt = 0
    /** 同一轮无效果里,有几次是在控件树读不出操作位置时点的;单独滚动到底不借用这项证据提前停。 */
    private var treeBlindActions = 0

    /** 到过的每个界面状态(元素表指纹)。 */
    private val seenStates = HashSet<Long>()
    /** 自上次到过新状态起,回到各状态的次数与已提醒到的门槛。 */
    private val visits = HashMap<Long, Int>()
    private val visitsWarnedAt = HashMap<Long, Int>()
    /** 先后看到的各状态(相邻的不同),最近几个。 */
    private val trail = ArrayDeque<Long>()
    private var cycleWarnedAt = 0
    /** 自上次到过新状态起做了几个动作。 */
    private var sinceNewState = 0
    private var sinceNewWarnedAt = 0

    /** 任务的计数;画面每变一次 [epoch] 加一,各段读的计数据此作废。 */
    private val reads = GuardScope(canStop = true)
    /** 跨页面记住读过的内容；返回同一页时不把旧内容当作任务新进展。 */
    private val taskReads = HashSet<Long>()
    private var epoch = 0

    private var consecutiveFailures = 0
    private var unrecoverableFailures = 0
    private var lastUnrecoverableError: String? = null
    private val recentFailures = ArrayDeque<JsonObject>()

    var stop: GuardVerdict? = null
        private set
    val unchangedFrames: Int get() = unchanged
    var progressVersion: Long = 0
        private set

    /** 提醒附上卡在哪(guard.<code> 那条,填 [count])和出路;叫停的不附。 */
    private fun verdict(code: String, severity: Severity, evidence: JsonObject, count: Int, waysOut: Boolean = true, period: Int? = null): List<GuardVerdict> {
        val nudge = if (severity == Severity.Warn) listOfNotNull(
            if (period != null) Feedback.format(LEADS.getValue(code), "count" to count, "states" to period) else Feedback.format(LEADS.getValue(code), "count" to count),
            Feedback["guard.ways_out"].takeIf { waysOut },
        ).joinToString(" ") else null
        val v = GuardVerdict(code, severity, evidence, nudge)
        if (severity == Severity.Stop) stop = v
        return listOf(v)
    }

    private fun <T> ArrayDeque<T>.pushCapped(v: T, cap: Int = 10) { addLast(v); if (size > cap) removeFirst() }

    /** 保留调用入口；动作签名不参与停滞判定。 */
    fun beforeAction(tool: String, args: JsonObject, diagnostic: Boolean = false, scope: GuardScope = reads): List<GuardVerdict> {
        // 相同动作可以逐页读取新内容；仅凭动作签名不能判断任务停滞。
        return emptyList()
    }

    /** 上一个动作的落点([noteAction] 的 target),和它的效果是不是「只有焦点变了」。 */
    private var lastTarget: String? = null
    private var lastFocusOnly = false
    /** 连续点同一个落点、每下都只有焦点变化的次数(不含第一下)。 */
    private var sameTarget = 0
    private var sameTargetWarnedAt = 0
    /** 这一下的落点和上一下相同、上一下只有焦点变了:等这一下的效果报回后再判。 */
    private var pendingSame = false
    /**
     * 同一落点连点、每下只有小变化(不只是焦点:动图、唱片转动这类)的次数(含第一下)和上一下是不是这样。
     * 0.7.0.1 抖音 g2-B3:首启「上滑查看更多视频」引导盖着,搜索按钮点 5 次都只有 small_change,模型没认出引导层。
     */
    private var smallRun = 0
    private var lastSmall = false
    private var smallWarned = false

    /**
     * 一个会改变界面的动作要做了。[target] 是落点(元素的角色+名字+位置,或按 50 取整的坐标);不知道为 null。
     * 0.6.16 小米 14 淘宝:首页假搜索框点了十几次,每次只有焦点变化(small_change),无效果计数被清零,从没提醒过。
     */
    fun noteAction(target: String? = null, zone: String? = null) {
        actionZone = zone
        acted = true
        effectNoted = false
        sinceNewState += 1
        pendingSame = target != null && target == lastTarget && lastFocusOnly
        if (!pendingSame) { sameTarget = 0; sameTargetWarnedAt = 0 }
        if (target == null || target != lastTarget || !lastSmall) { smallRun = 0; smallWarned = false }
        lastTarget = target
        lastFocusOnly = false
        lastSmall = false
        pendingTarget = target != null
        noteSpot(target)
        noteUndo(target)
    }

    /**
     * 同一屏(界面指纹)上的同一个落点。[count]:期间没到过任何新状态、连着做了几遍;[carried]:在这之前到过新状态的那一遍(有就是 1);
     * [turn]:上次做时界面换到第几回;[known]:上次做时一共到过几个状态;[warnedAt]:已提醒到的门槛。
     */
    private class Spot(var count: Int = 0, var carried: Int = 0, var turn: Int = -1, var known: Int = 0, var warnedAt: Int = 0) {
        val total get() = count + carried
    }
    private val spots = HashMap<String, Spot>()
    /** 界面换过几回(拿到的界面指纹和上一份不同就加一)。 */
    private var turns = 0
    /** 这条提醒已经说到第几级,和说的时候一共到过几个状态。 */
    private var spotWarned = 0
    private var spotWarnedKnown = 0
    /** 这一下是「界面变过又回到同一屏、再做同一个落点」:等它的效果报回再给结论。 */
    private var spotDue: Pair<String, Spot>? = null

    /**
     * 同一屏、同一个落点,做了之后界面变过、又原样回到这一屏、再做一遍:第 [GuardRules.SAME_SPOT_LADDER] 遍提醒、叫停。默认生效,不看开关。
     * 0.7.2.1 正式服 S23 时钟:建闹钟页点「设置日期」→ 选 23 日 → 完成 → 回到建闹钟页日期没变 → 再点「设置日期」,转了约 9 分钟。
     * 每一下界面都变了(弹出日期框),无效果、只有焦点变化这几条都数不到;兜圈那条要开关 loopGuard 开着才数。
     * 两遍之间到过新状态的从头数,只把那一遍记成 1(逐条进不同的详情、每次都有新东西的不会被数上去);
     * 这一下本身没有效果的归无效果那条说。
     */
    private fun noteSpot(target: String?) {
        spotDue = null
        val at = frameHash ?: return
        if (target == null) return
        val s = spots.getOrPut("$at|$target") { Spot() }
        if (s.turn == turns) return
        val known = seenStates.size
        if (s.count > 0 && known > s.known) { s.count = 1; s.carried = 1; s.warnedAt = 0 } else s.count += 1
        s.turn = turns; s.known = known
        if (s.total > 1) spotDue = target to s
    }

    private fun spotVerdict(muted: Boolean): List<GuardVerdict> {
        val (target, s) = spotDue ?: return emptyList()
        spotDue = null
        if (muted) return emptyList()
        // 一圈里有好几个落点(点「设置日期」、选日子、点完成)都在重复:同一级只说一次,不连着提醒三条;到过新状态后重新说
        if (seenStates.size > spotWarnedKnown) spotWarned = 0
        val rung = GuardRules.climb(s.total, GuardRules.SAME_SPOT_LADDER, maxOf(s.warnedAt, spotWarned), canStop = true) ?: return emptyList()
        s.warnedAt = rung.threshold
        spotWarned = rung.threshold; spotWarnedKnown = seenStates.size
        return verdict("same_spot", rung.severity, buildJsonObject {
            put("sameScreen", true); put("count", s.total)
            // 落点是「包|角色|名字|位置」:名字留给收尾时说清卡在哪
            target.split('|').takeIf { it.size >= 4 && it[0] != "xy" }?.let { it[2].take(24) }?.takeIf { it.isNotBlank() }?.let { put("target", it) }
        }, s.total)
    }

    // ---------- 小幅调整(滚轮、步进) ----------

    /** 这一下落在哪一列 / 哪一行(见 ActionExecutor.adjustZone);不知道为 null。 */
    private var actionZone: String? = null
    /** 上一份界面的样子(数值抹掉后的指纹)。 */
    private var frameShape: Long? = null
    /** 上一个动作报的是没有效果。 */
    private var lastNoEffect = false
    /** 每个「样子|列」上小幅调整的次数、已提醒到的门槛。 */
    private class Adjust(var count: Int = 0, var warnedAt: Int = 0)
    private val adjusts = HashMap<String, Adjust>()
    /** 每个样子上一共调了几下;调过 [GuardRules.FINE_ADJUST_REENTRY] 下以上又离开过的记在 [adjustLeft],回来再调时提醒一次。 */
    private val adjustTotals = HashMap<Long, Int>()
    private val adjustLeft = HashSet<Long>()
    private val adjustReentryWarned = HashSet<Long>()

    /**
     * 小幅调整(fine_adjust):动作之后界面的样子没变、只有数值变了(拨了一格滚轮、点了一下步进),而且落在同一列 / 同一行上。
     * 每下界面都「变了」,无效果、同一落点只有焦点变化、同一屏做了又做这几条都数不到(值一直在变,每次都是新状态)。
     * 默认生效,不看开关。按「样子|列」累计,离开这一屏再回来接着数(换个办法失败又回来拨,不从头算)。
     * 拨号盘、计算器这类每下点不同键的,键分在几列上,一列上到不了门槛。
     */
    private fun fineAdjust(shape: Long, valueOnly: Boolean): List<GuardVerdict> {
        val zone = actionZone
        if (!valueOnly || zone == null) return emptyList()
        val total = (adjustTotals[shape] ?: 0) + 1
        adjustTotals[shape] = total
        val a = adjusts.getOrPut("$shape|$zone") { Adjust() }
        a.count += 1
        val out = mutableListOf<GuardVerdict>()
        // 「A 办法不成 → 换 B → 又回到 A」:在这一屏调过几下、离开过、又回来调,提醒一次
        if (shape in adjustLeft && adjustReentryWarned.add(shape)) {
            out += verdict("fine_adjust_again", Severity.Warn, buildJsonObject { put("count", total - 1); put("reentered", true) }, total - 1, waysOut = false)
        }
        val rung = GuardRules.climb(a.count, GuardRules.FINE_ADJUST_LADDER, a.warnedAt, canStop = true) ?: return out
        a.warnedAt = rung.threshold
        // 同一下不连着说两条:到了阶梯就只说阶梯那条
        if (rung.severity == Severity.Stop || out.isEmpty()) {
            out.clear()
            out += verdict("fine_adjust", rung.severity, buildJsonObject { put("count", a.count); put("zone", zone); put("valueOnly", true) }, a.count, waysOut = false)
        }
        return out
    }

    // ---------- 投递被拦(dispatch_*) ----------

    private var dispatchCode: String? = null
    private var dispatchFails = 0
    private var dispatchWarnedAt = 0

    /**
     * 写屏动作在投递前被拦(dispatch_target_changed 一类)连着出现,中间没有一个写屏动作做成(读屏成功不算):
     * 第 [GuardRules.DISPATCH_LADDER] 次提醒重新打开 App、叫停。默认生效。
     * 拦下的原因是无障碍服务断着(dispatch_accessibility_off)时结论叫 accessibility_off,阶梯一样,提醒的是等它连回、不是重开 App。
     */
    private fun dispatchBlocked(ok: Boolean?, error: String?): List<GuardVerdict> {
        if (ok != false || error == null || !error.startsWith("dispatch_")) return emptyList()
        if (error != dispatchCode) { dispatchCode = error; dispatchFails = 0; dispatchWarnedAt = 0 }
        dispatchFails += 1
        val rung = GuardRules.climb(dispatchFails, GuardRules.DISPATCH_LADDER, dispatchWarnedAt, canStop = true) ?: return emptyList()
        dispatchWarnedAt = rung.threshold
        // 无障碍服务断着拦下的单独一条:原因不在 App 的窗口,重开 App 没用,提醒和收尾都要说成「无障碍连不上」
        val code = if (error == ai.xianhuang.agent.core.action.DispatchCodes.ACCESSIBILITY_OFF) "accessibility_off" else "dispatch_blocked"
        return verdict(code, rung.severity, buildJsonObject { put("error", error); put("count", dispatchFails) }, dispatchFails, waysOut = false)
    }

    private fun dispatchCleared() { dispatchCode = null; dispatchFails = 0; dispatchWarnedAt = 0 }

    // ---------- 建了又删、删了又建(make_undo) ----------

    /** 这一下落点的类别(删 / 建 / 泛泛的确认),等 [result] 报回做成了才算数。 */
    private var undoPending: UndoKind? = null
    /** 一次「删」正在进行(点了删除,后面可能还跟着一下确认);下一个不属于它的动作要做时,才知道删完回到了哪一屏。 */
    private var removing = false
    /** 上一次「删」做完以后,又「建」过(打过字,或点过新建、添加、保存一类)。 */
    private var madeSince = false
    /** 「建了又删」之后回到的界面样子 → 第几遍。 */
    private val undoRounds = HashMap<Long, Int>()
    private var undoWarnedAt = 0
    /** 刚数到的这一遍,等下一份界面出来时给结论。 */
    private var undoDue: Int? = null

    /**
     * 建了又删(make_undo):建了一样东西(打了字,或点了新建、添加、保存一类),又把它删掉,删完回到的界面和上一回删完时一个样子
     * (数值抹掉后的指纹相同),这样算一遍;第 [GuardRules.MAKE_UNDO_LADDER] 遍提醒、叫停。默认生效,不看开关。
     * 0.7.2.1 正式服荣耀 AGI-AN00 时钟(hn_12–hn_18):一次性闹钟定不到明天,模型建一个、不对、删掉、换个办法再建,
     * 23 步、6 分 45 秒里删了 4 次自己建的调试闹钟。每一下界面都变了,每次建出来的名字、时间也不一样,
     * 无效果、同一屏做了又做、兜圈(要指纹相同)这几条都数不到。
     * 只删不建的(逐条清理列表)不数:两次删之间没有「建」。删的那一下没做成(被拦、没发出去)也不数。
     */
    private fun noteUndo(target: String?) {
        // 落点是「包|角色|名字|位置」;坐标点击、别的动作没有名字
        val name = target?.split('|')?.takeIf { it.size >= 4 && it[0] != "xy" }?.get(2)?.trim().orEmpty()
        val kind = UndoKind.of(name)
        // 删除(和紧跟着的确认)之后要做别的了:这时的界面就是删完回到的那一屏
        if (removing && kind != UndoKind.Remove && kind != UndoKind.Confirm) closeRemoval()
        undoPending = kind
    }

    private fun closeRemoval() {
        removing = false
        val made = madeSince
        madeSince = false
        val shape = frameShape ?: return
        if (!made) return
        val n = (undoRounds[shape] ?: 0) + 1
        undoRounds[shape] = n
        if (n > 1) undoDue = n
    }

    /** 这一下做成没有([ok] 不是 false 就算做成);[typed]:这一下是打字。 */
    private fun undoResult(ok: Boolean?, typed: Boolean) {
        val kind = undoPending
        undoPending = null
        if (ok == false) return
        when {
            kind == UndoKind.Remove -> removing = true
            kind == UndoKind.Confirm && removing -> Unit
            // 不跟在删除后面的「确定」是在存东西(编辑页右上角的 ✓):也算建
            kind == UndoKind.Make || kind == UndoKind.Confirm || typed -> madeSince = true
        }
    }

    private fun undoVerdict(): List<GuardVerdict> {
        val n = undoDue ?: return emptyList()
        undoDue = null
        // G-1:按钮名正则数出来的「建了又删」只提醒;叫停还要这几遍里没走到过新界面(批量逐条改、每条内容不同的不叫停)
        val rung = GuardRules.climb(n, GuardRules.MAKE_UNDO_LADDER, undoWarnedAt, canStop = sinceNewState >= GuardRules.MAKE_UNDO_STOP_STALE) ?: return emptyList()
        undoWarnedAt = rung.threshold
        return verdict("make_undo", rung.severity, buildJsonObject { put("count", n); put("madeThenRemoved", true) }, n, waysOut = false)
    }

    /** 这一下有落点(等它的效果报回再数 [smallRun])。 */
    private var pendingTarget = false

    /**
     * 同一落点连点 [COVERED_AFTER] 下,每下都只有小变化(不是只有焦点):只提醒一次「可能有引导层挡着」,不叫停
     * (有的按钮每点一下只多出一两项,是正常的)。只有焦点变化的走 [sameTargetVerdict]。
     */
    private fun coveredVerdict(kind: String, focusOnly: Boolean): List<GuardVerdict> {
        val small = pendingTarget && kind == SMALL_CHANGE && !focusOnly
        pendingTarget = false
        lastSmall = small
        if (!small) { smallRun = 0; smallWarned = false; return emptyList() }
        smallRun += 1
        if (smallRun < COVERED_AFTER || smallWarned) return emptyList()
        smallWarned = true
        return verdict("covered_target", Severity.Warn, buildJsonObject { put("sameTarget", true); put("smallChange", true); put("count", smallRun) }, smallRun, waysOut = false)
    }

    /** 同一落点连点、只有焦点变化的阶梯:提醒 2、4,叫停 6(第 3、5、7 下)。 */
    private fun sameTargetVerdict(): List<GuardVerdict> {
        if (!pendingSame) return emptyList()
        pendingSame = false
        sameTarget += 1
        val rung = GuardRules.climb(sameTarget, SAME_TARGET_LADDER, sameTargetWarnedAt, canStop = true) ?: return emptyList()
        sameTargetWarnedAt = rung.threshold
        return verdict("repeating_action", rung.severity, buildJsonObject { put("sameTarget", true); put("focusOnly", true); put("count", sameTarget + 1) }, sameTarget + 1)
    }

    /**
     * 动作报回的实际效果(effect 的 kind,见 core.uistate.EffectKind):no_effect 记一次「没有效果」,
     * 明显变了、换了 App 或换了页就从头计;小的局部变化也从头计。
     * 同一轮无效果中有两次 [treeBlind](控件树读不到操作位置、画面也没有可见变化)时先提醒,总次数到三次就叫停:
     * 既不能用控件树查隐藏状态,也不该换着坐标一直试。只有一次空树证据时仍走普通阶梯,
     * 不把之前无关的无效果(如滚动到底)当成「注入不响应」的佐证。
     * [focusOnly]:small_change 里只有输入焦点变了(元素表没增删改、没拨开关);同一落点这样连点走 repeating_action 阶梯。
     */
    fun effect(kind: String, treeBlind: Boolean = false, focusOnly: Boolean = false): List<GuardVerdict> {
        effectNoted = true
        lastNoEffect = kind == NO_EFFECT
        // 有写屏动作真的发出去了(报回了效果):投递被拦的计数从头来
        dispatchCleared()
        val stuck = kind == SMALL_CHANGE && focusOnly
        lastFocusOnly = stuck
        val same = if (stuck) sameTargetVerdict() else { pendingSame = false; sameTarget = 0; sameTargetWarnedAt = 0; emptyList() }
        val covered = coveredVerdict(kind, focusOnly)
        when (kind) {
            NO_EFFECT -> {
                unchanged += 1
                if (treeBlind) treeBlindActions += 1
            }
            else -> { resetNoEffect(); return same + covered + spotVerdict(muted = stuck) }
        }
        spotDue = null
        if (treeBlindActions >= 2) {
            return verdict("no_progress", if (unchanged >= 3) Severity.Stop else Severity.Warn, buildJsonObject {
                put("unchanged", unchanged); put("treeBlind", true); put("treeBlindActions", treeBlindActions)
            }, unchanged)
        }
        return noProgress()
    }

    private fun resetNoEffect() {
        unchanged = 0
        unchangedWarnedAt = 0
        treeBlindActions = 0
    }

    private fun noProgress(): List<GuardVerdict> {
        val rung = GuardRules.climb(unchanged, GuardRules.NO_EFFECT_LADDER, unchangedWarnedAt, canStop = true) ?: return emptyList()
        unchangedWarnedAt = rung.threshold
        return verdict("no_progress", rung.severity, buildJsonObject { put("unchanged", unchanged) }, unchanged)
    }

    /**
     * 模型拿到了一份界面(读界面,或动作结果里带的),[hash] 是它的指纹。只有「动过之后界面仍一样」才算没有效果
     * (动作已报过效果的不再重复记);单纯反复看不算。动作之后到了哪个状态还用来看回到同一状态、兜圈、一直没到新状态。
     */
    fun frame(id: String, hash: Long, shape: Long? = null): List<GuardVerdict> {
        if (frameId == id) return emptyList()
        val same = frameHash == hash
        val didAct = acted
        val noted = effectNoted
        val noEffect = lastNoEffect
        // 样子没变、指纹变了:只有数值变了
        val valueOnly = didAct && !same && shape != null && shape == frameShape && !(noted && noEffect)
        // 离开了一屏调过几下的滚轮:记下,回来再调时提醒
        frameShape?.let { prev -> if (shape != null && shape != prev && (adjustTotals[prev] ?: 0) >= GuardRules.FINE_ADJUST_REENTRY) adjustLeft += prev }
        acted = false
        effectNoted = false
        lastNoEffect = false
        frameId = id
        frameHash = hash
        if (shape != null) frameShape = shape
        val out = mutableListOf<GuardVerdict>()
        if (shape != null) out += fineAdjust(shape, valueOnly)
        actionZone = null
        if (!same) {
            pageChanged()
            turns += 1
            val fresh = seenStates.add(hash)
            if (trackTrail) {
                if (trail.lastOrNull() != hash) {
                    trail.addLast(hash)
                    while (trail.size > TRAIL_KEEP) trail.removeFirst()
                }
                if (fresh) progress() else out += arrived(hash)
                out += cycle()
            } else if (fresh) progress()
        }
        if (didAct && !noted) {
            if (same) { unchanged += 1; out += noProgress() } else resetNoEffect()
            out += spotVerdict(muted = same)
        }
        if (didAct) out += undoVerdict()
        // 旧界面本身不能证明失败，只提醒模型评估是否有新内容或换路线。
        if (didAct) out += noNewState()
        return out
    }

    /** 动作之后回到一个已到过的状态。正在兜圈时由 [cycle] 说,这里不重复。 */
    private fun arrived(hash: Long): List<GuardVerdict> {
        val n = (visits[hash] ?: 1) + 1
        visits[hash] = n
        if (GuardRules.cycle(trail.toList()) != null) return emptyList()
        val ladder = GuardRules.sameStateLadder(budget)
        // 没有步数上限的任务:经新页面一次次回到同一屏可能是在逐个处理(列表页 ↔ 各条详情),不叫停;
        // 这段时间一个新状态都没到过(在老地方打转)才叫停
        if (unlimited && n >= ladder.last() && sinceNewState < ladder.last()) return emptyList()
        val rung = GuardRules.climb(n, ladder, visitsWarnedAt[hash] ?: 0, canStop = true) ?: return emptyList()
        visitsWarnedAt[hash] = rung.threshold
        return verdict("same_state", rung.severity, buildJsonObject { put("visits", n) }, n)
    }

    private fun cycle(): List<GuardVerdict> {
        val c = GuardRules.cycle(trail.toList())
        if (c == null) { cycleWarnedAt = 0; return emptyList() }
        val rung = GuardRules.climb(c.rounds, GuardRules.cycleLadder(budget), cycleWarnedAt, canStop = true) ?: return emptyList()
        cycleWarnedAt = rung.threshold
        return verdict("state_cycle", rung.severity, buildJsonObject { put("states", c.period); put("rounds", c.rounds) }, c.rounds, period = c.period)
    }

    private fun noNewState(): List<GuardVerdict> {
        val rung = GuardRules.climb(sinceNewState, GuardRules.noNewStateLadder(budget), sinceNewWarnedAt, canStop = false) ?: return emptyList()
        sinceNewWarnedAt = rung.threshold
        return verdict("no_new_state", rung.severity, buildJsonObject { put("actions", sinceNewState) }, sinceNewState)
    }

    /**
     * 一次读屏/读网页/网页脚本:画面没变、也没做有效操作时反复读,读不出新东西(要找的东西不在这一页上)。
     * [fresh] 为 true 表示这次读到了之前没读到过的内容(如读整页换了起点),不算重读。
     * 换着工具、换着脚本读也算:页面没变,答案就是页面上现有的这些。
     * [window] 给了就在它里面单独计数(页面脚本一次调用里的读),不动任务的计数。
     */
    fun read(tool: String, fresh: Boolean, window: GuardScope = reads, fingerprint: Long? = null): List<GuardVerdict> {
        if (fresh) {
            if (fingerprint == null || taskReads.add(fingerprint)) progress()
            return emptyList()
        }
        window.sync(epoch)
        window.rereads += 1
        val n = window.rereads
        val rung = GuardRules.climb(n, GuardRules.REREAD_LADDER, window.warnedAt, window.canStop) ?: return emptyList()
        window.warnedAt = rung.threshold
        return verdict("read_loop", rung.severity, buildJsonObject {
            put("tool", tool); put("rereadsOfUnchangedPage", n)
        }, n)
    }

    /** 这份读到的结果是不是画面上次变化以来头一回读到。 */
    fun firstSeen(fingerprint: Long, window: GuardScope = reads): Boolean {
        window.sync(epoch)
        return window.seen.add(fingerprint)
    }

    /** 画面变了(或做了有效的操作):之前读到的不再作数(所有读的计数一起作废)。 */
    fun pageChanged() {
        epoch += 1
    }

    private fun progress() {
        progressVersion += 1
        resetNoEffect()
        sinceNewState = 0
        sinceNewWarnedAt = 0
        if (stop?.code == "no_progress" || stop?.code == "read_loop") stop = null
    }

    fun result(tool: String, content: JsonObject, neutral: Boolean = false): List<GuardVerdict> {
        val ok = StatusRead.guardOk(content)
        val countsAsFailure = (content["counts_as_failure"] as? JsonPrimitive)?.booleanOrNull
        val blocked = dispatchBlocked(ok, (content["error"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
        undoResult(ok, typed = tool.endsWith("type_text"))
        // G-2:ok:true 只表示派发出去、又明说界面没变(changed:false)的,不算做成:不清零也不加一,失败阶梯照旧
        val dispatchedOnly = ok == true && (content["changed"] as? JsonPrimitive)?.booleanOrNull == false
        if (dispatchedOnly && !neutral) return blocked
        if (neutral || countsAsFailure == false || ok != false) {
            consecutiveFailures = 0
            unrecoverableFailures = 0
            lastUnrecoverableError = null
            return blocked
        }
        val recoverable = (content["recoverable"] as? JsonPrimitive)?.booleanOrNull != false
        consecutiveFailures += 1
        // G-3:不可恢复的失败按同一个错误码连着数;换了错误码(三个网站各一次登录过期以外的不同问题)从 1 重数,只提醒不叫停
        val error = (content["error"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (!recoverable) {
            unrecoverableFailures = if (error != lastUnrecoverableError) 1 else unrecoverableFailures + 1
            lastUnrecoverableError = error
        }
        recentFailures.pushCapped(buildJsonObject {
            put("tool", tool); put("recoverable", recoverable)
            (content["error"] as? JsonPrimitive)?.takeIf { it.isString }?.let { put("error", it.content) }
        })
        val severity = GuardRules.failures(consecutiveFailures, unrecoverableFailures) ?: return blocked
        // 投递被拦已经叫停的:就按它收尾(说得清原因),不再让连续失败那条盖过去
        if (blocked.any { it.severity == Severity.Stop }) return blocked
        return blocked + verdict("too_many_failures", severity, buildJsonObject {
            put("consecutive", consecutiveFailures)
            put("unrecoverable", unrecoverableFailures)
            put("recent", JsonArray(recentFailures.toList().takeLast(5)))
        }, consecutiveFailures, waysOut = consecutiveFailures >= GuardRules.FAILURE_WAYS_OUT || unrecoverableFailures > 0)
    }

    private companion object {
        const val NO_EFFECT = "no_effect"
        const val SMALL_CHANGE = "small_change"
        /** 同一落点连点、每下只有焦点变化:第 3、5 下提醒,第 7 下叫停。 */
        val SAME_TARGET_LADDER = listOf(2, 4, 6)
        /** 同一落点连着几下都只有小变化,就提醒可能有引导层挡着。 */
        const val COVERED_AFTER = 3
        /** 记最近多少个状态(够看出最长的兜圈安全网)。 */
        const val TRAIL_KEEP = 64

        /** 各条提醒开头说卡在哪的那句(prompts/feedback/tools.md)。 */
        val LEADS = mapOf(
            "repeating_action" to "guard.repeating_action", "no_progress" to "guard.no_progress", "same_state" to "guard.same_state",
            "state_cycle" to "guard.state_cycle", "no_new_state" to "guard.no_new_state", "read_loop" to "guard.read_loop",
            "too_many_failures" to "guard.too_many_failures", "covered_target" to "guard.covered_target", "same_spot" to "guard.same_spot",
            "fine_adjust" to "guard.fine_adjust", "fine_adjust_again" to "guard.fine_adjust_again", "dispatch_blocked" to "guard.dispatch_blocked",
            "make_undo" to "guard.make_undo", "accessibility_off" to "guard.accessibility_off",
        )
    }
}

/** 落点名字的类别(给 make_undo 用):删、建、泛泛的确认。只看按钮上的短名字,长句子(说明文字、带「删除」的开关)不算。 */
internal enum class UndoKind {
    Remove, Make, Confirm;

    companion object {
        private const val MAX_NAME = 12
        private val REMOVE = Regex("^(?:确认|确定|仍然|仍要|永久|彻底|立即)?(?:删除|移除|删掉)|^(?i:delete|remove)\\b")
        private val MAKE = Regex("^(?:新建|添加|新增|创建|保存|存储|完成|\\+|＋)|^(?i:add|new|create|save|done)\\b")
        private val CONFIRM = Regex("^(?:确定|确认|好|好的|是|(?i:ok|yes))$")

        fun of(name: String): UndoKind? {
            val n = name.trim()
            if (n.isEmpty() || n.length > MAX_NAME) return null
            return when {
                REMOVE.containsMatchIn(n) -> Remove
                CONFIRM.matches(n) -> Confirm
                MAKE.containsMatchIn(n) -> Make
                else -> null
            }
        }
    }
}

/**
 * 一段计数:最近的动作签名(重复操作),读到过的结果指纹、又读了一遍没变的页面的次数。
 * [canStop] 为 false 时最多提醒,不叫停任务。读的计数在画面变了([OperationGuards.pageChanged])时作废重计。
 */
class GuardScope(val canStop: Boolean) {
    internal val loop = ArrayDeque<String>()
    internal var loopWarnedAt = 0
    internal val seen = HashSet<Long>()
    internal var rereads = 0
    internal var warnedAt = 0
    private var epoch = 0

    internal fun sync(now: Int) {
        if (now == epoch) return
        epoch = now
        seen.clear(); rereads = 0; warnedAt = 0
    }
}
