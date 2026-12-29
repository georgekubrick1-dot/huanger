package ai.xianhuang.agent.core.uistate.tools

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.uistate.ScreenFamily
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.HINT_PROTECTED
import ai.xianhuang.agent.core.tool.HINT_DISPLAY_CAPTURE
import ai.xianhuang.agent.core.uistate.ScreenDiagnosis
import ai.xianhuang.agent.core.visual.Recall
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.okObj
import ai.xianhuang.agent.core.uistate.screenText
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import ai.xianhuang.agent.core.uistate.lastSnapshot
import ai.xianhuang.agent.core.uistate.screen
import ai.xianhuang.agent.core.uistate.session

/** 读这块屏:元素表(observe 按配置补截图)、单独截图。 */
internal class Observe(f: ScreenFamily) : ScreenTool(f, "observe") {
    override val verb = Verb.Observe
    override val label = "看屏幕"
    override val risk = Risk.Read
    override val def by lazy { ToolDef(name, describe()) }

    override suspend fun execute(a: Args, ctx: ToolContext) = ctx.session.observe(
        withImage = ctx.config.visionEnabled && !ctx.config.adaptiveVision,
        adaptiveImage = ctx.config.visionEnabled && ctx.config.adaptiveVision,
    )
}

internal class ListElements(f: ScreenFamily) : ScreenTool(f, "list_elements") {
    override val verb = Verb.ListElements
    override val label = "读取界面元素"
    override val risk = Risk.Read
    override val def by lazy { ToolDef(name, describe()) }

    override suspend fun execute(a: Args, ctx: ToolContext) = ctx.session.observe(withImage = false, recordFrame = false)
}

/** 主模型能看图才提供。 */
internal class Screenshot(f: ScreenFamily) : ScreenTool(f, "screenshot") {
    override val verb = Verb.Screenshot
    override val label = "截图"
    override val risk = Risk.Read
    override val def by lazy {
        ToolDef(name, describe(), mapOf("region" to buildJsonObject {
            put("type", "array"); put("minItems", 4); put("maxItems", 4)
            put("items", buildJsonObject { put("type", "integer"); put("minimum", 0); put("maximum", 999) })
            put("description", "[left, top, right, bottom] on the 0-999 grid, as in element bounds. Leave out for the whole screen.")
        }))
    }

    override fun usable(ctx: ToolContext) = ctx.config.visionEnabled

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val screen = ctx.screen
        if (screen.isProtected()) return ToolExecution(buildJsonObject {
            put("ok", false); put("error", "protected_content"); put("protected", true)
            put("message", HINT_PROTECTED); put("recoverable", true)
        })
        val png = screen.screenshotPng()
        if (png == null) {
            val captureError = screen.peek().captureError
            if (captureError == ScreenDiagnosis.DISPLAY_CAPTURE_UNAVAILABLE) {
                return fail(captureError, HINT_DISPLAY_CAPTURE, recoverable = false)
            }
            return fail("screenshot_unavailable", Feedback["screenshot_unavailable"])
        }
        ctx.session.noteLook()
        val s = ctx.lastSnapshot
        val shots = ctx.shots
        // 和读屏一样登记进回看,旧图被裁掉后还能按 screenshotId 找回;付款页的图不留
        val shotId = shots.next()
        shots.remember(Recall(shotId, ctx.currentStep, s?.packageName, png, s?.let(::screenText).orEmpty(), ai.xianhuang.agent.core.uistate.imageBoxes(s)))
        // 只看一块:整屏发给模型要缩小(见 ModelImage.MAX_SIDE),小字、选中的那一项看不清;裁下来的不用缩。回看登记的仍是整屏
        val region = regionOf(a.o["region"])
        val part = region?.let { box -> ctx.config.imageOps?.let { ops -> runCatching { ops.crop(png, box) }.getOrNull() } }
        return ToolExecution(okObj {
            s?.let { put("width", it.width); put("height", it.height) }; put("screenshotId", shotId)
            if (part != null) put("region", JsonArray(region.map(::JsonPrimitive)))
        }, image = part ?: png, imageIds = listOf(shotId))
    }

    companion object {
        /** 裁下来的一块每边至少这么宽(千分位):只圈住几个字时把旁边的一起带上。 */
        private const val MIN_SPAN = 100

        /** 要看的那一块 [左, 上, 右, 下](千分位):左右上下颠倒的摆正,太窄的从中间放宽;不是四个数为 null(给整屏)。 */
        fun regionOf(v: JsonElement?): IntArray? {
            val n = (v as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull?.toInt()?.coerceIn(0, 999) ?: return null } ?: return null
            if (n.size != 4) return null
            fun span(a: Int, b: Int): Pair<Int, Int> {
                val lo = minOf(a, b); val hi = maxOf(a, b)
                if (hi - lo >= MIN_SPAN) return lo to hi
                val from = ((lo + hi - MIN_SPAN) / 2).coerceIn(0, 999 - MIN_SPAN)
                return from to from + MIN_SPAN
            }
            val (l, r) = span(n[0], n[2]); val (t, b) = span(n[1], n[3])
            return intArrayOf(l, t, r, b)
        }
    }
}

