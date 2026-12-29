package ai.xianhuang.agent.core.rules

import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.KnowledgeIndex
import ai.xianhuang.agent.core.knowledge.Surface
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.StatusRead
import ai.xianhuang.agent.core.tool.ToolStatus
import ai.xianhuang.agent.core.tool.ToolStatusKind
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 「这次任务给模型用了哪份参考资料」的运行事件(代码记录,不是模型自述;使用统计 [UsageStats] 读它):
 * `RunEvent.State(name = [EVENT], detail = "<how>:<kind>:<name>")`。
 * - how:[OPENING] 开局按任务配上、放进上下文的;[FOREGROUND] 中途切到这个 App、打开这个站点时补进上下文的;
 *   [READ] 模型用 knowledge_read / skill_read 读到的。
 * - kind:`app` / `site`(App 与网站知识,APP.md / SITE.md)、`skill`(内置技能 SKILL.md)。
 *   个人技能不在这里记(已有 [RunEvent.SkillUsed]),路书参考另有 `lushu_used`。
 */
object GuideUse {
    const val EVENT = "guide_used"
    const val OPENING = "opening"
    const val FOREGROUND = "foreground"
    const val READ = "read"

    data class Use(val how: String, val kind: String, val name: String)

    fun event(atMs: Long, how: String, kind: String, name: String) = RunEvent.State(atMs, EVENT, "$how:$kind:$name")

    /** 一份 App / 站点知识放进了上下文。 */
    fun knowledge(atMs: Long, how: String, e: KnowledgeEntry) =
        event(atMs, how, if (e.surface == Surface.Web) KnowledgeIndex.SITE else KnowledgeIndex.APP, e.name)

