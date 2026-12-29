package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.tool.markDispatched
import ai.xianhuang.agent.core.tool.markVerified
import ai.xianhuang.agent.core.prompt.Feedback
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
import ai.xianhuang.agent.core.vault.VaultAccess
import ai.xianhuang.agent.core.vault.VaultKind
import ai.xianhuang.agent.core.vault.VaultLabels
import ai.xianhuang.agent.core.vault.VaultSave as SaveResult
import ai.xianhuang.agent.core.vault.VaultSaveRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

const val VAULT_SAVE = "vault_save"

/**
 * 把一项(数字密码、字母密码、账号、证件号、卡号、API Key)存进密码箱(设计见 docs/dev/vault.md):出一张卡片请用户自己输入,
 * 卡片写明只加密存在这台手机上、不上传、闲晃里看不到也改不了;密码箱还没建时先请用户设 6 位校验码。模型只给名字和种类,结果里只有名字。
 * 只在用户当面在对话里发起的任务里提供([VaultAccess])。
 */
internal object VaultSave : AgentTool {
    override val verb = Verb.VaultSave
    override val label = "存进密码箱"
    override val risk = Risk.Read
    /** 自己出卡片等用户:不过锁屏关卡,也不当成只读的并行调用。 */
    override val offScreen = true
    override val def = ToolDef(VAULT_SAVE,
        Prompts.tool(VAULT_SAVE),
        mapOf(
            "entry" to str("Short name of the item, in the user's words, e.g. 支付宝支付密码 or 身份证. Never the value itself. At most ${VaultLabels.MAX_LABEL} characters."),
            "purpose" to str("Optional: what it is used for, e.g. 在支付宝付款时输入的 6 位密码."),
            "type" to str("What it is: digits = a number-only payment password; password = a login password with letters; account = a user name; id_number = ID card number; card_number = bank card number; api_key = an API key or token.",
                VaultKind.entries.map { it.wire }),
        ), listOf("entry", "type"))

    override fun available(ctx: ToolContext) = ctx.config.vault != null && VaultAccess.allowed(ctx.config.runSpec)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val vault = ctx.config.vault!!
        val entry = VaultLabels.clean(a.str("entry", max = 200)!!) ?: return fail("vault_bad_name", Feedback["vault.bad_name"])
        val purpose = a.str("purpose", max = 200)?.trim()?.takeIf { VaultLabels.clean(it.take(VaultLabels.MAX_LABEL)) != null }
        val kind = VaultKind.of(a.str("type")!!.trim()) ?: throw ArgError("type", "must be one of ${VaultKind.entries.joinToString { it.wire }}")
        return when (val r = vault.save(VaultSaveRequest(entry, purpose, kind))) {
            is SaveResult.Saved -> {
              val names = vault.entries()
              ok {
                // F3E B4:存完从密码箱条目列表读回(只有名字,不含值);列表里有才算核实
                val x = ai.xianhuang.agent.core.agent.EffectExpect.StoreId("vault", entry).toJson(ai.xianhuang.agent.core.agent.EffectKind.Create)
                if (entry in names) markVerified("store_id", "vault entry $entry", x) else markDispatched(x)
                put("saved", true); put("entry", entry); put("replaced", r.replaced)
                put("entries", JsonArray(names.map(::JsonPrimitive)))
                put("message", Feedback.format("vault.saved", "entry" to entry))
              }
            }
            SaveResult.Declined -> fail("vault_declined", Feedback["vault.save_declined"])
            SaveResult.TimedOut -> fail("vault_timeout", Feedback["vault.save_timeout"])
            is SaveResult.Locked ->
                if (r.untilMs != null) fail("vault_locked", Feedback["vault.save_cooldown"])
                else fail("vault_locked", Feedback["vault.save_locked"], recoverable = false)
            is SaveResult.Unavailable -> fail("vault_unavailable", Feedback.format("vault.save_unavailable", "reason" to r.reason), recoverable = false)
        }
    }
}
