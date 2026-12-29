package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.tool.markDispatched
import ai.xianhuang.agent.core.tool.markNotOk
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.REF
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.SNAP
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.argStr
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.okObj
import ai.xianhuang.agent.core.tool.str
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.action
import ai.xianhuang.agent.core.uistate.screen
import ai.xianhuang.agent.core.uistate.sessions
import ai.xianhuang.agent.core.uistate.withPortRef
import ai.xianhuang.agent.core.vault.VaultAccess
import ai.xianhuang.agent.core.vault.VaultFillTargets
import ai.xianhuang.agent.core.vault.VaultKind
import ai.xianhuang.agent.core.vault.VaultRecipient
import ai.xianhuang.agent.core.vault.VaultLabels
import ai.xianhuang.agent.core.vault.VaultUnlock
import ai.xianhuang.agent.core.vault.VaultUseRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

const val PHONE_VAULT_FILL = "phone_vault_fill"

/**
 * 用户授权后,把密码箱里的一项填进闲晃副屏上那个 App 的密码框、数字键盘,或(文本条目)普通输入框(设计见 docs/dev/vault.md)。
 * 消息、聊天类输入框只有用户这次亲口要求发送这一类时才填,卡片先展示收件人线索请用户核对([VaultFillTargets])。
 * 先找好填到哪里,找不到就不打扰用户;找到了才出卡片,写明在哪个 App、填哪一项,用户按首次选的方式(指纹或 6 位数字)验证。
 * 结果里没有密码、也没有位数;明文只在端口里用一下就清零。只在用户当面在对话里发起的任务里提供([VaultAccess]),
 * 沙箱脚本、一次多步、经验路线都调不到它。
 */
internal object PhoneVaultFill : PhoneTool {
    override val verb = Verb.VaultFill
    override val label = "填入密码箱里的密码"
    override val risk = Risk.Write
    override val sandboxCallable = false
    override val showsScreenAfter = true
    override val reportsEffect = true
    override val logged = true
    override val def = ToolDef(PHONE_VAULT_FILL, Prompts.tool(PHONE_VAULT_FILL), mapOf(
        "entry" to str("Name of the saved entry, as returned by vault_save or listed in the error of this tool, e.g. 支付宝支付密码, 身份证."),
        "reason" to str("One short line the user sees on the authorization card: what the password is for, e.g. 为 ¥36.50 的美团订单付款."),
        "ref" to str("$REF The field to fill. Leave out to use the focused field (a password field for passwords) or the number keypad on the screen."),
        "snapshotId" to str(SNAP),
    ), listOf("entry", "reason"))

    override fun available(ctx: ToolContext) = ctx.config.vault != null && VaultAccess.allowed(ctx.config.runSpec) && PHONE in ctx.sessions

