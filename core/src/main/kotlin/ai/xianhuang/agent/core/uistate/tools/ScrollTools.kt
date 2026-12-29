package ai.xianhuang.agent.core.uistate.tools

import ai.xianhuang.agent.core.uistate.ScreenFamily
import ai.xianhuang.agent.core.uistate.ScrollSpan
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.uistate.DEFAULT_SWIPE_MS
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.COORD
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.argStr
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.str
import ai.xianhuang.agent.core.uistate.toPx
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import ai.xianhuang.agent.core.uistate.action
import ai.xianhuang.agent.core.uistate.screenAction
import ai.xianhuang.agent.core.uistate.lastOrSnapshot
import ai.xianhuang.agent.core.uistate.screen

/** 滑动(横滑可能是「滑动删除」,要按目标判不可逆)。 */
internal class Scroll(f: ScreenFamily) : ScreenTool(f, "scroll") {
    override val verb = Verb.Scroll
    override val batchable = true
    override val routable = f.routable
    override val label = "滚动"
    override val risk = Risk.External
    override val gateTarget = GateTarget.Swipe
    override val showsScreenAfter = true
    override val reportsEffect = true
    override val logged = true
    override val def by lazy { ToolDef(name,
        describe(),
        mapOf(
            "direction" to str("Where the content you want to see is: down = further down the page, up = further up, right = further right, left = further left.", listOf("up", "down", "left", "right")),
            "amount" to int("How far, 1-20 (default 3).", 1, 20),
            "x" to int(COORD, 0, 999), "y" to int(COORD, 0, 999),
        ), listOf("direction")) }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val dir = a.str("direction")!!
        if (dir !in listOf("up", "down", "left", "right")) throw ArgError("direction", "must be up, down, left or right")
        // 幅度超出 1–20 或带小数的(农场 12-23:30、25、0.6)就近取整、收进范围照做,不退回让模型原样重发一遍;收过的在结果里报实际用的
        val asked = a.number("amount")
        val amount = asked?.let { it.roundToInt().coerceIn(1, 20) } ?: 3
        val x = a.coord("x"); val y = a.coord("y")
        if ((x == null) != (y == null)) throw ArgError("x", "give both x and y or neither")
        val cx = x ?: 500; val cy = y ?: 500
        // direction 是内容移动方向,手指反向滑动。
        val dist = min(650, amount * 100)
        val dx = when (dir) { "left" -> dist; "right" -> -dist; else -> 0 }
        val dy = when (dir) { "up" -> dist; "down" -> -dist; else -> 0 }
        fun bound(v: Double) = max(50, min(949, v.roundToInt()))
        // 不给坐标、默认幅度的纵向滚动交给端口自己滚:手机让无障碍控件执行滚动,网页桌面版用滚轮(桌面身份不出触摸)、
        // 顺带认「加载更多」;端口滚不了时自己退到手势。给了坐标、横滑或改了幅度才在这里按手势滑。
        suspend fun portScroll() = ctx.screenAction(ctx.screen.scroll(null, null, dir == "down"))
        var byPort = if (dir in setOf("up", "down") && x == null && amount == 3) portScroll() else null
        // 系统答「滚了」、画面却没动(12-24 红米系统设置实测:列表滑到一头之后,往回的第一次无障碍滚动列表不动,第二次才真滚;
        // 那一次被报成「已到头」,模型就以为那边没有内容了,43 步没找到「我的设备」):让控件再滚一次确认。真到头时两次都不动,
        // 照旧报到头。不改用手势确认:在顶部往上的手势是下拉刷新
        if (byPort != null && family.id == "phone" && ai.xianhuang.agent.core.tool.StatusRead.okTrue(byPort.content) && byPort.changed == false) {
            val again = portScroll()
            if (ai.xianhuang.agent.core.tool.StatusRead.okTrue(again.content) && again.changed == true) byPort = again
        }
        // 控件标着能滚、却不收无障碍的滚动动作(12-23 农场:小红书、三星健康、米家、携程、马蜂窝各有):动作根本没发出去,
        // 改用下面的手势在那块内容里滑(和 phone_collect 里的补法一样),不把「动作失败」退给模型让它自己再划一遍
        val r = if (byPort != null && (byPort.content["error"] as? JsonPrimitive)?.contentOrNull != "action_failed") byPort
        else {
            // 这一笔收在那块可滚动内容里面(见 ScrollSpan;起点压在固定的标题 / 搜索栏上时内容不动):没给坐标取最上层最大的那块、居中滑,
            // 给了坐标取包住那个点的、以那个点为中心。认不出可滚动的那一块照原来按整屏排
            val vertical = dy != 0
            val area = ScrollSpan.pick(ctx.lastOrSnapshot().elements, vertical, x, y)?.bounds
            if (area == null) swipeNormalized(ctx, bound(cx - dx / 2.0), bound(cy - dy / 2.0), bound(cx + dx / 2.0), bound(cy + dy / 2.0))
            else if (vertical) {
                val (from, to) = ScrollSpan.within(area[1], area[3], dist, forward = dy > 0, center = y)
                val across = (x ?: ((area[0] + area[2]) / 2)).toDouble()
                swipeNormalized(ctx, bound(across), bound(from.toDouble()), bound(across), bound(to.toDouble()))
            } else {
                val (from, to) = ScrollSpan.within(area[0], area[2], dist, forward = dx > 0, center = x)
                val across = (y ?: ((area[1] + area[3]) / 2)).toDouble()
                swipeNormalized(ctx, bound(from.toDouble()), bound(across), bound(to.toDouble()), bound(across))
            }
        }
        if (r.content["ok"] != JsonPrimitive(true)) return r
        val finger = when (dir) { "up" -> "down"; "down" -> "up"; "left" -> "right"; else -> "left" }
        // 没动(多半到头了)由分发器按实际效果判,结果里另标 atEnd
        // 这边滚不动、另一边控件说还能滚:把这件事写明。打开 App 时停在上次滑到的底部,往下滚不动,模型以为列表就这么长
        // (0.7.3.20 红米系统设置:往上一屏就是「我的设备」,33 步才翻到)
        val otherWay = dy != 0 && r.changed == false && try { ctx.screen.canScroll(down = dir != "down") } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null } == true
        val content = r.content + mapOf("direction" to JsonPrimitive(dir), "fingerMoved" to JsonPrimitive(finger)) +
            (if (otherWay) mapOf((if (dir == "down") "moreAbove" else "moreBelow") to JsonPrimitive(true),
                "hint" to JsonPrimitive(if (dir == "down") MORE_ABOVE else MORE_BELOW)) else emptyMap()) +
            (if (asked != null && asked != amount.toDouble()) mapOf("amount" to JsonPrimitive(amount)) else emptyMap())
        return ToolExecution(JsonObject(content), changed = r.changed)
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("direction")
}

