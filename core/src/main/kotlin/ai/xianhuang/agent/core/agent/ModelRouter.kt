package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.tool.Verb

/** 决定下一步用哪个模型时看的上一步情况。 */
data class StepContext(
    val step: Int,
    val lastOk: Boolean,
    val lastHadGuard: Boolean,
    /** 上一步之后画面变没变;读屏一类不报时为 null。 */
    val lastChanged: Boolean?,
    /** 回放交还、批量停止、核查退回、接管或追问恢复。 */
    val lastWasRecovery: Boolean,
    val sameAppAsLast: Boolean,
    /** 要发出的上下文里有截图;不看图的轻量模型不能接。 */
    val hasImages: Boolean = false,
    /** 上一步是轻量模型读屏,再上一步也是读屏,中间屏没变:它在原地来回读,没往前走。 */
    val repeatedRead: Boolean = false,
)

/**
 * 实验开关 lightSteps 的分工:简单步给轻量模型,其余给主模型。
 * 轻量模型没配、不支持工具调用时恒用主模型。一步出了错误、守卫提示或画面没变,接下来 [TROUBLE_STEPS] 步强制主模型。
 * 轻量模型接着上一次读屏又读了一遍同一屏([StepContext.repeatedRead])也算出了状况:2026-11-22 1 档对照里
 * 119 次轻量调用有 111 次是读屏,一直留在轻量模型(读屏不报画面变没变),比不开分工更慢更贵。
 * 轻量模型的窗口装不下「固定前缀 + 最新一屏」时([fits])整个任务停用分工:它看不到屏,只会一直读屏。
 */
class ModelRouter(private val main: ChatModel, private val light: ChatModel?) {
    private var forcedMain = 0
    private var disabled = false

    /** 轻量模型能不能接手机步;不能时 lightSteps 不生效。 */
    val active: Boolean get() = !disabled && light != null && light.capabilities.toolCalls

    /** 轻量模型出了重试也没用的错(Key、额度、模型名、请求不对):余下都用主模型。一个 router 只服务一次任务。 */
    fun disable() { disabled = true }

    fun pick(ctx: StepContext): ChatModel {
        if (!ctx.lastOk || ctx.lastHadGuard || ctx.lastChanged == false || ctx.repeatedRead) noteTrouble()
        if (forcedMain > 0) {
            forcedMain--
            return main
        }
        val l = light?.takeIf { active } ?: return main
        val simple = ctx.step > 1 && !ctx.lastWasRecovery && ctx.sameAppAsLast && (!ctx.hasImages || l.capabilities.vision)
        return if (simple) l else main
    }

    /** 出了状况(含轻量模型调用失败、回复被改派给主模型):之后 [TROUBLE_STEPS] 步用主模型。 */
    fun noteTrouble() { forcedMain = TROUBLE_STEPS }

    fun isLight(m: ChatModel): Boolean = light != null && m === light

    companion object {
        const val TROUBLE_STEPS = 2

        /**
         * 轻量模型的窗口([window],token)装不装得下固定前缀([fixed]:系统提示词 + 工具定义)加最新一屏([latest]):
         * 要在它的压缩触发点([ContextLimits.trigger];模型自己给了触发点 [triggerOverride] 就按它)以内,不然每一步都整段折叠,最新一屏也被折掉。
         */
        fun fits(window: Int, fixed: Int, latest: Int, triggerOverride: Int? = null): Boolean =
            fixed + latest <= ContextLimits.of(window, triggerOverride).trigger
        /** 轻量模型给出这些调用(还有 do_steps)时不执行,这一步改问主模型:放弃、确认、接管、追问、沙箱命令都由主模型决定。 */
        private val MAIN_ONLY_VERBS = setOf(Verb.EndNotDone, Verb.RequestConfirmation, Verb.HandToUser, Verb.AskUser, Verb.HandleObstacle,
            Verb.PhoneRun, Verb.Collect, Verb.PhoneFind, Verb.PhoneDialog, Verb.PhoneGesture, Verb.PhoneDrag, Verb.HomeScreen, Verb.PhoneCommand) +
            // 沙箱里跑的是模型写的命令:只让主模型写
            setOf(Verb.RunCommand, Verb.RunBundledScript, Verb.ReadFile, Verb.WriteFile, Verb.SearchFiles, Verb.ShareFile, Verb.ViewImage)
        /** 只能由主模型给出的调用([name] 是工具名,[verb] 是它做的动作)。 */
        fun mainOnly(name: String, verb: Verb?): Boolean = name == DO_STEPS_TOOL || verb in MAIN_ONLY_VERBS

        /** 这些动作之后的一步算恢复(等过用户)。 */
        internal val RECOVERY_VERBS = setOf(Verb.HandToUser, Verb.AskUser, Verb.RequestConfirmation)
        /** 这些动作会换前台 App 或网页(打开网址、换标签);之后的一步不算同一个地方。 */
        internal val APP_SWITCH_VERBS = setOf(Verb.LaunchApp, Verb.OpenLink, Verb.ShareText, Verb.ShowAlarms, Verb.AddCalendarEvent, Verb.Navigate, Verb.Tabs, Verb.HomeScreen)
    }
}

/** AgentLoop 用:记下每一步的情况,拼出下一步的 [StepContext]。 */
internal class StepTrack {
    private var ok = true
    private var guard = false
    private var changed: Boolean? = null
    private var recovery = false
    private var app: String? = null
    private var appBefore: String? = null
    private var switched = false
    private var byLight = false
    private var wasRead = false
    private var screen: Long? = null
    private var repeated = false

    fun context(step: Int, hasImages: Boolean) =
        StepContext(step, ok, guard, changed, recovery, !switched && app != null && app == appBefore, hasImages, repeated)

    /** 这一步的调用是不是轻量模型给的(在 [after] 之前调用)。 */
    fun asked(light: Boolean) { byLight = light }

    /** [app] 为 null 表示这一步的结果没报前台 App,沿用之前的。 */
    /** 刚从回放交还、批量停止这类状况里恢复:下一步按恢复步算。在 [after] 之后调用。 */
    fun markRecovery() { recovery = true }

    /** [read]:这一步是读屏类调用;[screenHash]:它读到的那屏的指纹(读不出为 null,当作没变)。 */
    fun after(verb: Verb?, ok: Boolean, guard: Boolean, changed: Boolean?, recovery: Boolean, app: String?, read: Boolean = false, screenHash: Long? = null) {
        // 轻量模型读屏,上一步也是读屏,两次之间屏没变(认不出变没变也算没变):原地来回读
        repeated = byLight && read && wasRead && (screenHash == null || screen == null || screenHash == screen)
        wasRead = read
        screen = if (read) screenHash else null
        byLight = false
        this.ok = ok
        this.guard = guard
        this.changed = changed
        this.recovery = recovery || verb in ModelRouter.RECOVERY_VERBS
        appBefore = this.app
        if (app != null) this.app = app
        switched = verb in ModelRouter.APP_SWITCH_VERBS
    }
}
