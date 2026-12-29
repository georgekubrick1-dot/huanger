package ai.xianhuang.agent.core.child

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.resource.ResourceScope
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * [NotDone]:子任务结束了但没办成(比价子任务一个价格也没读到、模型服务出错收尾……),由调用方按 [ChildAgentRunner] 的 settle 判;
 * 落盘的 children-v3.json 和交回父任务的状态一致,不再一律写 Completed(0.6.14 RC1 K12s)。
 */
@Serializable enum class ChildPhase { Running, Completed, Interrupted, Unknown, NotDone }

@Serializable data class ChildRecord(val id: String, val parentId: String, val phase: ChildPhase,
    val result: String? = null, val atMs: Long)

interface ChildRunStore {
    fun save(record: ChildRecord)
    fun get(id: String): ChildRecord?
    fun all(): List<ChildRecord>
}

class MemoryChildRunStore : ChildRunStore {
    private val records = linkedMapOf<String, ChildRecord>()
    @Synchronized override fun save(record: ChildRecord) { records[record.id] = record }
    @Synchronized override fun get(id: String) = records[id]
    @Synchronized override fun all() = records.values.toList()
}

/**
 * [failed]:子 Run 以失败收尾时失败的来源(做不成、步数用完……);回答了、被打断时为 null。
 * [unconfirmed]:子 Run 收尾时写操作账本里还没确认、没做成的笔数(L-2,0.7.2.12);父任务按「未确认」记账。
 */
data class ChildResult(val id: RunId, val phase: ChildPhase, val text: String, val failed: ai.xianhuang.agent.core.agent.FailKind? = null,
    val unconfirmed: Int = 0)

fun interface ChildRunHost { suspend fun spawn(spec: RunSpec, format: String?): ChildResult }

/** 子 Run 先保存结论预览再交给父 Run；父 Run 消失时保留 Unknown 记录，不自动重跑。 */
class ChildAgentRunner(
    /** 第二个参数是这个子任务自己的资源作用域(并行子任务各自的后台浏览器等),子任务结束即关。 */
    private val create: (RunSpec, ResourceScope) -> AgentLoop,
    private val store: ChildRunStore,
    private val ownerAlive: (RunId) -> Boolean = { true },
    private val clock: () -> Long = System::currentTimeMillis,
    /** 子任务结束后落盘、交回的阶段:默认照收尾判(回答了为 [ChildPhase.Completed],失败为 [ChildPhase.NotDone]);比价另按有没有读到价格改成 [ChildPhase.NotDone]。 */
    private val settle: (ChildResult) -> ChildPhase = { it.phase },
) : ChildRunHost {
    constructor(
        create: (RunSpec) -> AgentLoop,
        store: ChildRunStore,
        ownerAlive: (RunId) -> Boolean = { true },
        clock: () -> Long = System::currentTimeMillis,
        settle: (ChildResult) -> ChildPhase = { it.phase },
    ) : this({ spec, _ -> create(spec) }, store, ownerAlive, clock, settle)

    private val active = HashMap<RunId, MutableSet<AgentLoop>>()

    override suspend fun spawn(spec: RunSpec, format: String?): ChildResult {
        val resources = ResourceScope()
        try {
            return runChild(spec, format, resources)
        } finally {
            resources.close()
        }
    }

    private suspend fun runChild(spec: RunSpec, format: String?, resources: ResourceScope): ChildResult {
        require(spec.parent != null && spec.provenance.origin == ai.xianhuang.agent.core.run.RunOrigin.Child)
        val parent = spec.parent
        val agent = create(spec, resources)
        synchronized(active) { active.getOrPut(parent) { mutableSetOf() } += agent }
        try {
            store.save(ChildRecord(spec.id.value, parent.value, ChildPhase.Running, atMs = clock()))
            val end = agent.run(spec, RunInbox())
            val raw = when (end) {
                is TaskState.Succeeded -> end.answer
                is TaskState.Failed -> end.reason
                TaskState.Cancelled -> INTERRUPTED
                else -> "no result"
            }
            val checked = if (format == "json" && runCatching { Json.parseToJsonElement(raw) }.isFailure)
                "$raw\n(the child run's JSON did not pass validation; the original text is kept)" else raw
            val failed = (end as? TaskState.Failed)?.kind
            val open = agent.effectsOpen()
            // 以失败收尾(模型出错、步数用完……)不能记成完成:spawn_agent 的 ok 按 Completed 判,
            // 记成 Completed 时父模型会把失败原因当成查到的结果汇总给用户(移植上游 Mika e956f5529 的修复部分)。
            // settle 收到的已是 NotDone,比价那边不会再改回 Completed。
            val phase = if (end == TaskState.Cancelled) ChildPhase.Interrupted
                else settle(ChildResult(spec.id, if (end is TaskState.Failed) ChildPhase.NotDone else ChildPhase.Completed, checked, failed))
            // 只截短落盘预览;交回父 Run 的原文由 spawn_agent 按本次请求的额度截断并报告原长。
            val preview = checked.take(MAX_RESULT_CHARS)
            store.save(ChildRecord(spec.id.value, parent.value, phase, preview, clock()))
            if (!ownerAlive(parent)) {
                store.save(ChildRecord(spec.id.value, parent.value, ChildPhase.Unknown, preview, clock()))
                return ChildResult(spec.id, ChildPhase.Unknown, checked, failed, open)
            }
            return ChildResult(spec.id, phase, checked, failed, open)
        } catch (e: CancellationException) {
            withContext(NonCancellable) { store.save(ChildRecord(spec.id.value, parent.value, ChildPhase.Interrupted, INTERRUPTED, clock())) }
            throw e
        } finally {
            synchronized(active) { active[parent]?.remove(agent); if (active[parent]?.isEmpty() == true) active.remove(parent) }
        }
    }

    fun cancelAll(parent: RunId) { synchronized(active) { active[parent]?.toList() }.orEmpty().forEach(AgentLoop::cancel) }

    companion object {
        /** 子任务记录的落盘预览上限,不是交回父任务的结果上限。 */
        const val MAX_RESULT_CHARS = 4000
        private const val INTERRUPTED = "interrupted"
    }
}
