package ai.xianhuang.agent.ui

import android.content.Context
import ai.xianhuang.agent.R
import ai.xianhuang.agent.vault.Vault

/**
 * 密码箱卡在对话流里的位置和结局(记在 [CardLedger]):第一次出现时记下时刻,之后一直排在那个时刻,不置底;
 * Vault 不再等它(存好、取消、超时、任务停了)就关上,原地变只读。
 * 0.7.3.20 及以前画在正在跑的那一轮末尾,并把整个对话过去的卡都列出来:每发一条消息,失效的卡就跟到最底下。
 */
internal object VaultCards {
    const val KIND = "vault"

    fun id(card: Vault.Card): String = "vault-${card.id}"

    /** 按 Vault 此刻在等的 [live](只传这个对话的;没有为 null)更新账本:它开着,这个对话别的密码箱卡都关上。 */
    fun sync(ledger: CardLedger, conversationId: String, live: Vault.Card?, title: (Vault.Card) -> String) {
        val liveId = live?.let(::id)
        if (live != null) ledger.open(conversationId, liveId!!, KIND, question = title(live))
        ledger.of(conversationId).filter { it.kind == KIND && it.id != liveId && !it.closed }.forEach { ledger.close(conversationId, it.id) }
    }
}

internal fun vaultCardTitle(context: Context, card: Vault.Card): String = when (card) {
    is Vault.Card.Save -> if (card.prefill != null) context.getString(R.string.vault_offer_title) else context.getString(R.string.vault_save_title, card.entry)
    is Vault.Card.Use -> context.getString(R.string.vault_use_title, card.entry)
}
