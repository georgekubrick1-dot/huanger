package ai.xianhuang.agent.core.lushu

import ai.xianhuang.agent.core.action.SettingChange
import ai.xianhuang.agent.core.action.SettingToggle
import ai.xianhuang.agent.core.memory.SensitiveFilter
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.MAX_ROUTE_STEPS
import ai.xianhuang.agent.core.replay.RouteAnchors
import ai.xianhuang.agent.core.replay.RouteStep
import ai.xianhuang.agent.core.replay.Selector
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 录制时收到的一件事。都带着发生在哪块屏([displayId])、哪个包([packageName]):不是录制用的后台屏、
 * 或是闲晃自己的界面(「正在录制」提示、录制页)的,一律不记。
 */
sealed interface RecordedInput {
    val displayId: Int
    val packageName: String?

    /** 开始录制时在后台屏上打开了目标 App。 */
    data class Launch(override val displayId: Int, override val packageName: String) : RecordedInput

    /** 用户在后台屏的画面上点了一下;[x]/[y] 是 0–999 的相对位置。 */
    data class Tap(override val displayId: Int, override val packageName: String?, val x: Int, val y: Int) : RecordedInput

    /** 用户在画面上滑了一下,[direction] 是内容移动的方向(up/down/left/right,同 phone_scroll)。 */
    data class Swipe(override val displayId: Int, override val packageName: String?, val direction: String) : RecordedInput

    /** 用户点了录制页上的「返回」。 */
    data class Back(override val displayId: Int, override val packageName: String?) : RecordedInput

    /**
     * 用户长按了一下;[x]/[y] 是 0–999 的相对位置。有位置就记成一步带 holdMs 的点按(0732 修法 G2:删闹钟、撤回消息靠长按进多选或菜单);
     * 没有位置(旧调用方)才只数一下。
     */
    data class LongPress(override val displayId: Int, override val packageName: String?, val x: Int = -1, val y: Int = -1) : RecordedInput

    /**
     * 无障碍报来输入框里的字变了:[text] 是框里现在的全文,只在内存里用;[password] 是密码框。
     * [fieldId]/[fieldBounds] 用来认出是不是同一个框(连着打字合成一步)。
     */
    data class Typed(
        override val displayId: Int, override val packageName: String?, val text: String, val password: Boolean,
        val fieldId: String?, val fieldBounds: List<Int>,
    ) : RecordedInput
}

/**
 * 把录制中的操作记成路线步骤(结构和 [ai.xianhuang.agent.core.replay.RouteRecorder] 记下的一样:选择器、前后锚点、输入写成 `{n}`)。
 * 状态在 [session] 里(会落盘);输入的原文只在 [typedValues](内存,不落盘);
 * 动作后的锚点要等下一屏读到([screen])才补上。
 *
 * 只在 [RecordingMachine.collects] 时收事件;后台屏以外、闲晃自己的包([ownPackage])上的事件一律丢掉。
 */
