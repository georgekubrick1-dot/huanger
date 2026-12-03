package ai.xianhuang.agent.core.assembly

import ai.xianhuang.agent.core.capability.Capability
import ai.xianhuang.agent.core.agent.CoreSections
import ai.xianhuang.agent.core.general.GeneralGroup
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolConfig
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.uistate.Interfaces

/** 每个 Run 在开局由 Provider 打开能力；Provider 捕获自己的端口与资源，不进入核心循环。 */
internal interface CapabilityProvider {
    val id: String
    fun open(spec: RunSpec): Capability?
}

/**
 * 录制路书的那几轮:屏幕工具是故意不给的,如实告诉模型(手机好好的,不要说没连上;用户要它代办就说清楚怎么办)。
 * 不说的话模型只看到工具不在,会自己编一个「手机操作没连上」(用户反馈 XH2-006、XH3-002)。
 */
internal object RecordingOnlySections : ai.xianhuang.agent.core.capability.PromptSections {
    override fun sections(env: ai.xianhuang.agent.core.capability.PromptEnv): List<String> =
        listOf(env.gate(ai.xianhuang.agent.core.prompt.Prompts.capability("recording-only")))
}

/** 只对话的 Run:聊天工具怎么用(capabilities/chat.md),按本任务给了的工具留行。 */
internal object ChatOnlySections : ai.xianhuang.agent.core.capability.PromptSections {
    override fun sections(env: ai.xianhuang.agent.core.capability.PromptEnv): List<String> =
        listOf(env.gate(ai.xianhuang.agent.core.prompt.Prompts.capability("chat")))
}

/** 只对话的 Run 里接了连接应用时:怎么用它们(capabilities/chat-apps.md)。 */
internal object ChatAppsSections : ai.xianhuang.agent.core.capability.PromptSections {
    override fun sections(env: ai.xianhuang.agent.core.capability.PromptEnv): List<String> =
        listOf(env.gate(ai.xianhuang.agent.core.prompt.Prompts.capability("chat-apps")))
}

internal class RunAssembler(private val providers: List<CapabilityProvider>) {
    companion object {
        /** 只看不办的 Run 里除读取以外还给的动作:打开 App、点进页面、滑动、返回、打开网址;输入、按键、系统动作一律不给。 */
        val LOOK_VERBS = setOf(Verb.LaunchApp, Verb.Tap, Verb.Scroll, Verb.Swipe, Verb.Back, Verb.Navigate)
    }

