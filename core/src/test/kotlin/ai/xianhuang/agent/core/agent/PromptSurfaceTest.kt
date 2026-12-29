package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.memory.MemoryItem
import ai.xianhuang.agent.core.memory.MemoryPersistence
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.cap.sandbox.FakeSandbox
import ai.xianhuang.agent.core.cap.sandbox.SandboxStatus
import ai.xianhuang.agent.core.testing.PromptSurface
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.vision.JvmTestImageOps
import ai.xianhuang.agent.core.vision.VisionService
import ai.xianhuang.agent.core.vision.says
import ai.xianhuang.agent.core.cap.web.FakeWebPort
import kotlinx.coroutines.runBlocking
import org.junit.Test
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.knowledge.KnowledgeStore

/**
 * 模型能看到的全部提示词表面:每种能力组合的完整系统提示词、每个工具的定义(名字、说明、参数 schema)、
 * 内部角色的提示词。金样在 core/src/test/resources/prompt-surface/;重构前后必须一字不差。
 * 重新生成:./gradlew :core:test --tests '*PromptSurface*' -PupdateSnapshots
 */
class PromptSurfaceTest {
    private class Mem : MemoryPersistence {
        override fun load(): List<MemoryItem> = emptyList()
        override fun save(items: List<MemoryItem>) {}
    }

    private class Combo(val tools: () -> ToolDispatcher, val flags: SpeedFlags = SpeedFlags.OFF, val memory: MemoryStore? = null)

