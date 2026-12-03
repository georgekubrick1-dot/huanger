package ai.xianhuang.agent.core.cap.sandbox

import ai.xianhuang.agent.core.capability.Capability
import ai.xianhuang.agent.core.capability.CapabilityKey
import ai.xianhuang.agent.core.capability.CapabilityStatus
import ai.xianhuang.agent.core.capability.PromptEnv
import ai.xianhuang.agent.core.guard.OffScreenGuard
import ai.xianhuang.agent.core.knowledge.ScriptManifest
import ai.xianhuang.agent.core.knowledge.ScriptState
import ai.xianhuang.agent.core.knowledge.BundledScripts
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.workspace.SandboxPaths

/**
 * Linux 沙箱:命令、技能脚本、工作区文件。设备支持时提供工具(运行环境没准备好时工具调用会等它);
 * 不是屏幕操作,不过锁屏关卡,也不进屏幕守卫,由 [SandboxGuard] 另管。
 */
internal class SandboxCapability(
    private val port: SandboxPort?,
    /** 本次任务的工作区(对话 ID)。 */
    workspace: () -> String,
    visionEnabled: Boolean,
    onCommand: (String) -> Unit,
    onProgress: (String) -> Unit,
    onPreparing: () -> Unit,
    onScript: ((String) -> Unit)?,
    /** 这个任务里沙箱命令累计最多跑多久(设置 › 专业设置的档位);默认 30 分钟(Mika #780)。 */
    private val budgetMs: Long = SANDBOX_BUDGET_MS,
) : Capability {
    override val id = SANDBOX

    val runner = port?.let { SandboxTools(it, workspace, visionEnabled, onCommand = onCommand, onProgress = onProgress, onPreparing = onPreparing, onScript = onScript) }

    /** 设备支持沙箱(工具已提供,可能还在准备)。 */
    fun available(): Boolean = runner?.available() == true

    override val folds = true

    override fun status(): CapabilityStatus = when (val s = port?.status()) {
        null -> CapabilityStatus.Unavailable("no sandbox")
        is SandboxStatus.Ready -> CapabilityStatus.Available
        is SandboxStatus.NotInstalled -> CapabilityStatus.Degraded("not installed")
        is SandboxStatus.Installing -> CapabilityStatus.Degraded(s.step)
        is SandboxStatus.Unsupported -> CapabilityStatus.Unavailable(s.reason)
        is SandboxStatus.Broken -> CapabilityStatus.Unavailable(s.reason)
    }

    override fun tools(): List<AgentTool> = SandboxGroup.tools

    /** 这次的话带着工作区里的文件(附件一行写着 /workspace/ 下的路径):开局就展开沙箱一组。 */
    override fun preload(task: String): Boolean = available() && "${SandboxPaths.WORKSPACE}/" in task

    /** 沙箱那一组收着时不给。 */
    override fun sections(env: PromptEnv): List<String> {
        if (!env.isOpen(id) || SandboxGroup.tools.none { it.name in env.offered }) return emptyList()
        val p = port?.takeIf { available() }
        return listOf(env.gate(section(p?.status() ?: SandboxStatus.NotInstalled, p?.networkAllowed() == true)))
    }

    override val scripts = object : BundledScripts {
        override fun offered() = available()

        override suspend fun ready(): Boolean {
            val p = port ?: return false
            if (p.status() !is SandboxStatus.Ready) return false
            p.prepare()
            return true
        }

        override fun scripts(skillDir: String): List<ScriptState> {
            val network = (port?.status() as? SandboxStatus.Ready)?.network == true
            return port?.scriptManifest(skillDir).orEmpty().map { e ->
                val (run, reason) = ScriptManifest.effectiveRunnable(e, network)
                ScriptState(e.file, run, reason)
            }
        }
    }

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    override fun guard(): OffScreenGuard = SandboxGuard(budgetMs)

    companion object {
        val KEY = CapabilityKey<SandboxCapability>(SANDBOX)

        /**
         * 沙箱一段:照实写此刻是否联网([network]:用户的联网设置,命令按它走联网或强制断网的入口);
         * 运行环境还没准备好时多一句,第一次用工具会等它。
         */
        fun section(status: SandboxStatus, network: Boolean): String {
            val s = Prompts.capability(SANDBOX).replace("{{network}}", if (network) NETWORK_ON else NETWORK_OFF)
            return if (status is SandboxStatus.Ready) s else "$s\n- $PREPARING"
        }

        const val PREPARING = "The sandbox is still starting in the background. Your first sandbox tool call (run_command, read_file, …) waits for it, up to about two minutes; if still not ready, its result says so."

        const val NETWORK_ON = "on. The user allowed the sandbox to use the network: commands and scripts can reach the internet, including pip install and downloads. Anything you send out leaves the phone, so only fetch what the task needs and never send the user's files or data anywhere the task does not require."
        const val NETWORK_OFF = "off. Commands and scripts cannot reach the internet (no pip/npm/apk installs, no downloads); do not try another way. If needed, tell the user they can turn on \"Allow scripts to go online\" (允许脚本联网) in Huanger's settings."
    }
}

/** 本任务的沙箱执行;没有沙箱为 null。 */
internal val ToolContext.sandboxRunner: SandboxTools? get() = this[SandboxCapability.KEY]?.runner

internal fun ToolContext.sandboxAvailable(): Boolean = this[SandboxCapability.KEY]?.available() == true
