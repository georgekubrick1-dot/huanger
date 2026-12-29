package ai.xianhuang.agent.core.uistate.tools

import ai.xianhuang.agent.core.uistate.ScreenFamily
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.COORD
import ai.xianhuang.agent.core.tool.LOCATED_REF
import ai.xianhuang.agent.core.tool.REF
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.SNAP
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.argStr
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.str
import ai.xianhuang.agent.core.uistate.toPx
import ai.xianhuang.agent.core.uistate.DESCRIBED_ELEMENT
import ai.xianhuang.agent.core.uistate.DESCRIBED_ROLE
import ai.xianhuang.agent.core.vision.LOCATE_SCREEN_CHANGE
import ai.xianhuang.agent.core.vision.hamming
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import ai.xianhuang.agent.core.uistate.action
import ai.xianhuang.agent.core.uistate.screenAction
import ai.xianhuang.agent.core.uistate.described
import ai.xianhuang.agent.core.uistate.lastOrSnapshot
import ai.xianhuang.agent.core.uistate.lastSnapshot
import ai.xianhuang.agent.core.uistate.located
import ai.xianhuang.agent.core.uistate.locatedInfo
import ai.xianhuang.agent.core.uistate.screen
import ai.xianhuang.agent.core.uistate.session
import ai.xianhuang.agent.core.uistate.sessions
import ai.xianhuang.agent.core.uistate.withPortRef

internal class Tap(f: ScreenFamily) : ScreenTool(f, "tap") {
    override val verb = Verb.Tap
    override val batchable = true
    override val routable = f.routable
    override val label = "点击"
    override val risk = Risk.External
    override val gateTarget = GateTarget.Tap
    override val showsScreenAfter = true
    override val reportsEffect = true
    override val logged = true
    override val def by lazy { ToolDef(name,
        describe(),
        mapOf(
            "ref" to str(REF), "snapshotId" to str(SNAP),
            "x" to int(COORD, 0, 999), "y" to int(COORD, 0, 999),
            "target" to str(if (f.id == "phone") TAP_TARGET else TAP_TARGET_PAGE),
            DESCRIBED_ELEMENT to str(DESCRIBE_TAP), DESCRIBED_ROLE to str(DESCRIBE_ROLE),
            "clicks" to int("1 taps once (default), 2 double-taps.", 1, 2),
            "holdMs" to int("Long press: hold the finger this many ms (500-3000, usually 800). Use it for list items that open a multi-select or context menu on long press (e.g. deleting an alarm). Leave out for a normal tap.", 500, 3000),
        )) }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val ref = a.ref(located = true)
        val x = a.coord("x"); val y = a.coord("y")
        val clicks = a.int("clicks", 1, 2) ?: 1
        val target = a.str("target", max = 80)
        // 执行入口已把描述换成编号;走到这里还带着描述说明没经执行入口,不猜
        if (a.str(DESCRIBED_ELEMENT) != null) throw ArgError(DESCRIBED_ELEMENT, "could not be resolved to an element here; use ref+snapshotId")
        if (ref == null && ctx.described && target == null) {
            throw ArgError("target", "required for a coordinate tap after ${family.tool("describe")}: say what you are tapping")
        }
        // 树读不到的屏(游戏、自绘画面)上坐标点击没写 target(点的是什么):照点,不退回(0.7.3.19)。
        // 以前一律退回让模型补上再发:农场 12-23、12-24 的 566 次运行里退回 99 次,多数只是原样补一句再点同一处,白走一轮。
        // 点落在屏上文字的一行里时,执行入口已替它把那行字写成 target(见 Interfaces.snapped),判定、审批照常看得到;
        // 点在没有字的地方,和读得到的屏上点没名字的控件一样处理。路线那边,对不回来的坐标点本来就从这一步起不录(RouteRecorder.blindTapCut)
        if (ref != null) {
            if (x != null || y != null) throw ArgError("x", "give either ref+snapshotId or x+y, not both")
        } else {
            if (x == null) throw ArgError("x", "required with y when no ref is given")
            if (y == null) throw ArgError("y", "required with x when no ref is given")
        }
        val twice = clicks == 2
        // 长按(0.7.2.8 8b93:工具里没有长按,模型拿普通点击硬凑,每次都进编辑页):在元素中心原地按住
        val holdMs = a.int("holdMs", 500, 3000)
        if (holdMs != null) {
            if (twice) throw ArgError("holdMs", "cannot be combined with clicks=2")
            val (px, py) = if (ref != null) {
                val e = elementOf(a.o, ctx) ?: return fail("ref_expired", Feedback["located_stale"])
                e.centerX to e.centerY
            } else {
                val s = ctx.lastOrSnapshot(); toPx(x!!, s.width) to toPx(y!!, s.height)
            }
            return ctx.screenAction(ctx.screen.swipe(px, py, px, py, holdMs.toLong()))
        }
        if (ref != null) {
            if (LOCATED_REF.matches(ref.first)) return tapLocated(ref.first, ref.second, twice, ctx)
            return ctx.withPortRef(ref) { r ->
                ctx.screenAction(if (twice) ctx.screen.doubleTapRef(r!!.first, r.second) else ctx.screen.tapRef(r!!.first, r.second))
            }
        }
        val s = ctx.lastOrSnapshot()
        return ctx.screenAction(tapAt(ctx, toPx(x!!, s.width), toPx(y!!, s.height), twice))
    }

    private suspend fun tapAt(ctx: ToolContext, x: Int, y: Int, twice: Boolean) =
        if (twice) ctx.screen.doubleTapXY(x, y) else ctx.screen.tapXY(x, y)

    /** 点 find_visually 找到的点:先重新截图,和找到时的画面差太多(或截不到)就不点。 */
    private suspend fun tapLocated(ref: String, snapshotId: String, twice: Boolean, ctx: ToolContext): ToolExecution {
        val (x, y) = locatedPixel(ctx, ref, snapshotId) ?: return fail("ref_expired", Feedback["located_stale"])
        val info = ctx.locatedInfo[ref]
        val target = info?.target
        val r = ctx.screenAction(tapAt(ctx, x, y, twice))
        if (target == null || r.content["ok"] != JsonPrimitive(true)) return r
        // 没佐证的点:点了有没有用只能看效果,提示里先说清楚
        val hint = listOfNotNull(Feedback["located.unverified"].takeIf { info.unverified }, (r.content["hint"] as? JsonPrimitive)?.content)
        val extra = mapOf("located" to JsonPrimitive(target)) +
            (if (info.unverified) mapOf("unverifiedPoint" to JsonPrimitive(true)) else emptyMap()) +
            (if (hint.isNotEmpty()) mapOf("hint" to JsonPrimitive(hint.joinToString(" "))) else emptyMap())
        return ToolExecution(JsonObject(r.content + extra), changed = r.changed)
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String =
        refTarget(o, r, ctx.lastSnapshot) ?: o.argStr("target") ?: "${o["x"]},${o["y"]}"

    // 运行过程里写按钮上的字;坐标点击写模型说明的那个目标,都没有不写(界面写泛称)
    override fun subject(o: JsonObject, ctx: ToolContext): String? = elementSubject(o, ctx) ?: o.argStr("target")
}

