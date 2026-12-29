package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.tool.markDispatched
import ai.xianhuang.agent.core.tool.markVerified
import ai.xianhuang.agent.core.memory.ProfileChange
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

/** 只接受本轮用户原话支持的画像修改，失败时带出现有条目供用户选择。 */
internal object ProfileEdit : AgentTool {
    override val verb = Verb.ProfileEdit
    override val risk = Risk.Read
    override val def = ToolDef("profile_edit", Prompts.tool("profile_edit"), mapOf(
        "op" to str("add, replace, or delete", listOf("add", "replace", "delete")),
        "text" to str("For add: one sentence. For replace: new text for the matched segment."),
        "match" to str("For replace or delete: unique exact segment of an existing profile sentence."),
        "quote" to str("User's exact words in this run supporting this change."),
    ), listOf("op", "quote"))

    override fun available(ctx: ToolContext) = ctx.config.profile != null && ctx.config.utterances != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val op = a.str("op")!!
        val quote = a.str("quote", max = 1000)!!
        val utterances = ctx.config.utterances!!
        if (!utterances.contains(quote)) return fail("quote_not_from_user", "The quote must be exact user words from this run.")
        val text = a.str("text", max = 160)
        val match = a.str("match", max = 160)
        if (op in setOf("add", "replace") && text == null) throw ArgError("text", "required")
        if (op in setOf("replace", "delete") && match == null) throw ArgError("match", "required")
        if (text != null && utterances.unsupportedSpecifics(text, quote).isNotEmpty())
            return fail("content_not_from_user", "The new profile text must be supported by the user's words.")
        val profile = ctx.config.profile!!
        val change = when (op) {
            "add" -> profile.add(text!!)
            "replace" -> profile.replace(match!!, text!!)
            "delete" -> profile.delete(match!!)
            else -> throw ArgError("op", "must be add, replace or delete")
        }
        return when (change) {
            is ProfileChange.Applied -> ok {
                // F3E B4:写后读回画像:新增/替换的那句在生效条目里、删掉的那段不在,才算核实;否则只算派发
                val now = profile.snapshot()
                val readBack = change.entry?.let { e -> now.any { it.id == e.id && it.text == e.text } } ?: now.none { match!! in it.text }
                val x = change.entry?.let { ai.xianhuang.agent.core.agent.EffectExpect.StoreId("profile", it.id).toJson(
                    if (op == "add") ai.xianhuang.agent.core.agent.EffectKind.Create else ai.xianhuang.agent.core.agent.EffectKind.Edit) }
                    ?: ai.xianhuang.agent.core.agent.EffectExpect.None.toJson(ai.xianhuang.agent.core.agent.EffectKind.Delete)
                if (readBack) markVerified(if (change.entry != null) "store_id" else "readback", "profile $op ${change.entry?.id ?: match}", x) else markDispatched(x)
                put("applied", true); change.entry?.let { put("id", it.id) }; put("effective", "next_run")
            }
            is ProfileChange.Rejected -> fail(change.code, "Profile change rejected. Existing entries: " +
                change.existing.joinToString(" | ") { it.text })
        }
    }
}