    private val bundled = KnowledgeStore(KnowledgeStore.loadBundled())
    private val LAYERS = linkedMapOf("chat" to emptyList(), "phone" to listOf("phone"), "web" to listOf("web"), "all" to listOf("phone", "web", "sandbox"))
    private val combos: Map<String, Combo> = linkedMapOf(
        "phone" to Combo({ toolDispatcher(FakeScreen()) }),
        "phone-inline-batch" to Combo({ toolDispatcher(FakeScreen(), inlineScreen = true) }, SpeedFlags(inlineScreen = true, batchSteps = true)),
        "phone-web" to Combo({ toolDispatcher(FakeScreen(), web = FakeWebPort()) }),
        "phone-sandbox-offline" to Combo({ toolDispatcher(FakeScreen(), sandbox = FakeSandbox(), workspace = { "w" }) }),
        "phone-web-sandbox-online" to Combo({
            toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(SandboxStatus.Ready(network = true)), workspace = { "w" })
        }),
        "phone-sandbox-preparing" to Combo({ toolDispatcher(FakeScreen(), sandbox = FakeSandbox(SandboxStatus.NotInstalled), workspace = { "w" }) }),
        "everything" to MemoryStore(Mem(), clock = { 1L }, ids = { "m" }).let { mem ->
            Combo({
                toolDispatcher(
                    FakeScreen(), visionEnabled = true, skills = GuideCatalog.loadBundled(), vision = VisionService(says(), JvmTestImageOps),
                    web = FakeWebPort(), inlineScreen = true, deepLinks = true,
                    memory = mem, utterances = UserUtterances(), sandbox = FakeSandbox(SandboxStatus.Ready(network = false)), workspace = { "w" },
                    personalSkills = ai.xianhuang.agent.core.skills.InMemoryPersonalSkills(),
                    search = { ai.xianhuang.agent.core.general.SearchOutcome.Ok(emptyList()) },
                    // 子任务和之前几轮的记录:之前有记过运行的一轮时才有 history_read
                    runSpec = ai.xianhuang.agent.core.run.RunSpec(ai.xianhuang.agent.core.run.RunId("t"), "t", "thread",
                        priorTurns = listOf(Turn("之前", "好", "succeeded", runId = "r1"))),
                    childHost = ai.xianhuang.agent.core.child.ChildRunHost { spec, _ ->
                        ai.xianhuang.agent.core.child.ChildResult(spec.id, ai.xianhuang.agent.core.child.ChildPhase.Completed, "") },
                    runRecords = NoRecords,
                    // 跨对话的任务摘要(宿主只给开着云端同步的账号)
                    taskMemory = ai.xianhuang.agent.core.memory.TaskMemoryStore(object : ai.xianhuang.agent.core.memory.TaskMemoryPersistence {
                        override fun load() = emptyList<ai.xianhuang.agent.core.memory.TaskMemory>()
                        override fun save(items: List<ai.xianhuang.agent.core.memory.TaskMemory>) {}
                    }),
                    // 「安排」页:有对话和安排存储时才有 plan_add
                    conversationId = "thread", agendaStore = ai.xianhuang.agent.core.agenda.MemoryAgendaStore(),
                    // 外卖跟进:宿主给了端口才有 order_followup
                    followup = object : ai.xianhuang.agent.core.followup.DeliveryFollowupPort {
                        override fun enabled() = true
                        override fun setEnabled(on: Boolean) = 0
                        override fun schedule(trigger: ai.xianhuang.agent.core.trigger.TriggerDefinition) = ai.xianhuang.agent.core.trigger.Scheduled(true)
                        override fun all() = emptyList<ai.xianhuang.agent.core.trigger.TriggerDefinition>()
                        override fun remove(id: String) = false
                        override fun removeGroup(group: String) = 0
                    },
                    // 打车结果卡:宿主给了端口才有 ride_result_card
                    rideCards = object : ai.xianhuang.agent.core.ride.RideCardPort {
                        override fun runId() = "r1"
                        override fun saveMap(png: ByteArray) = null
                        override fun publish(batch: ai.xianhuang.agent.core.biz.BizCardBatch) {}
                    },
                    // 定位、手机状态、应用存储占用、定时任务:宿主给了端口才有 get_location、system_status、system_app_storage、schedule_task(线上正式包都给)
                    location = { ai.xianhuang.agent.core.general.LocationResult.Unavailable },
                    deviceStatus = { ai.xianhuang.agent.core.general.DeviceStatusInfo(null, null, null, null, null, null, null, null, null, null, null) },
                    appStorage = { error("not read when rendering the prompt surface") },
                    scheduleTrigger = { ai.xianhuang.agent.core.trigger.Scheduled(true) },
                    // 密码箱:用户当面在对话里发起的任务里才有 vault_save、phone_vault_fill
                    vault = object : ai.xianhuang.agent.core.vault.VaultPort {
                        override suspend fun entries() = emptyList<String>()
                        override suspend fun save(request: ai.xianhuang.agent.core.vault.VaultSaveRequest) = ai.xianhuang.agent.core.vault.VaultSave.Declined
                        override suspend fun unlock(request: ai.xianhuang.agent.core.vault.VaultUseRequest) = ai.xianhuang.agent.core.vault.VaultUnlock.Declined
                    },
                )
            }, SpeedFlags(inlineScreen = true, batchSteps = true, deepLinks = true), mem)
        },
    )

    /** [open] 时上一轮用过三组:开局都展开(本任务提供了的);否则都收着,只有入口。 */
    private fun offered(c: Combo, open: Boolean = true): FakeRequestCapture = runBlocking {
        val m = FakeRequestCapture()
        AgentLoop(m, c.tools(), SystemPrompt.identity(), flags = c.flags, memory = c.memory)
            .run("t", if (open) listOf(Turn("之前", "好", "succeeded", groups = listOf("phone", "web", "sandbox"))) else emptyList())
        m
    }

    /** 每种组合各组都展开时的系统提示词(收着时的样子见 layeredSurfaces)。 */
    @Test fun systemPromptPerCombination() {
        for ((name, c) in combos) {
            val m = offered(c)
            PromptSurface.check("system/$name", PromptSurface.system(m.system!!, m.tools))
        }
    }

    @Test fun toolDefinitions() {
        // 同名工具按本任务有几块屏可能有几种定义(多一个 surface 参数),入口工具收着时另有短说明:每种都列出
        val all = combos.values.flatMap { offered(it).tools + offered(it, open = false).tools }
            .distinctBy { it.name + it.description + it.parametersJsonSchema }.sortedBy { it.name }
        PromptSurface.check("tools", PromptSurface.tools(all))
    }

    /**
     * 分层之后各情形下第一次请求的全貌(系统提示词 + 每个工具的定义全文),组合同 everything、按产品路径不给确认工具:
     * chat 只聊天(都收着)、phone / web 上一轮用过那一组(开局展开)、all 三组都展开。大小另写进 layers/sizes。
     */
    @Test fun layeredSurfaces() {
        val c = combos.getValue("everything")
        val sizes = StringBuilder()
        for ((name, groups) in LAYERS) {
            val m = FakeRequestCapture()
            val prior = if (groups.isEmpty()) emptyList() else listOf(Turn("之前", "好", "succeeded", groups = groups))
            runBlocking { AgentLoop(m, c.tools(), SystemPrompt.identity(), flags = c.flags, memory = c.memory, confirmations = null).run("t", prior) }
            PromptSurface.check("layers/$name", PromptSurface.layer(m.system!!, m.tools))
            val system = m.system!!.toByteArray().size
            val tools = m.tools.sumOf { (it.name + it.description + it.parametersJsonSchema).toByteArray().size }
            val tokens = TokenEstimate.of(listOf(ai.xianhuang.agent.core.model.Message(ai.xianhuang.agent.core.model.Role.User,
                listOf(Part.Text(m.system!! + m.tools.joinToString("") { it.name + it.description + it.parametersJsonSchema })), ai.xianhuang.agent.core.model.Author.Huanger)))
            sizes.appendLine("$name: system $system bytes, ${m.tools.size} tools $tools bytes, total ${system + tools} bytes, ~$tokens tokens")
        }
        print(sizes)
        PromptSurface.check("layers/sizes", sizes.toString())
    }

    @Test fun rolePrompts() {
        PromptSurface.check("roles", PromptSurface.roles())
    }

    @Test fun feedbackFromTools() {
        PromptSurface.check("feedback-tools", runBlocking { PromptSurfaceFeedback.tools() })
    }

    @Test fun feedbackFromLoop() {
        PromptSurface.check("feedback-loop", PromptSurfaceFeedback.loop())
    }

    private object NoRecords : ai.xianhuang.agent.core.record.RunRecords {
        override suspend fun summary(runId: String): ai.xianhuang.agent.core.record.RunSummary? = null
        override suspend fun events(runId: String) = emptyList<ai.xianhuang.agent.core.record.RunEvent>()
    }

    /** 只回一个 finish:记下开工那次请求的系统提示词和工具。 */
    private class FakeRequestCapture : ai.xianhuang.agent.core.model.ChatModel {
        override val capabilities = ai.xianhuang.agent.core.model.Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
        var system: String? = null
        var tools: List<ai.xianhuang.agent.core.model.ToolSpec> = emptyList()
        override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>, tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ModelReply {
            if (this.system == null) { this.system = system; this.tools = tools }
            return ai.xianhuang.agent.core.testing.answerReply("ok")
        }
    }
}
