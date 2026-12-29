package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.capability.PromptEnv
import ai.xianhuang.agent.core.capability.PromptSections
import ai.xianhuang.agent.core.prompt.Prompts

/**
 * 系统提示词:P0 身份(prompts/system/identity.md)、P1 通用准则(system/principles.md,不点名工具),
 * 接通用工具的总规则(capabilities/general.md,通用工具一直都在),再接核心自己与各能力给的段落。
 * 段落只在那组工具出现在本任务发给模型的工具列表里时才有:说明和工具出自同一个判断。
 * 任务开始时拼一次,任务内一字不变。
 */
object SystemPrompt {
    fun identity(): String = listOf(Prompts.system("identity"), Prompts.system("principles"), read(GENERAL)).joinToString("\n\n")

    /**
     * 在身份、准则、通用规则之后接人格层([ai.xianhuang.agent.core.prompt.PersonaPrompt.layer]);没有人格([layer] 为 null)时原样返回。
     * 人格层只放在规则之后、能力说明之前,规则原文一字不动(参考上游 Mika 370ad6689)。
     */
    fun withPersona(base: String, layer: String?): String = if (layer == null) base else "$base\n\n$layer"

    /**
     * 再接「当前用的模型」一段([ai.xianhuang.agent.core.model.ModelsInUse.note]):只在用户用自己配的服务商时有;
     * [note] 为 null(官方模型、没选模型)时原样返回,系统提示词一字不变。
     */
    fun withModels(base: String, note: String?): String = if (note == null) base else "$base\n\n$note"

    /**
     * 只对话的版本(应用商店精简包):只聊天、答疑、联网查、记住偏好,说清做不到的事;不接办事用的通用规则。
     * 配只对话的 Run(能力给空集,见 RunAssembler;聊天工具的说明 capabilities/chat.md 由它按给了的工具拼在后面)用。
     */
    fun chatOnly(): String = listOf(Prompts.system("chat-identity"), Prompts.system("chat-principles")).joinToString("\n\n")

    fun assemble(identity: String, sections: List<String>): String = (listOf(identity) + sections).joinToString("\n\n")

    private const val GENERAL = "general"

    /** 一段能力说明。 */
    internal fun read(name: String): String = Prompts.capability(name)
}

/**
 * 核心自己的段落,排在各能力之前:用到才展开的几组从哪个入口进(groups,只列本任务给了入口的;展开后照旧留着,系统提示词少变);
 * 有两块以上的屏时怎么选、怎么在两块屏之间配合(channels);有屏展开后交给用户、下单发送前的核对(handover);
 * 动作结果自带屏幕时怎么读它(inline-screen);一次多步(batch)。
 */
internal object CoreSections : PromptSections {
    override fun sections(env: PromptEnv): List<String> = listOfNotNull(
        env.gate(SystemPrompt.read("groups")).takeIf { it.lines().size > 1 },
        SystemPrompt.read("channels").takeIf { env.openScreens >= 2 },
        SystemPrompt.read("handover").takeIf { env.openScreens >= 1 },
        SystemPrompt.read("inline-screen").takeIf { env.inlineScreen && env.openScreens >= 1 },
        SystemPrompt.read("batch").takeIf { DO_STEPS_TOOL in env.offered },
    ).map(env::gate)
}