    /**
     * F3/E B1:输进去了只是派发(登录、付款过没过要看下一屏);期望表达不了(密码框不回显),账本里记无法读回。
     * 没找到框、不是能填的框、用户没同意、锁着是拒绝(refused);其余失败为 failed。
     */
    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val r = fill(a, ctx)
        if (r.content["ok"] != JsonPrimitive(true)) return r.markNotOk(REFUSED)
        return r.markDispatched(ai.xianhuang.agent.core.agent.EffectExpect.None.toJson(ai.xianhuang.agent.core.agent.EffectKind.Edit))
    }

    private val REFUSED = setOf("vault_missing", "vault_declined", "vault_locked", NO_FIELD, NOT_AUTHORIZED, KEYPAD_UNREADABLE,
        VaultFillTargets.CHAT_FIELD, VaultFillTargets.SELF_FIELD, "invalid_arguments")

    private suspend fun fill(a: Args, ctx: ToolContext): ToolExecution {
        val vault = ctx.config.vault!!
        val saved = vault.entries()
        val wanted = a.str("entry", max = 200)!!
        val entry = VaultLabels.match(wanted, saved) ?: return ToolExecution(okObjFail("vault_missing", Feedback["vault.missing"]) {
            put("entries", JsonArray(saved.map(::JsonPrimitive)))
        })
        val reason = a.str("reason", max = 200)!!.trim()
        val kind = vault.kinds()[entry] ?: VaultKind.Digits
        val ref = a.ref()
        var unlocked: VaultUnlock? = null
        var refused: String? = null
        try {
            return ctx.withPortRef(ref) { r ->
                refused = null
                val res = ctx.screen.fillSecret(r?.first, r?.second, plain = kind.plainField) { target ->
                    when (val v = VaultFillTargets.check(kind, target)) {
                        is VaultFillTargets.Verdict.Refuse -> { refused = v.code; return@fillSecret null }
                        VaultFillTargets.Verdict.Chat -> {
                            // 聊天输入框:只有用户这次亲口要求把这一类发给别人才填,卡片先核对收件人(ADR 0047)
                            val said = ctx.config.utterances?.all.orEmpty()
                            if (!VaultFillTargets.askedToSend(kind, entry, said)) { refused = VaultFillTargets.CHAT_FIELD; return@fillSecret null }
                        }
                        VaultFillTargets.Verdict.Fill -> Unit
                    }
                    val chat = VaultFillTargets.chatField(target)
                    val u = vault.unlock(VaultUseRequest(entry, vault.appLabel(target.packageName), target.packageName, reason,
                        recipient = if (chat) target.recipient ?: VaultRecipient(null) else null, field = target.label))
                    unlocked = u
                    (u as? VaultUnlock.Granted)?.secret
                }
                refused?.let { code -> return@withPortRef refusal(code) }
                result(ctx, entry, unlocked, res)
            }
        } finally {
            (unlocked as? VaultUnlock.Granted)?.secret?.wipe()
        }
    }

    private fun refusal(code: String): ToolExecution = when (code) {
        VaultFillTargets.CHAT_FIELD -> fail(code, Feedback["vault.chat_field"]).countsNot()
        VaultFillTargets.SELF_FIELD -> fail(code, Feedback["vault.self_field"]).countsNot()
        else -> fail(NO_FIELD, Feedback["vault.no_field"]).countsNot()
    }

    private fun result(ctx: ToolContext, entry: String, unlocked: VaultUnlock?, res: ActionResult): ToolExecution {
        when (val u = unlocked) {
            null, is VaultUnlock.Granted -> Unit
            VaultUnlock.Missing -> return fail("vault_missing", Feedback["vault.missing"])
            VaultUnlock.Declined -> return fail("vault_declined", Feedback["vault.fill_declined"]).countsNot()
            is VaultUnlock.Locked -> return fail("vault_locked", Feedback["vault.locked"], recoverable = u.untilMs != null).countsNot()
            is VaultUnlock.Unavailable -> return fail("vault_unavailable", Feedback.format("vault.unavailable", "reason" to u.reason), recoverable = false)
        }
        return when (res) {
            is ActionResult.Ok -> ToolExecution(okObj {
                put("filled", true); put("entry", entry)
                put("how", if (res.hint == KEYPAD) KEYPAD else FIELD)
                put("message", Feedback["vault.filled"])
            }, changed = res.changed)
            is ActionResult.Failed -> when (res.reason) {
                NO_FIELD -> fail(NO_FIELD, Feedback["vault.no_field"]).countsNot()
                KEYPAD_UNREADABLE -> fail(KEYPAD_UNREADABLE, Feedback["vault.keypad_unreadable"]).countsNot()
                APP_CHANGED -> fail(APP_CHANGED, Feedback["vault.app_changed"])
                NOT_AUTHORIZED -> fail(NOT_AUTHORIZED, Feedback["vault.fill_declined"]).countsNot()
                // 失败结果里端口的补充说明可能来自界面,照常交给通用的说法,不带明文(端口从不把它写进说明)
                else -> ctx.action(ActionResult.Failed(res.reason))
            }
        }
    }

    private fun ToolExecution.countsNot() = ToolExecution(JsonObject(content + ("counts_as_failure" to JsonPrimitive(false))))

    private inline fun okObjFail(code: String, message: String, extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) =
        kotlinx.serialization.json.buildJsonObject {
            put("ok", false); put("error", code); put("message", message); put("recoverable", true); extra()
        }

    // 只写条目名字:那是用户起的名字,不是密码
    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("entry")

    /** 端口报的填法与失败码(见 [ai.xianhuang.agent.core.uistate.ScreenPort.fillSecret])。 */
    const val FIELD = "field"
    const val KEYPAD = "keypad"
    const val NO_FIELD = "vault_no_field"
    const val KEYPAD_UNREADABLE = "vault_keypad_unreadable"
    const val APP_CHANGED = "vault_app_changed"
    const val NOT_AUTHORIZED = "not_authorized"
}