    /** knowledge_read / skill_read 读成了一份内置的 App、站点知识或技能;个人技能、没读成、别的工具为 null。 */
    fun read(verb: Verb?, content: JsonObject, atMs: Long): RunEvent.State? {
        if (verb != Verb.KnowledgeRead && verb != Verb.SkillRead) return null
        if (!StatusRead.succeeded(content, readTool = true)) return null
        val kind = (content["kind"] as? JsonPrimitive)?.contentOrNull?.takeIf { it in KnowledgeIndex.KINDS } ?: return null
        val name = (content["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        return event(atMs, READ, kind, name)
    }

    fun decode(detail: String): Use? {
        val p = detail.split(':', limit = 3)
        if (p.size != 3 || p.any { it.isBlank() }) return null
        return Use(p[0], p[1], p[2])
    }
}

/**
 * 本机回放用没用上(TM-4,使用统计第二版才报):每个任务一个值 [FULL] / [PARTIAL] / [MISS] / [NONE]。
 * - 回放过(有 [RunEvent.Replay],Replayer 每走一步记一条):每条回放过的路线都确定性走完(每步对上、走到最后一步)是 [FULL],
 *   否则(某一步对不上、被确认拦下、任务中途结束)是 [PARTIAL]。软回放补上的步不算路线自己走通(和 rule-hits 的 replay 口径一样)。
 * - 没回放过、但找过本机路线(有 [EVENT]):[MISS]。
 * - 都没有(回放开关关着、不在放行的 App、网页任务、讨论题没去找):[NONE]。
 *
 * [EVENT] 由主循环在「开局找回放路线」和「分段找回放路线」各记一条([looked]),不论找没找到;记录点归 D 线程(AgentLoop、SegmentHandoff)。
 * 没记 [EVENT] 的老运行记录里,没回放过的一律是 [NONE](不会把 [MISS] 误报成别的)。
 */
object ReplayUse {
    const val EVENT = "replay_lookup"
    const val FULL = "full"
    const val PARTIAL = "partial"
    const val MISS = "miss"
    const val NONE = "none"
    val VALUES = listOf(FULL, PARTIAL, MISS, NONE)

    /** 找了一次本机回放路线(找没找到都记)。 */
    fun looked(atMs: Long) = RunEvent.State(atMs, EVENT, "looked")

    fun of(events: List<RunEvent>): String {
        val replays = events.filterIsInstance<RunEvent.Replay>().groupBy { it.routeId }
        if (replays.isNotEmpty()) {
            val full = replays.values.all { steps ->
                val total = steps.maxOf { it.total }
                steps.none { !it.matched } && (steps.filter { it.matched }.maxOfOrNull { it.step } ?: 0) >= total
            }
            return if (full) FULL else PARTIAL
        }
        return if (events.any { it is RunEvent.State && it.name == EVENT }) MISS else NONE
    }
}

/**
 * 四步法(/assist)用没用上(TM-4,使用统计第二版才报)。只读主循环已经在记的运行事件,不另加记录点:
 * - 路线提示:`assist_given` 的 `route <路线 id> …`(开局匹配上一条 /assist 路线)→ knowledge kind [UsageStats.ASSIST],键是路线 id;
 * - 骨架:`assist_given` 的 `skeleton <包名> …` → knowledge kind [UsageStats.SKELETON],键是这个包所属的内置 App 知识条目名
 *   (包名不报;没有内置条目的并成 `other`);
 * - 引擎照着点:`assist_used` 的 `route <路线 id> how=auto|model … stop=end|<原因>` → `follows[]`,
 *   `stop=end` 是走完,其余是中断;`how=auto` 是开局自动照着点,`model` 是模型调 playway_follow。
 * 路线 id 不像键的(带中文、连着 7 位以上数字)并成 `other`。
 */
object AssistUse {
    const val GIVEN = ai.xianhuang.agent.core.assist.AssistTools.GIVEN
    const val USED = ai.xianhuang.agent.core.assist.AssistTools.USED

    data class Follow(val route: String, val auto: Boolean, val done: Boolean)

    /** `assist_given` 的 detail → (种类, 路线 id 或包名);不是路线、骨架的为 null。 */
    fun given(detail: String): Pair<String, String>? {
        val p = detail.trim().split(' ')
        if (p.size < 2 || p[1].isBlank()) return null
        return when (p[0]) { "route", "skeleton" -> p[0] to p[1]; else -> null }
    }

    /** `assist_used` 的 detail → 一次引擎照着点;不是路线的(rule 等)为 null。 */
    fun follow(detail: String): Follow? {
        val p = detail.trim().split(' ')
        if (p.size < 2 || p[0] != "route" || p[1].isBlank()) return null
        val how = p.firstOrNull { it.startsWith("how=") }?.removePrefix("how=")
        val stop = detail.substringAfter(" stop=", missingDelimiterValue = "").trim()
        return Follow(p[1], how == "auto", stop == "end")
    }
}

/**
 * 一次任务的使用统计(12-10 产品拍板「打开使用情况统计上报」):拼成 `POST /v1/huanger/loop-rules/usage` 的请求体
 * 和规则级统计 [LoopRuleStats] 同一个开关、各走各的接口:
 * 服务端在 page-rules 的 `loopRules.usage` 声明收这一份(caps 带 `usage1`)才发,老后端不受影响。
 *
 * 三类东西(只有键名和次数):
 * - App 知识 `knowledge[]`:内置 App 知识(kind `app`,键是条目名如 `meituan`)、网站知识(`site`,如 `jd.com`),
 *   以及路书参考(`lushu`,键是服务器的路书编号 `rb_…`)。`auto` = 代码放进上下文的次数(开局配上、中途切到那个 App 时补、
 *   开局挑中的路书),`read` = 模型用 knowledge_read 读的次数。
 * - 技能 `skills[]`:内置技能(kind `skill`,键如 `blogger-food`);`auto` = 开局按任务规格挑中、全文放进上下文,
 *   `read` = 模型用 skill_read 读的。用户自己的个人技能名字是用户起的,不报名字:全部并成一行 kind `personal`、键 `personal`。
 * - 工具 `tools[]`:模型直接调用的工具名(运行记录 ToolResult 里 source = model 的;批里的子步、回放、页面脚本不算),
 *   `ok` / `fail` / `refused` = 没失败 / 失败 / 被规则或用户拦下没执行的次数。连接的 MCP 工具名带服务名,一律并成 `mcp`。
 *
 * 只报 App 里打包的内置条目名([bundled] 认得的),其余的知识不报、技能并成 personal;不读原话、屏幕文字、工具参数和结果内容。
 *
 * 第二版([VERSION_2],服务端在 page-rules 的 `loopRules.usage2` 声明收才用;caps 带 `usage2`,TM-4)多三样:
 * - `knowledge[]` 多两种 kind:[ASSIST](/assist 路线提示,键是路线 id)、[SKELETON](骨架,键是所属内置 App 知识条目名),
 *   `auto` = 给了几次,`read` 恒为 0;
 * - `follows[]`:引擎照着点,`{key: 路线 id, auto: 其中开局自动的次数, done: 走完次数, stopped: 中断次数}`;
 * - `replay`:本机回放,[ReplayUse] 的四个值之一。
 * 第一版的请求体逐字节不变(老后端的 strict 校验照样收)。
 */
object UsageStats {
    const val VERSION = 1
    const val VERSION_2 = 2
    const val MAX_KNOWLEDGE = 64
    const val MAX_SKILLS = 32
    const val MAX_TOOLS = 128
    const val MAX_FOLLOWS = 16
    const val MAX_COUNT = 1000

    const val LUSHU = "lushu"
    const val LUSHU_EVENT = "lushu_used"
    const val PERSONAL = "personal"
    const val MCP = "mcp"
    const val OTHER = "other"
    /** /assist 路线提示(第二版)。 */
    const val ASSIST = "assist"
    /** 骨架(第二版)。 */
    const val SKELETON = "skeleton"

    /** 上报的条目键:小写字母开头,只有小写字母、数字和 `. _ -`,≤64 字;不许连着 7 位以上数字(挡住号码这类)。 */
    val KEY = Regex("^[a-z][a-z0-9._-]{0,63}$")
    /** 路书编号(服务器 `rb_` + 16 位十六进制)。 */
    val LUSHU_ID = Regex("^rb_[0-9a-f]{16}$")
    private val TOOL = Regex("^[a-z][a-z0-9_]{0,63}$")
    private val DIGITS = Regex("[0-9]{7,}")
    private val FAILED = Regex("\"status\"\\s*:\\s*\"failed\"|\"ok\"\\s*:\\s*false")
    private val REFUSED = Regex("\"status\"\\s*:\\s*\"refused\"")
    private val json = Json { ignoreUnknownKeys = true }

    fun isKey(s: String): Boolean = KEY.matches(s) && !DIGITS.containsMatchIn(s)

    /** 工具名 → 上报的键:MCP 工具(`mcp_<服务>__<工具>`)并成 `mcp`,不像内置工具名的并成 `other`。 */
    fun toolKey(name: String): String = when {
        name.startsWith("mcp_") -> MCP
        TOOL.matches(name) && !DIGITS.containsMatchIn(name) -> name
        else -> OTHER
    }

    enum class Call { Ok, Fail, Refused }

    /** 运行记录里一次工具结果算成功、失败还是被拦下:按统一结果语义([StatusRead.recorded]),截短读不成 JSON 的按字面找。 */
    fun call(resultJson: String): Call {
        val o = runCatching { json.parseToJsonElement(resultJson) as? JsonObject }.getOrNull()
        if (o == null) return when {
            REFUSED.containsMatchIn(resultJson) -> Call.Refused
            FAILED.containsMatchIn(resultJson) -> Call.Fail
            else -> Call.Ok
        }
        return when ((StatusRead.recorded(o) ?: ToolStatus.of(o)).kind) {
            ToolStatusKind.Failed -> Call.Fail
            ToolStatusKind.Refused -> Call.Refused
            else -> Call.Ok
        }
    }

    private class Use(var auto: Int = 0, var read: Int = 0) { val total get() = auto + read }

    /** 包名 → 所属内置 App 知识条目名(给 [body] 的 appOf;同一个包在几份条目里时取第一份)。 */
    fun appIndex(entries: List<KnowledgeEntry>): (String) -> String? {
        val m = HashMap<String, String>()
        for (e in entries) if (e.surface == Surface.Android) for (p in e.packages) m.putIfAbsent(p, e.name)
        return { m[it] }
    }

    /** 路线 id、App 知识条目名 → 上报的键(不像键的并成 [OTHER])。 */
    private fun keyOr(s: String?): String = s?.takeIf(::isKey) ?: OTHER

    /**
     * [bundled]:(kind, 名字) 是不是 App 里打包的内置条目(kind 为 app / site / skill)。
     * [v2]:服务端收第二版(`loopRules.usage2`)时为 true,多报 /assist、骨架、引擎照着点和本机回放;
     * [appOf]:包名 → 所属内置 App 知识条目名(骨架按它报,包名本身不报)。
     * [absence]:服务端收结局 absence(`loopRules.absence`)时为 true,见 [LoopRuleStats.outcome]。
     * 什么都没用、也没有任务结局时为 null(不发);有结局但什么都没用也发一份(看板的任务数要算上它)。
     */
    fun body(events: List<RunEvent>, brand: String, appVersion: Long, bundled: (kind: String, name: String) -> Boolean,
             v2: Boolean = false, appOf: (packageName: String) -> String? = { null }, absence: Boolean = false): JsonObject? {
        val knowledge = LinkedHashMap<Pair<String, String>, Use>()
        val skills = LinkedHashMap<Pair<String, String>, Use>()
        val tools = LinkedHashMap<String, IntArray>()
        val follows = LinkedHashMap<String, IntArray>()
        fun use(m: MutableMap<Pair<String, String>, Use>, kind: String, key: String, read: Boolean) {
            val u = m.getOrPut(kind to key) { Use() }
            if (read) u.read++ else u.auto++
        }
        for (e in events) when (e) {
            is RunEvent.State -> when (e.name) {
                GuideUse.EVENT -> GuideUse.decode(e.detail)?.let { u ->
                    if (u.kind !in KnowledgeIndex.KINDS || !isKey(u.name) || !bundled(u.kind, u.name)) return@let
                    val read = u.how == GuideUse.READ
                    if (u.kind == KnowledgeIndex.SKILL) use(skills, KnowledgeIndex.SKILL, u.name, read) else use(knowledge, u.kind, u.name, read)
                }
                LUSHU_EVENT -> e.detail.trim().takeIf(LUSHU_ID::matches)?.let { use(knowledge, LUSHU, it, read = false) }
                AssistUse.GIVEN -> if (v2) AssistUse.given(e.detail)?.let { (what, ref) ->
                    if (what == "route") use(knowledge, ASSIST, keyOr(ref), read = false)
                    else use(knowledge, SKELETON, keyOr(runCatching { appOf(ref) }.getOrNull()), read = false)
                }
                AssistUse.USED -> if (v2) AssistUse.follow(e.detail)?.let { f ->
                    val c = follows.getOrPut(keyOr(f.route)) { IntArray(3) }
                    if (f.auto) c[0]++
                    if (f.done) c[1]++ else c[2]++
                }
            }
            // viewed 只有个人技能会记(GuideRecommender.viewedPersonal);loaded / injected 的名字是内置技能的按内置算,其余是个人技能,不报名字
            is RunEvent.SkillUsed -> {
                val builtIn = e.how != "viewed" && isKey(e.name) && bundled(KnowledgeIndex.SKILL, e.name)
                if (builtIn) use(skills, KnowledgeIndex.SKILL, e.name, read = false) else use(skills, PERSONAL, PERSONAL, read = e.how == "viewed")
            }
            is RunEvent.ToolResult -> if (e.source == "model") {
                val c = tools.getOrPut(toolKey(e.tool)) { IntArray(3) }
                c[call(e.resultJson).ordinal]++
            }
            else -> Unit
        }
        val ended = events.any { it is RunEvent.TaskEnded }
        val replay = if (v2) ReplayUse.of(events) else ReplayUse.NONE
        if (!ended && knowledge.isEmpty() && skills.isEmpty() && tools.isEmpty() && follows.isEmpty() && replay == ReplayUse.NONE) return null
        fun n(v: Int) = JsonPrimitive(v.coerceIn(0, MAX_COUNT))
        fun uses(m: Map<Pair<String, String>, Use>, max: Int) = JsonArray(
            m.entries.sortedWith(compareByDescending<Map.Entry<Pair<String, String>, Use>> { it.value.total }.thenBy { it.key.first }.thenBy { it.key.second })
                .take(max).map { (k, u) ->
                    JsonObject(mapOf("kind" to JsonPrimitive(k.first), "key" to JsonPrimitive(k.second), "auto" to n(u.auto), "read" to n(u.read)))
                },
        )
        val out = linkedMapOf<String, JsonElement>(
            "v" to JsonPrimitive(if (v2) VERSION_2 else VERSION),
            "brand" to JsonPrimitive(brand.take(64)),
            "appVersion" to JsonPrimitive(appVersion.coerceAtLeast(0)),
            "outcome" to JsonPrimitive(LoopRuleStats.outcome(events, absence)),
            "knowledge" to uses(knowledge, MAX_KNOWLEDGE),
            "skills" to uses(skills, MAX_SKILLS),
            "tools" to JsonArray(
                tools.entries.sortedWith(compareByDescending<Map.Entry<String, IntArray>> { it.value.sum() }.thenBy { it.key })
                    .take(MAX_TOOLS).map { (k, c) ->
                        JsonObject(mapOf("key" to JsonPrimitive(k), "ok" to n(c[0]), "fail" to n(c[1]), "refused" to n(c[2])))
                    },
            ),
        )
        if (v2) {
            out["follows"] = JsonArray(
                follows.entries.sortedWith(compareByDescending<Map.Entry<String, IntArray>> { it.value[1] + it.value[2] }.thenBy { it.key })
                    .take(MAX_FOLLOWS).map { (k, c) ->
                        JsonObject(mapOf("key" to JsonPrimitive(k), "auto" to n(c[0]), "done" to n(c[1]), "stopped" to n(c[2])))
                    },
            )
            out["replay"] = JsonPrimitive(replay)
        }
        return JsonObject(out)
    }
}
