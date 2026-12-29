package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Trust
import ai.xianhuang.agent.core.observation.Untrusted
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Concurrency
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.okObj
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** 一条搜索结果:标题、链接、摘要、站点名、发布时间(没有为 null)。 */
data class SearchHit(val title: String, val url: String, val snippet: String, val site: String?, val publishedAt: String?)

/** 一次搜索的条件;[recency] 是 day / week / month / year,[site] 是主机名。 */
data class SearchRequest(val query: String, val recency: String?, val site: String?, val count: Int)

/** 搜索的结果:拿到了,或为什么拿不到(code 照后端,如 out_of_credits、search_daily_limit、search_disabled)。 */
sealed interface SearchOutcome {
    data class Ok(val hits: List<SearchHit>) : SearchOutcome
    data class Failed(val code: String, val message: String) : SearchOutcome
}

/** App 一侧提供的联网搜索入口(后端 `/v1/huanger/search`)。 */
fun interface SearchSource {
    suspend fun search(r: SearchRequest): SearchOutcome
}

const val WEB_SEARCH = "web_search"

/**
 * 联网搜索:查资料、找出处、问最新消息时先调它拿标题、链接、摘要,要看原文再用 web_read_page / web_navigate 打开链接。
 * 只读、不动屏幕;结果来自网页,按不可信内容包起来。后端开了才提供(App 按 /me/limits 的 webSearch 给 [ToolConfig.search])。
 */
internal object WebSearch : AgentTool {
    const val QUERY_MAX = 200
    const val COUNT_MAX = 10
    const val COUNT_DEFAULT = 8
    private val RECENCY = listOf("day", "week", "month", "year")
    private val HOST = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")
    /** 搜不了时:如实告诉用户没查成,不拿旧知识下结论(0.6.17「iPhone 没有折叠屏」)。 */
    const val NO_MEMORY_VERDICT = "If you cannot check another way, tell the user search is unavailable and that you could not verify; do not settle the question from memory."

    override val verb = Verb.WebSearch
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val label = "联网搜索"
    override val def = ToolDef(WEB_SEARCH, Prompts.tool(WEB_SEARCH), mapOf(
        "query" to buildJsonObject {
            put("type", "string"); put("maxLength", QUERY_MAX)
            put("description", "Search words, short and specific (keywords work better than a long sentence)")
        },
        "recency" to buildJsonObject {
            put("type", "string"); put("enum", buildJsonArray { RECENCY.forEach { add(JsonPrimitive(it)) } })
            put("description", "Only pages published within this period; omit for no limit")
        },
        "site" to buildJsonObject {
            put("type", "string"); put("description", "Only this site, as a host name such as zhihu.com; omit for the whole web")
        },
        "count" to buildJsonObject {
            put("type", "integer"); put("minimum", 1); put("maximum", COUNT_MAX); put("description", "How many results, default $COUNT_DEFAULT")
        },
    ), listOf("query"))

    override fun available(ctx: ToolContext) = ctx.config.search != null

    /** 参数 → 请求;不合法抛 [ArgError]。 */
    fun request(a: Args): SearchRequest {
        val query = a.str("query", max = QUERY_MAX * 2)!!.replace(Regex("\\s+"), " ").trim()
        if (query.isEmpty()) throw ArgError("query", "must not be empty")
        if (query.length > QUERY_MAX) throw ArgError("query", "at most $QUERY_MAX characters; use fewer, sharper keywords")
        val recency = a.str("recency", min = 0, max = 20)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (recency != null && recency !in RECENCY) throw ArgError("recency", "must be one of ${RECENCY.joinToString("/")}")
        val site = a.str("site", min = 0, max = 200)?.trim()?.lowercase()
            ?.removePrefix("https://")?.removePrefix("http://")?.substringBefore('/')?.removePrefix("www.")?.takeIf { it.isNotEmpty() }
        if (site != null && !HOST.matches(site)) throw ArgError("site", "must be a host name such as zhihu.com")
        val count = a.int("count", 1, COUNT_MAX) ?: COUNT_DEFAULT
        if (count !in 1..COUNT_MAX) throw ArgError("count", "must be 1–$COUNT_MAX")
        return SearchRequest(query, recency, site, count)
    }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val r = request(a)
        return when (val out = ctx.config.search!!.search(r)) {
            is SearchOutcome.Ok -> ToolExecution(okObj {
                put("query", r.query)
                if (out.hits.isEmpty()) put("note", "No results. Try other or fewer keywords, drop recency/site, or open a search page with web_navigate. No results is not proof that it does not exist: if nothing turns up, say you found no reliable information.")
                putJsonArray("results") {
                    out.hits.forEachIndexed { i, h ->
                        add(buildJsonObject {
                            put("n", i + 1)
                            put("title", h.title)
                            put("url", h.url)
                            h.site?.let { put("site", it) }
                            h.publishedAt?.let { put("published", it) }
                            put("snippet", Untrusted.wrap(h.snippet))
                        })
                    }
                }
            })
            is SearchOutcome.Failed -> when (out.code) {
                "out_of_credits" -> fail(out.code, "The user's 闲晃 points are used up, so search is unavailable. Tell the user; you may open a search page with web_navigate instead. $NO_MEMORY_VERDICT", false)
                "search_daily_limit" -> fail(out.code, "Today's search limit is used up. Open a search page with web_navigate instead. $NO_MEMORY_VERDICT", false)
                "search_disabled" -> fail(out.code, "Search is turned off right now. Open a search page with web_navigate instead. $NO_MEMORY_VERDICT", false)
                else -> fail(out.code, "Search failed (${out.message.take(120)}). Try once more, or open a search page with web_navigate. $NO_MEMORY_VERDICT")
            }
        }
    }

    /** 搜到的条目记成不可信的读到的东西(来源是搜索结果,不是哪一页)。 */
    override fun observations(o: JsonObject, r: ToolExecution, log: ai.xianhuang.agent.core.tool.EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        val items = (r.content["results"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        if (items.isEmpty()) return emptyList()
        val q = (r.content["query"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val text = items.joinToString("\n") { e ->
            fun s(k: String) = (e[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            "${s("n")}. ${s("title")} ${s("url")}\n${s("snippet").removePrefix(Untrusted.OPEN).removeSuffix(Untrusted.CLOSE).trim()}"
        }
        return listOf(Observation(ObsKind.Read, text, source = "search", title = "搜索:$q", trust = Trust.Untrusted))
    }
}
