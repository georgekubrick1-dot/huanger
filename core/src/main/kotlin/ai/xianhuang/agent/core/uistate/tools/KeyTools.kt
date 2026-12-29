package ai.xianhuang.agent.core.uistate.tools

import ai.xianhuang.agent.core.uistate.ScreenFamily
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.uistate.PressKeys
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.argStr
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.uistate.KeyTarget
import ai.xianhuang.agent.core.uistate.keyTarget
import ai.xianhuang.agent.core.uistate.action
import ai.xianhuang.agent.core.uistate.screenAction
import ai.xianhuang.agent.core.uistate.screen

internal class Back(f: ScreenFamily) : ScreenTool(f, "back") {
    override val verb = Verb.Back
    override val batchable = true
    override val routable = f.routable
    override val label = "返回"
    override val risk = Risk.Write
    override val showsScreenAfter = true
    override val reportsEffect = true
    override val logged = true
    override val def by lazy { ToolDef(name, describe()) }

    override suspend fun execute(a: Args, ctx: ToolContext) = ctx.screenAction(ctx.screen.back())
}

/** 按键(回车、确认键可能是提交,要按目标判不可逆)。 */
internal class PressKey(f: ScreenFamily) : ScreenTool(f, "press_key") {
    override val verb = Verb.PressKey
    override val batchable = true
    override val routable = f.routable
    override val label = "按键"
    override val risk = Risk.External
    override val gateTarget = GateTarget.Key
    override val showsScreenAfter = true
    override val reportsEffect = true
    override val logged = true
    override val def by lazy { ToolDef(name, describe(),
        mapOf("key" to str("One of the allowed KEYCODE_* names, or its numeric keycode string.")), listOf("key")) }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val k = a.str("key")!!.trim()
        val code = PressKeys.resolve(k)
            ?: throw ArgError("key", "key '$k' is not allowed; only navigation/editing keys: ${keyNames(family)}")
        family.keys?.let { if (code !in it) throw ArgError("key", family.keysHint ?: "key '$k' is not allowed here") }
        if (code in ENTER_KEYS && ctx.screen.peek().windows.isNotEmpty()) {
            val s = ctx.screen.peek()
            val t = keyTarget(s)
            val target = (t as? KeyTarget.Element)?.element
            // 按键焦点在输入框上:让框自己提交,做不到再按键
            if (target?.editable == true) return ctx.screenAction(ctx.screen.imeEnter() ?: ctx.screen.pressKey(code))
            // 屏上有输入框、按键却会落到别的控件(或看不出落在哪):不按,免得拨了开关(联想设置回车关了 WLAN,0.6.12)
            if (s.elements.any { it.editable } && (target != null || t is KeyTarget.Unclear)) {
                ctx.screen.imeEnter()?.let { return ctx.screenAction(it) }
                return ToolExecution(buildJsonObject {
                    put("ok", false); put("error", "key_target_not_input")
                    target?.let { put("focused", keyLabel(it)); put("focusedRef", it.ref) }
                    put("message", Feedback.format("key.target_not_input", "focused" to (target?.let(::keyLabel) ?: "?")))
                    put("recoverable", true)
                })
            }
        }
        return ctx.screenAction(ctx.screen.pressKey(code))
    }

    private companion object {
        /** 回车、小键盘回车、确认键:作用在焦点上,可能拨开关、点按钮。 */
        val ENTER_KEYS = setOf(66, 160, 23)
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("key")
}
