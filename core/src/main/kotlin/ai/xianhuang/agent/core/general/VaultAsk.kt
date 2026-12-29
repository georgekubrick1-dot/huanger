package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.uistate.lastSnapshot
import ai.xianhuang.agent.core.vault.VaultAccess
import ai.xianhuang.agent.core.vault.VaultIntake
import ai.xianhuang.agent.core.vault.VaultKind
import ai.xianhuang.agent.core.vault.VaultSave
import ai.xianhuang.agent.core.vault.VaultSaveRequest
import kotlinx.serialization.json.put

/**
 * 事前拦截(ADR 0047):ask_user 要向用户要密码、证件号、银行卡号、API Key 时(问题里提到,或问的时候屏上拿着焦点的是这类框),
 * 改出密码箱录入卡片。已经存过同类的不出卡片,直接告诉模型用哪一项。只在密码箱可用、用户当面的任务里拦([VaultAccess]);
 * 别的运行照常问(之后用户若在对话里打出来,由事后兜底的「存进密码箱?」卡片接住)。
 */
internal object VaultAsk {
    /** 屏上焦点是密码框 / 证件号框时,问句要的是填进去的那个值(「请输入」「告诉我」),不是别的事(「要登录吗」)。 */
    private val ASKS_VALUE = Regex("输入|填写|提供|告诉我|发给我|是多少|(?<![A-Za-z])(?:enter|provide|type in)(?![A-Za-z])", RegexOption.IGNORE_CASE)

    suspend fun intercept(question: String, ctx: ToolContext): ToolExecution? {
        val vault = ctx.config.vault ?: return null
        if (!VaultAccess.allowed(ctx.config.runSpec)) return null
        val snap = runCatching { ctx.lastSnapshot }.getOrNull()
        val kind = VaultIntake.asksFor(question)
            ?: snap?.let { VaultIntake.focusedFieldKind(it.elements) }?.takeIf { ASKS_VALUE.containsMatchIn(question) }
            ?: return null
        val app = snap?.packageName?.let { vault.appLabel(it) }
        val name = VaultIntake.defaultName(kind, app.takeIf { kind == VaultKind.Password || kind == VaultKind.ApiKey })
        VaultIntake.existing(kind, name, vault.kinds())?.let { have ->
            return ok {
                put("asked", false); put("vault", true); put("entry", have)
                put("message", Feedback.format("vault.ask_have", "entry" to have))
            }
        }
        return when (val r = vault.save(VaultSaveRequest(name, purpose = null, kind = kind))) {
            is VaultSave.Saved -> ok {
                put("asked", false); put("vault", true); put("saved", true); put("entry", name)
                put("message", Feedback.format("vault.ask_saved", "entry" to name))
            }
            VaultSave.Declined, VaultSave.TimedOut -> fail("vault_declined", Feedback["vault.ask_declined"]).let {
                ToolExecution(kotlinx.serialization.json.JsonObject(it.content + ("counts_as_failure" to kotlinx.serialization.json.JsonPrimitive(false))))
            }
            is VaultSave.Locked -> fail("vault_locked", Feedback["vault.locked"], recoverable = false)
            is VaultSave.Unavailable -> fail("vault_unavailable", Feedback.format("vault.save_unavailable", "reason" to r.reason), recoverable = false)
        }
    }
}