/**
 * 按编号操作的那个元素给人看的名字(运行过程里「点击按钮 · 去结算」的「去结算」):看图找到的点写它找的是什么,
 * 其余按那次读屏里的元素名;认不出为 null(不写编号)。在执行前取(看图找到的点写操作后就清掉),按工具自己那块屏找。
 */
internal fun ScreenTool.elementSubject(o: JsonObject, ctx: ToolContext): String? {
    val ref = o.argStr("ref") ?: return null
    val session = ctx.sessions[family.id] ?: return null
    if (LOCATED_REF.matches(ref)) return session.locatedInfo[ref]?.target?.takeIf(String::isNotBlank)
    return elementOf(o, ctx)?.name?.trim()?.takeIf(String::isNotBlank)
}

/** 按编号([ref] + snapshotId)在这块屏最近几次读屏里找到的元素;看图找到的点(@vN)、认不出为 null。 */
internal fun ScreenTool.elementOf(o: JsonObject, ctx: ToolContext): ai.xianhuang.agent.core.uistate.UiElement? {
    val ref = o.argStr("ref")?.takeUnless { LOCATED_REF.matches(it) } ?: return null
    val session = ctx.sessions[family.id] ?: return null
    val snapshotId = o.argStr("snapshotId")
    val snap = session.recentSnapshots.lastOrNull { it.snapshotId == snapshotId } ?: session.lastSnapshot
    return snap?.elements?.firstOrNull { it.ref == ref }
}

/**
 * find_visually 找到的点([ref] 是 @vN)此刻的像素位置:先重新截图,和找到时的画面差太多(或截不到)为 null,不往那里点。
 * 换算像素按此刻的一屏(读不到再退回最近一次)。
 */
internal suspend fun locatedPixel(ctx: ToolContext, ref: String, snapshotId: String): Pair<Int, Int>? {
    val (p, hash) = ctx.located.get(ref, snapshotId) ?: return null
    val screen = ctx.screen
    val png = if (screen.isProtected()) null else screen.screenshotPng()
    if (png == null || hamming(ctx.config.vision!!.ops.aHash(png), hash) > LOCATE_SCREEN_CHANGE) return null
    val s = ctx.session.peek() ?: ctx.lastOrSnapshot()
    return toPx(p.x, s.width) to toPx(p.y, s.height)
}

/** 按编号操作时动作清单里写的对象:看图找到的点写它找的是什么,其余写元素的名字,都没有写编号。 */
internal fun refTarget(o: JsonObject, r: ToolExecution, last: ScreenSnapshot?): String? = o.argStr("ref")?.let { ref ->
    (r.content["located"] as? JsonPrimitive)?.content
        ?: last?.elements?.firstOrNull { it.ref == ref }?.name?.takeIf(String::isNotBlank) ?: ref
}

internal const val TAP_TARGET = "For a coordinate tap: what you are tapping, as its visible text + look + screen area, e.g. 金色礼盒「福利」 in the left column, 2nd from the top. Required when the screen has a treeQuality warning."

/** 网页上没有 treeQuality(只在手机上写),坐标点击何时必须写 target 换成看元素列表。 */
internal const val TAP_TARGET_PAGE = "For a coordinate tap: what you are tapping, as its visible text + look + screen area, e.g. 金色礼盒「福利」 in the left column, 2nd from the top. Required when the element list of the page is unreadable or mostly unlabeled."

internal const val DESCRIBE_TAP = "Instead of ref+snapshotId: the element's visible text or accessible name, as shown on the screen. It must match exactly one element on the screen right now."
internal const val DESCRIBE_ROLE = "Optional with element: the element's role as shown in the element list (e.g. button, link, textbox), to tell same-named elements apart."
