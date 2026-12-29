package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.memory.MemoryIndex
import ai.xianhuang.agent.core.memory.MemoryKind
import ai.xianhuang.agent.core.memory.MemoryRejected
import ai.xianhuang.agent.core.memory.MemorySource
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Concurrency
import ai.xianhuang.agent.core.tool.EvidenceLog
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.argStr
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.markVerified
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private const val MEMORY_SEARCH_LIMIT = 8

/** 记忆和用户本次说过的话都给了才提供。 */
private fun memoryOn(ctx: ToolContext) = ctx.config.memory != null && ctx.config.utterances != null

internal object MemorySearch : AgentTool {
    override val verb = Verb.MemorySearch
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("memory_search",
        Prompts.tool("memory_search"),
        mapOf("query" to str("Words to look for, 1-100 characters.", minLength = 1, maxLength = 100)), listOf("query"))

    override fun available(ctx: ToolContext) = memoryOn(ctx)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val q = a.str("query", max = 100)!!
        val found = MemoryIndex(ctx.config.memory!!.items.value).search(q, MEMORY_SEARCH_LIMIT)
        return ok {
            put("memories", JsonArray(found.map { (m, _) ->
                buildJsonObject { put("id", m.id); put("kind", m.kind.name); put("content", m.content) }
            }))
        }
    }

    /** 记忆里的是用户以前说的:作为用户给的事实交给核查。 */
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        return listOfNotNull((r.content["memories"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let { list ->
            Observation(ObsKind.UserSaid, list.joinToString("\n", "记忆检索「${o.argStr("query")}」:\n") { m -> ((m as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull.orEmpty() },
                source = "memory")
        })
    }
}

/** 只改 Huanger 自己的记忆,不动屏幕和外部世界。 */
internal object MemorySave : AgentTool {
    override val verb = Verb.MemorySave
    override val risk = Risk.Read
    override val def = ToolDef("memory_save",
        Prompts.tool("memory_save"),
        mapOf(
            "kind" to str("fact = about the user, preference = what the user likes, procedure = how the user wants a kind of task done.", listOf("fact", "preference", "procedure")),
            "content" to str("One sentence in the third person, at most 200 characters, e.g. 用户点外卖不要香菜."),
            "quote" to str("The user's exact words this is based on."),
            "keywords" to buildJsonObject {
                put("type", "array"); put("description", "Optional, up to 8 search words incl. synonyms.")
                put("items", buildJsonObject { put("type", "string") })
            },
        ), listOf("kind", "content", "quote"))

    override fun available(ctx: ToolContext) = memoryOn(ctx)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val kind = a.str("kind")!!.let { k -> MemoryKind.entries.find { it.name == k } ?: throw ArgError("kind", "must be fact, preference or procedure") }
        val content = a.str("content", max = MemoryStore.MAX_CONTENT)!!
        val quote = a.str("quote", max = 1000)!!
        val keywords = a.strList("keywords", 0, MemoryStore.MAX_KEYWORDS, itemMax = 30) ?: emptyList()
        val utterances = ctx.config.utterances!!
        // 引文要出自用户本次说的话;屏幕和网页上的字不能当成用户说的
        if (!utterances.contains(quote)) return fail("quote_not_from_user",
            Feedback["memory.quote_not_from_user"], recoverable = false)
        // 引文对上了,内容里的具体值(地址、号码、名字)也得是用户说过的,不能从屏幕上补
        if ((listOf(content) + keywords).any { utterances.unsupportedSpecifics(it, quote).isNotEmpty() }) return fail("content_not_from_user",
            Feedback["memory.content_not_from_user"], recoverable = false)
        // 别人的联系方式(联系人、收件人的号码、住址)只在用户这次明说「记住」「记一下」时才存(F-12)
        if (ai.xianhuang.agent.core.memory.ThirdPartyContact.blocked(content, keywords, quote, utterances)) return fail("others_contact",
            Feedback["memory.others_contact"], recoverable = false)
        // 这次结果的格式要求(「温度用摄氏度」)没说以后:照这次的要求做,不存成长期偏好(个人资料是 fact,照常记)
        if (kind != MemoryKind.fact && ai.xianhuang.agent.core.memory.MemoryExtractor.oneOffFormat(quote)) return fail("one_off_request",
            Feedback["memory.one_off_request"], recoverable = false)
        val store = ctx.config.memory!!
        val added = store.add(kind, content, keywords, MemorySource("user_said", quote.trim(), ctx.config.conversationId, store.clock(),
            ctx.config.runSpec?.provenance?.origin?.name), standing = ai.xianhuang.agent.core.memory.MemoryExtractor.isStanding(quote))
        added.getOrNull()?.let(ctx::noteSaved)
        // 命中密码、证件号、卡号、API Key 且值出自用户原话:不记值,出「存进密码箱?」卡片,存好后只记引用(ADR 0047)
        if ((added.exceptionOrNull() as? MemoryRejected)?.code == "sensitive" && VaultOffer.available(ctx)) {
            val said = listOf(quote) + utterances.all.filter { it.contains(quote.trim()) }
            val results = VaultOffer.offer(ctx, said.first(), quote, remember = true)
            results.firstOrNull { it.entry != null }?.let { r ->
                return ok {
                    put("saved", false); put("vault", true); put("entry", r.entry!!)
                    r.memory?.let { put("id", it.item.id) }
                    put("message", Feedback.format("memory.vault_saved", "entry" to r.entry, "id" to (r.memory?.item?.id ?: "-")))
                }
            }
            if (results.isNotEmpty()) return fail("vault_declined", Feedback["memory.vault_declined"], recoverable = false)
        }
        return added.fold(
            onSuccess = { c -> ok { put("id", c.item.id); put("kind", c.item.kind.name); put("status", c.item.status.name) } },
            onFailure = { e ->
                when ((e as? MemoryRejected)?.code) {
                    "sensitive" -> fail("sensitive", Feedback["memory.sensitive"], recoverable = false)
                    "memory_full" -> fail("memory_full", Feedback["memory.full"], recoverable = false)
                    "unavailable" -> fail("memory_unavailable", Feedback["memory.unavailable"], recoverable = false)
                    "too_long" -> throw ArgError("content", "must be 1-${MemoryStore.MAX_CONTENT} characters")
                    else -> throw e
                }
            },
        )
    }
}

/**
 * 用户明说要忘掉自己的一条记忆时删掉它(F-09:以前任务里没有删记忆的工具,模型拿 profile_edit 去删、对不上,只能说「被系统拒绝」)。
 * 只删晃儿自己记的这一条、能撤销(回答下面「忘掉了……撤销」),不动屏幕和别的 App,所以和 memory_save 一样不经确认卡;
 * 引文必须是用户本次的原话、而且说了要忘(忘、别记、删),屏幕和网页上的字叫删也不删。
 */
internal object MemoryForget : AgentTool {
    override val verb = Verb.MemoryForget
    override val risk = Risk.Read
    override val def = ToolDef("memory_forget",
        Prompts.tool("memory_forget"),
        mapOf(
            "id" to str("id of the memory, copied from the memory_search result.", minLength = 1, maxLength = 100),
            "quote" to str("The user's exact words asking to forget it."),
        ), listOf("id", "quote"))

    override fun available(ctx: ToolContext) = memoryOn(ctx)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val id = a.str("id", max = 100)!!
        val quote = a.str("quote", max = 1000)!!
        if (!ctx.config.utterances!!.contains(quote) || !ai.xianhuang.agent.core.memory.MemoryExtractor.asksToForget(quote))
            return fail("forget_not_asked", Feedback["memory.forget_not_asked"], recoverable = false)
        val store = ctx.config.memory!!
        return store.forget(id).fold(
            onSuccess = { c ->
                ctx.noteSaved(c)
                ok {
                    put("forgotten", true)
                    // 写后读回:这条编号已经不在记忆里才算核实
                    if (store.items.value.none { it.id == id }) markVerified("readback", "memory $id gone")
                }
            },
            onFailure = { e ->
                when ((e as? MemoryRejected)?.code) {
                    "not_found" -> fail("memory_not_found", Feedback["memory.forget_not_found"])
                    "unavailable" -> fail("memory_unavailable", Feedback["memory.unavailable"], recoverable = false)
                    else -> throw e
                }
            },
        )
    }
}