private const val MORE_ABOVE = "There is more above: this page is not at its top."
private const val MORE_BELOW = "There is more below: this page is not at its bottom."

internal class Swipe(f: ScreenFamily) : ScreenTool(f, "swipe") {
    override val verb = Verb.Swipe
    override val batchable = true
    override val routable = f.routable
    override val label = "滑动"
    override val risk = Risk.External
    override val gateTarget = GateTarget.Swipe
    override val showsScreenAfter = true
    override val reportsEffect = true
    override val logged = true
    override val def by lazy { ToolDef(name,
        describe(),
        mapOf(
            "startX" to int(COORD, 0, 999), "startY" to int(COORD, 0, 999),
            "endX" to int(COORD, 0, 999), "endY" to int(COORD, 0, 999),
            "durationMs" to int("Gesture duration 50-5000 ms (default 400).", 50, 5000),
        ), listOf("startX", "startY", "endX", "endY")) }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val x1 = a.coord("startX")!!; val y1 = a.coord("startY")!!
        val x2 = a.coord("endX")!!; val y2 = a.coord("endY")!!
        val ms = a.int("durationMs", 50, 5000)?.toLong() ?: DEFAULT_SWIPE_MS
        return swipeNormalized(ctx, x1, y1, x2, y2, ms)
    }
}

private suspend fun swipeNormalized(ctx: ToolContext, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = DEFAULT_SWIPE_MS): ToolExecution {
    val s = ctx.lastOrSnapshot()
    return ctx.screenAction(ctx.screen.swipe(toPx(x1, s.width), toPx(y1, s.height), toPx(x2, s.width), toPx(y2, s.height), durationMs))
}
