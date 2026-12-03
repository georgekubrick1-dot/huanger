package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.memory.TaskMemory
import ai.xianhuang.agent.core.memory.TaskMemoryIndex
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Concurrency
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

const val TASK_MEMORY_SEARCH = "task_memory_search"
const val TASK_MEMORY_READ = "task_memory_read"

private const val TASK_SEARCH_LIMIT = 10

private val TASK_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ENGLISH)

private fun taskTime(ms: Long, zone: ZoneId): String = TASK_TIME.format(Instant.ofEpochMilli(ms).atZone(zone))

private fun JsonObjectBuilder.head(m: TaskMemory, zone: ZoneId) {
    put("id", m.id); put("goal", m.goal); put("conclusion", m.conclusion)
    put("apps", JsonArray(m.apps.map(::JsonPrimitive)))
    put("sites", JsonArray(m.sites.map(::JsonPrimitive)))
    put("at", taskTime(m.createdAt, zone))
}

/**
 * 跨会话任务摘要分两层给:先查索引(目标、结论、App/网站、时间、步数),选中一条再读它的步骤。
 * 只在宿主给了摘要存储时提供(账号开着云端同步、记忆总开关开着,见 ADR 0025)。
 */
internal object TaskMemorySearch : AgentTool {
    override val verb = Verb.TaskMemorySearch
    override val label = "查以前做过的事"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef(TASK_MEMORY_SEARCH,
        Prompts.tool(TASK_MEMORY_SEARCH, "limit" to TASK_SEARCH_LIMIT),
        mapOf(
            "query" to str("Words from the task, its result or the app/site, separated by spaces; at most 100 characters. Leave out to list the latest tasks.", maxLength = 100),
            "app" to str("Optional package name: only tasks that used this app."),
            "since" to str("Optional earliest date the task ran, as yyyy-MM-dd."),
        ), emptyList())

    override fun available(ctx: ToolContext) = ctx.config.taskMemory != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val query = a.str("query", min = 0, max = 100) ?: ""
        val app = a.str("app", min = 0, max = 200)
        val zone = ZoneId.systemDefault()
        val since = a.str("since", min = 0, max = 10)?.trim()?.takeIf { it.isNotEmpty() }?.let { s ->
            try { LocalDate.parse(s).atStartOfDay(zone).toInstant().toEpochMilli() }
            catch (e: DateTimeParseException) { return fail("since_invalid", Feedback.format("task_memory.since_invalid", "since" to s)) }
        }
        val found = TaskMemoryIndex(ctx.config.taskMemory!!.items.value).search(query, app, since, TASK_SEARCH_LIMIT)
        return ok {
            put("tasks", JsonArray(found.map { m -> buildJsonObject { head(m, zone); put("steps", m.steps.size) } }))
            if (found.isEmpty()) put("message", Feedback["task_memory.none"])
        }
    }
}

/** 选中一条任务摘要后读它的步骤(每一步做了什么、对象是什么;不含当时屏上的原文)。 */
internal object TaskMemoryRead : AgentTool {
    override val verb = Verb.TaskMemoryRead
    override val label = "看以前做过的事"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef(TASK_MEMORY_READ,
        Prompts.tool(TASK_MEMORY_READ),
        mapOf("id" to str("Exact id returned by $TASK_MEMORY_SEARCH. Never guess an id.")), listOf("id"))

    override fun available(ctx: ToolContext) = ctx.config.taskMemory != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val id = a.str("id", max = 200)!!.trim()
        val m = ctx.config.taskMemory!!.items.value.firstOrNull { it.id == id }
            ?: return fail("not_found", Feedback["task_memory.not_found"])
        val zone = ZoneId.systemDefault()
        return ok {
            head(m, zone)
            put("steps", JsonArray(m.steps.mapIndexed { i, s ->
                buildJsonObject { put("n", i + 1); put("at", taskTime(s.atMs, zone)); put("did", s.label) }
            }))
        }
    }
}