    fun assemble(spec: RunSpec, config: ToolConfig, stableRefs: Boolean,
        formerPrefix: Map<String, String>, renamed: Map<String, String>,
        retired: Map<String, String>, moved: Map<String, List<String>>): ToolDispatcher {
        check(providers.map { it.id }.distinct().size == providers.size) { "duplicate capability provider ids" }
        val child = spec.provenance.origin == RunOrigin.Child
        // 比价子任务:手机工具和主任务同一套(看用户说没说由确认关卡按用户原话判,下单付款子任务问不到人一律不做);
        // 只能动分给它的那个 App 由宿主的屏幕端口管。不能再派比价(不递归开屏)
        val compare = child && spec.phoneComparison
        val lookVerbs = LOOK_VERBS
        val readOnly = spec.readOnly || child && !compare
        val generalReadOnly = spec.readOnly || child
        // 录制路书的对话:不给任何屏幕工具,晃儿不能自己去 App 里操作,只能交给用户在副屏上亲手示范(record_route)。
        // 能力照常打开(界面状态需要至少一块屏),只是它们的工具和段落都不给模型
        val recordingOnly = config.routeRecording?.recordingConversation() == true && !child
        // 只对话的 Run(能力给了空集,例如应用商店精简包):和录制路书一样,手机能力照常打开只为界面状态要的那块屏,
        // 它的工具、段落都不给;通用工具里点名屏幕的(交给用户、处理障碍、回看画面)也不给
        val chatOnly = spec.capabilities?.isEmpty() == true && !child
        // 只对话的 Run 里连接应用(外部 MCP,宿主只接了用户在「连接应用」里接入的官方服务)照常给:工具按需加载,段落照拼
        val capabilities = providers.filter { (spec.capabilities == null || it.id in spec.capabilities ||
                chatOnly && (it.id == PHONE_PROVIDER || it.id.startsWith(ai.xianhuang.agent.core.agent.MCP_CAPABILITY_PREFIX))) &&
            (!child || it.id in setOf("web", "sandbox") || compare && it.id == "phone") }
            .mapNotNull { it.open(spec) }
        val general = GeneralGroup.tools.filterNot { spec.provenance.attendance == Attendance.Unattended &&
            it.verb in setOf(Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser, Verb.ScheduleTask, Verb.PlanAdd, Verb.ProfileEdit, Verb.SkillSave, Verb.RecordRoute, Verb.VaultSave) }
            .filterNot { spec.provenance.origin == RunOrigin.Child && it.verb in setOf(Verb.SpawnAgent, Verb.MemorySave, Verb.ProfileEdit, Verb.ScheduleTask, Verb.PlanAdd, Verb.CycleCare, Verb.DeliveryFollowup, Verb.RideResultCard, Verb.OrderResultCard, Verb.PriceCompareCard, Verb.InquiryCard, Verb.SkillSave,
                Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser, Verb.RecordRoute, Verb.VaultSave) }
            // plan_add 声明为只读风险(只写本机安排),但只读的 Run(条件检查)不该往安排里加东西
            .filter { !generalReadOnly || it.risk == Risk.Read && it.verb !in setOf(Verb.PlanAdd, Verb.CycleCare, Verb.DeliveryFollowup, Verb.RideResultCard, Verb.OrderResultCard, Verb.PriceCompareCard, Verb.InquiryCard, Verb.RecordRoute, Verb.VaultSave) }
            .filterNot { chatOnly && (it.withScreens || it.verb in CHAT_ONLY_DROPPED) }
        val capabilityTools = if (recordingOnly) emptyList()
            else (if (chatOnly) capabilities.filter { it.id.startsWith(ai.xianhuang.agent.core.agent.MCP_CAPABILITY_PREFIX) } else capabilities).flatMap { it.tools() }
            .filter { !(compare && it.verb == Verb.CompareApps) }
            .filter { !spec.lookOnly || it.risk == Risk.Read || it.verb in lookVerbs }
            .filter { !readOnly || it.risk == Risk.Read || it.capability == "web" && it.verb == Verb.Navigate ||
                spec.lookOnly && it.verb in lookVerbs }
        // 只对话:核心自己的段落(几组工具的入口、交给用户)也不要,聊天工具的说明在只对话的提示词里(SystemPrompt.chatOnly)
        val sections = when {
            chatOnly -> capabilities.filter { it.id.startsWith(ai.xianhuang.agent.core.agent.MCP_CAPABILITY_PREFIX) }
                .let { apps -> listOf(ChatOnlySections) + (if (apps.isEmpty()) emptyList() else listOf(ChatAppsSections) + apps) }
            recordingOnly -> listOf(CoreSections, RecordingOnlySections)
            else -> listOf(CoreSections) + capabilities
        }
        return ToolDispatcher(capabilities, general + capabilityTools,
            sections, config, { ctx -> Interfaces.attach(ctx, capabilities.mapNotNull { it.surface }, stableRefs) },
            formerPrefix, renamed, retired, moved)
    }
}

/** 手机能力的 id(只对话的 Run 里只为那块屏打开它)。 */
private const val PHONE_PROVIDER = "phone"

/** 只对话的 Run 不给的通用工具:办事用的追问、确认、没办成、交给用户、等界面(聊天里直接在回复里问、直接答)。 */
private val CHAT_ONLY_DROPPED = setOf(Verb.AskUser, Verb.RequestConfirmation, Verb.EndNotDone, Verb.HandToUser, Verb.HandleObstacle, Verb.Wait)
