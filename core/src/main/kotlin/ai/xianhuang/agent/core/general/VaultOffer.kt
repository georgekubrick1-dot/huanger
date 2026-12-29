package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.memory.Change
import ai.xianhuang.agent.core.memory.MemoryKind
import ai.xianhuang.agent.core.memory.MemorySource
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.uistate.lastSnapshot
import ai.xianhuang.agent.core.vault.SecretText
import ai.xianhuang.agent.core.vault.VaultAccess
import ai.xianhuang.agent.core.vault.VaultIntake
import ai.xianhuang.agent.core.vault.VaultSave
import ai.xianhuang.agent.core.vault.VaultSaveRequest

/**
 * 事后兜底(ADR 0047):用户在对话里自己打出了密码、证件号、卡号、API Key,出「存进密码箱?」卡片(值从用户原话里截出预填,
 * 卡片写明这条已经发给过模型)。存好后记忆里只留引用;点「不存」这个对话里不再问同一个值。验证码、CVV 不出卡片。
 * 只在密码箱可用、用户当面的任务里;值必须逐字出自用户自己打的字([text] 由调用方保证)。
 */
internal object VaultOffer {
    /** 一处的结果:[entry] 存成的名字(没存为 null),[memory] 记忆里那条引用。 */
    data class Result(val kind: ai.xianhuang.agent.core.vault.VaultKind, val entry: String?, val memory: Change.Added?)

    fun available(ctx: ToolContext) = ctx.config.vault != null && VaultAccess.allowed(ctx.config.runSpec)

    /** [text] 里每一处可存的值依次出一张卡片(最多 [VaultIntake.MAX_OFFERS] 处);[remember] 为 true 时存好后写一条记忆引用。 */
    suspend fun offer(ctx: ToolContext, text: String, quote: String?, remember: Boolean): List<Result> {
        if (!available(ctx)) return emptyList()
        val vault = ctx.config.vault!!
        val app = runCatching { ctx.lastSnapshot?.packageName }.getOrNull()?.let { vault.appLabel(it) }
        val offers = VaultIntake.offers(text, ctx.config.conversationId, app)
        val out = mutableListOf<Result>()
        try {
            for (o in offers) {
                val secret = SecretText(o.value.copyOf())
                o.value.fill('\u0000')
                val r = try { vault.save(VaultSaveRequest(o.name, purpose = null, kind = o.kind, prefill = secret)) } finally { secret.wipe() }
                VaultIntake.handled(o)
                if (r !is VaultSave.Saved) { out += Result(o.kind, null, null); continue }
                val memory = if (remember) ctx.config.memory?.let { store ->
                    store.add(MemoryKind.fact, VaultIntake.memoryReference(o.kind, o.name), listOf(o.name, "密码箱"),
                        MemorySource("vault_ref", null, ctx.config.conversationId, store.clock(), ctx.config.runSpec?.provenance?.origin?.name)).getOrNull()
                } else null
                memory?.let(ctx::noteSaved)
                out += Result(o.kind, o.name, memory)
            }
        } finally { offers.forEach { it.value.fill('\u0000') } }
        return out
    }
}
