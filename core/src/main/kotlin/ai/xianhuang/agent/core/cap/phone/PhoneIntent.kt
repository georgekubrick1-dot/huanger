package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.tool.markRead
import ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.Risk as ToolRisk
import ai.xianhuang.agent.core.uistate.sessions
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 副屏提速 · 声明意图(DESIGN §3.3,替代上一版的 phone_page_go):模型在一个任务里只调一次,说清要做的事(意图名 + 槽值,
 * 例如 `search` + `{"query":"抽纸"}`)。之后每次读屏,引擎认出页面流里的页就接手连续做,做完把经过和当前屏交还模型。
 *
 * 本身不碰屏幕,只记在 [ToolContext.intent];档位 act 才给模型。再调一次就换掉上一次的意图。
 */
internal object PhoneIntent : PhoneTool {
    override val verb = Verb.PhoneIntent
    override val risk = ToolRisk.Read
    override val label = "声明要做的事"
    override val def = ToolDef("phone_intent", Prompts.tool("phone_intent"), mapOf(
        "intent" to buildJsonObject {
            put("type", "string")
            put("description", "Intent name. Built-in flows: search {query} (shopping, map, deals), ride_to {destination, origin?} (taxi apps; stops before any call button; pass origin only when the user named a starting point other than where they are now), read_period {} (period apps, read only). Other names are recorded but carried by no flow.")
        },
        "slots" to buildJsonObject {
            put("type", "object")
            put("description", "Values the intent needs, as short strings, e.g. {\"query\":\"抽纸\"} or {\"destination\":\"国贸\"}; add \"origin\" when the user said where to start from.")
            put("additionalProperties", buildJsonObject { put("type", "string") })
        },
    ), listOf("intent"))

    private val NAME = Regex("^[a-z][a-z0-9_.]{1,31}$")
    private const val MAX_SLOTS = 8
    private const val MAX_SLOT_LEN = 80

    /** 不碰屏幕,不切换在操作的那块屏。 */
    override fun aimAt(o: JsonObject): String? = null

    override fun available(ctx: ToolContext): Boolean =
        PHONE in ctx.sessions && ctx.sessions.getValue(PHONE).cardsMode == CardsMode.Act

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val name = (a.o["intent"] as? JsonPrimitive)?.content?.trim()?.lowercase() ?: throw ArgError("intent", "required")
        if (!NAME.matches(name)) throw ArgError("intent", "lowercase letters, digits, _ or .")
        val raw = a.o["slots"]
        val slots = when (raw) {
            null -> emptyMap()
            is JsonObject -> raw.entries.associate { (k, v) ->
                val s = (v as? JsonPrimitive)?.content?.trim() ?: throw ArgError("slots", "values must be strings")
                k to s.take(MAX_SLOT_LEN)
            }
            else -> throw ArgError("slots", "must be an object")
        }
        if (slots.size > MAX_SLOTS) throw ArgError("slots", "at most $MAX_SLOTS")
        ctx.intent = name to slots
        ctx.intentPackage = ctx.sessions[PHONE]?.lastSnapshot?.packageName
        val known = ctx.config.pageCards?.set?.invoke()?.flows.orEmpty().filter { it.intent == name && it.enabled }
        // F3/E B1:只在本任务里登记,记下即生效;没有对外动作,账本不记
        return ToolExecution(buildJsonObject {
            put("ok", true); put("intent", name)
            put("flows", known.size)
            if (known.isNotEmpty()) put("apps", JsonArray(known.map { JsonPrimitive(it.packageName) }.distinct()))
            put("message", if (known.isEmpty()) "Noted. No page flow covers this intent; continue with normal phone tools."
                else "Noted. When a recognized page of this intent shows up, the engine runs the steps and hands back what it did with the current screen.")
        }).markRead("tool_check", "intent $name")
    }
}