class RecordingTape(
    session: RecordingSession,
    private val recordingDisplay: Int,
    private val ownPackage: String,
    tools: ToolIndex,
) {
    var session: RecordingSession = session
        private set

    /** 每个输入槽此刻的字,按 `{1}`、`{2}` 的顺序;只在内存里。密码框、敏感的字是空串。 */
    private val values = mutableListOf<String>()
    val typedValues: List<String> get() = values.toList()

    /** 此刻后台屏上的那一屏(最近一次读到的)。 */
    var current: ScreenSnapshot? = null
        private set

    /** 最后一步动作之前的那一屏:下一屏读到时据此算动作后新出现的锚点。 */
    private var pendingBefore: ScreenSnapshot? = null
    private var pendingAfter = false
    private var lastField: String? = null

    private val tap = tools.nameOf(Verb.Tap, PHONE)!!
    private val type = tools.nameOf(Verb.TypeText, PHONE)!!
    private val scroll = tools.nameOf(Verb.Scroll, PHONE)!!
    private val back = tools.nameOf(Verb.Back, PHONE)!!
    private val launch = tools.nameOf(Verb.LaunchApp, PHONE)!!

    /** 换成状态机给的新阶段(暂停、继续、停下):步骤不动。 */
    fun phase(s: RecordingSession) {
        session = s.copy(steps = session.steps, typedSlots = session.typedSlots, secretInput = session.secretInput,
            skipped = session.skipped, truncated = session.truncated, settings = session.settings)
    }

    /** 这件事该不该记:正在录、在录制用的后台屏上、不是闲晃自己的界面。 */
    fun accepts(i: RecordedInput): Boolean =
        RecordingMachine.collects(session) && i.displayId == recordingDisplay && i.packageName != ownPackage &&
            (current?.packageName == null || current?.packageName != ownPackage)

    /** 后台屏读到了新的一屏:补上一步动作之后的锚点。暂停时也要读(继续之后的「动作前」要对)。 */
    fun screen(s: ScreenSnapshot) {
        if (s.packageName == ownPackage) return
        // 拨过的开关:动作之后读到的样子(同一屏上还看得到那一行时)
        val last = session.settings.lastOrNull()
        if (last != null && last.packageName == s.packageName) {
            SettingToggle.stateOf(s, last.label)?.let { now -> session = session.copy(settings = session.settings.dropLast(1) + last.copy(after = now)) }
        }
        if (pendingAfter && session.steps.isNotEmpty()) {
            val after = clean(RouteAnchors.after(pendingBefore, s), null)
            val last = session.steps.last()
            if (after.texts.isNotEmpty() || last.after.packageName == null) {
                session = session.copy(steps = session.steps.dropLast(1) + last.copy(after = after))
            }
            if (after.texts.isNotEmpty()) pendingAfter = false
        }
        current = s
    }

    /** 收一件事;不该记的原样返回 false。 */
    fun input(i: RecordedInput, now: Long): Boolean {
        if (!accepts(i)) return false
        when (i) {
            is RecordedInput.Launch -> add(RouteStep(launch, obj("package" to i.packageName), null, Anchors(null, emptyList()), Anchors(i.packageName, emptyList())), now)
            is RecordedInput.Tap -> {
                val s = current
                val e = s?.let { RouteAnchors.elementAt(it, i.x, i.y) }
                // 认不出点的是哪个控件时只记位置(和模型按坐标点的一样);认得出就按控件认,不留坐标
                val args = if (e == null) JsonObject(mapOf("x" to JsonPrimitive(i.x), "y" to JsonPrimitive(i.y))).toString() else "{}"
                SettingToggle.find(s, e)?.let { hit -> session = session.copy(settings = session.settings + SettingChange(hit.label, hit.packageName, hit.checked)) }
                add(RouteStep(tap, args, e?.let { selector(s!!, it) }, before(s, e), Anchors(s?.packageName, emptyList())), now)
            }
            is RecordedInput.Swipe -> {
                if (i.direction !in DIRECTIONS) return false
                add(RouteStep(scroll, obj("direction" to i.direction), null, before(current, null), Anchors(current?.packageName, emptyList())), now)
            }
            is RecordedInput.Back -> add(RouteStep(back, "{}", null, before(current, null), Anchors(current?.packageName, emptyList())), now)
            is RecordedInput.LongPress -> {
                if (i.x !in 0..999 || i.y !in 0..999) { session = session.copy(skipped = session.skipped + 1, updatedAt = now); lastField = null; return true }
                val s = current
                val e = s?.let { RouteAnchors.elementAt(it, i.x, i.y) }
                val hold = "holdMs" to JsonPrimitive(LONG_PRESS_HOLD_MS)
                val args = JsonObject(if (e == null) mapOf("x" to JsonPrimitive(i.x), "y" to JsonPrimitive(i.y), hold) else mapOf(hold)).toString()
                add(RouteStep(tap, args, e?.let { selector(s!!, it) }, before(s, e), Anchors(s?.packageName, emptyList())), now)
            }
            is RecordedInput.Typed -> typed(i, now)
        }
        return true
    }

    private fun typed(i: RecordedInput.Typed, now: Long) {
        val key = i.fieldId ?: i.fieldBounds.joinToString(",")
        val secret = i.password || (i.text.isNotBlank() && SensitiveFilter.hit(i.text) != null)
        val last = session.steps.lastOrNull()
        val sameField = lastField == key && last?.tool == type
        if (sameField) {
            val n = slotOf(last!!) ?: return
            if (i.text.isBlank()) {
                // 打了又删光:这一步不算
                values[n - 1] = ""
                session = session.copy(steps = session.steps.dropLast(1), updatedAt = now)
                lastField = null
                return
            }
            values[n - 1] = if (secret) "" else i.text
            session = session.copy(secretInput = session.secretInput || secret, updatedAt = now)
            pendingAfter = true
            return
        }
        if (i.text.isBlank()) return
        if (session.steps.size >= MAX_ROUTE_STEPS) { session = session.copy(truncated = true, updatedAt = now); return }
        values += if (secret) "" else i.text
        val n = values.size
        val s = current
        val field = s?.elements?.firstOrNull { it.editable && it.bounds == i.fieldBounds } ?: s?.elements?.firstOrNull { it.editable && it.focused }
        val step = RouteStep(type, obj("text" to "{$n}"), field?.let { selector(s!!, it) }, before(s, field), Anchors(s?.packageName, emptyList()))
        pendingBefore = s
        pendingAfter = true
        session = session.copy(steps = session.steps + step, typedSlots = n, secretInput = session.secretInput || secret, updatedAt = now)
        lastField = key
    }

    private fun add(step: RouteStep, now: Long) {
        lastField = null
        if (session.steps.size >= MAX_ROUTE_STEPS) { session = session.copy(truncated = true, updatedAt = now); return }
        pendingBefore = current
        pendingAfter = true
        session = session.copy(steps = session.steps + step, updatedAt = now)
    }

    private fun slotOf(step: RouteStep): Int? =
        SLOT.find(step.argsJson)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..values.size }

    private fun before(s: ScreenSnapshot?, e: UiElement?): Anchors = clean(RouteAnchors.before(s, e), e?.let(RouteAnchors::storedName))

    /** 锚点里去掉输入过的字和控件自己的名字。 */
    private fun clean(a: Anchors, self: String?): Anchors = Anchors(a.packageName, a.texts.filter { t ->
        t != self && values.none { v -> v.isNotBlank() && (v.trim() in t || t in v) }
    })

    /**
     * 选择器:名字按路线的规矩存(输入框只留提示语);夹着输入过的字就不按名字认。
     * 录制时输入框的提示语多半是 App 轮播的推荐词(「武汉站」),拿来当步骤名会说成「点击『武汉站』」(0.6.11 已知问题):
     * 有资源 ID 能认出这个框时不存提示语,步骤名退回「输入框」+ 前后页面。
     */
    private fun selector(s: ScreenSnapshot, e: UiElement): Selector {
        val sel = RouteAnchors.selector(s, e)
        if (e.editable && e.hint && !e.resourceId.isNullOrBlank() && sel.name.isNotEmpty()) return sel.copy(name = "", uniqueAtRecord = false)
        return if (sel.name.isNotEmpty() && values.any { v -> v.isNotBlank() && (v.trim() in sel.name || sel.name in v) }) sel.copy(name = "", uniqueAtRecord = false) else sel
    }

    private fun obj(vararg kv: Pair<String, String>) = JsonObject(kv.associate { (k, v) -> k to JsonPrimitive(v) }).toString()

    companion object {
        /** 录制只在手机的后台屏上。 */
        const val PHONE = "phone"
        val DIRECTIONS = setOf("up", "down", "left", "right")
        private val SLOT = Regex("\\{(\\d+)\\}")

        /**
         * 手指从 ([x1],[y1]) 到 ([x2],[y2])(0–1 的相对位置)、按了 [ms] 毫秒:点、长按,还是滑(内容往哪边动)。
         * 动得少于 [SLOP] 算没动。
         */
        fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Gesture {
            val dx = x2 - x1; val dy = y2 - y1
            if (kotlin.math.abs(dx) < SLOP && kotlin.math.abs(dy) < SLOP) return if (ms >= LONG_PRESS_MS) Gesture.LongPress else Gesture.Tap
            // 手指往上滑,内容往下走(看下面的)
            return if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) Gesture.Swipe(if (dy < 0) "down" else "up")
            else Gesture.Swipe(if (dx < 0) "right" else "left")
        }

        const val SLOP = 0.03f
        const val LONG_PRESS_MS = 500L
        /** 回放长按时按住多久(同 phone_tap holdMs 的常用值)。 */
        const val LONG_PRESS_HOLD_MS = 800
    }

    sealed interface Gesture {
        data object Tap : Gesture
        data object LongPress : Gesture
        data class Swipe(val direction: String) : Gesture
    }
}
