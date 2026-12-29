package ai.xianhuang.agent.core.uistate.tools

import ai.xianhuang.agent.core.tool.markRead
import ai.xianhuang.agent.core.uistate.ScreenFamily
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.uistate.ScreenDiagnosis
import ai.xianhuang.agent.core.uistate.ScreenState
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.HINT_PROTECTED
import ai.xianhuang.agent.core.tool.HINT_DISPLAY_CAPTURE
import ai.xianhuang.agent.core.tool.HINT_UNSUPPORTED_BROWSER
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.ok
import kotlinx.serialization.json.put
import ai.xianhuang.agent.core.uistate.screen
import ai.xianhuang.agent.core.uistate.session

/** 诊断空白、加载中、锁屏或受保护的屏幕;要过锁屏关卡(锁着屏诊断不出东西)。 */
internal class Diagnose(f: ScreenFamily) : ScreenTool(f, "diagnose") {
    override val verb = Verb.Diagnose
    override val deferred = true
    override val label = "检查屏幕"
    override val risk = Risk.Write
    override val def by lazy { ToolDef(name, describe()) }

    /** F3/E B1:只读屏幕状态(声明 Write 只为过锁屏关卡),done_verified,executed=false,不进账。 */
    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = check(a, ctx).let { r ->
        r.markRead("readback", "state " + ((r.content["state"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "usable=" + r.content["usable"]))
    }

    override val ledgerFree = true

    private suspend fun check(a: Args, ctx: ToolContext): ToolExecution {
        val place = family.placeKey
        ctx.screen.checkScreen()?.let { c ->
            return ok {
                put(place, c.currentApp)
                put("state", c.state.wire)
                put("usable", c.state == ScreenState.NORMAL)
                put("needsHuman", c.needsHuman)
                c.takeoverReason?.let { put("takeoverReason", it) }
                c.cause?.let { put("cause", it) }
                when (c.state) {
                    ScreenState.NORMAL -> if (c.takeoverReason == ScreenDiagnosis.UNSUPPORTED_BROWSER) put("hint", HINT_UNSUPPORTED_BROWSER)
                    ScreenState.BLANK -> put("hint", when {
                        c.currentApp == null && c.cause == ScreenDiagnosis.NO_WINDOW -> Feedback[family.emptyHint]
                        // 前台 App 在,只是窗口读不到:不是没打开,不要再启动
                        c.currentApp != null && c.cause == ScreenDiagnosis.UNREADABLE_WINDOW -> Feedback.format("unreadable_window", "app" to c.currentApp)
                        else -> Feedback["screen.blank"]
                    })
                    ScreenState.LOADING -> put("hint", Feedback["screen.loading"])
                    ScreenState.PROTECTED -> put("hint", HINT_PROTECTED)
                    ScreenState.CAPTURE_UNAVAILABLE -> put("hint", HINT_DISPLAY_CAPTURE)
                    // 被限制访问:除了交给用户,还要别马上重试
                    ScreenState.NEEDS_HUMAN -> put("hint", if (c.takeoverReason == "access_blocked") Feedback["barrier.access_blocked"]
                        else Feedback.format("screen.needs_human", "reason" to c.takeoverReason))
                }
            }
        }
        val s = ctx.session.snapshot()
        val usable = s.elements.any { it.meaningful }
        return ok {
            put(place, s.packageName ?: s.unreadableApp)
            put("usable", usable)
            put("needsHuman", false)
            if (!usable) put("hint", s.unreadableApp?.let { Feedback.format(if (s.accessibilityBlind) ai.xianhuang.agent.core.uistate.blindKey(s) else "unreadable_window", "app" to it) }
                ?: Feedback["screen.no_elements"])
        }
    }
}
