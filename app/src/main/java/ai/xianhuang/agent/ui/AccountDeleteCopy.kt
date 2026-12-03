package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.DeletionPreview
import ai.xianhuang.agent.i18n.tr

/** 注销最终确认时的预览状态:取中、取不到(老后端或网络)、取到了。 */
internal sealed interface DeletePreviewState {
    data object Loading : DeletePreviewState
    data object Failed : DeletePreviewState
    data class Loaded(val preview: DeletionPreview) : DeletePreviewState
}

/**
 * 注销最终确认里的「权益作废」提醒(0.6.17,后端 ADR 0054):注销完成时会员、全部点数、新人礼作废且不可恢复,已支付的订单不退款。
 * 数字全部来自注销预览接口;取不到时用不带数字的通用提醒,什么都没有时换成对应的说法。纯计算,单测见 AccountDeleteCopyTest。
 */
internal object AccountDeleteCopy {
    /** 会作废的各项(按会员、点数、新人礼的顺序);什么都没有为空。 */
    fun items(p: DeletionPreview): List<String> = listOfNotNull(
        p.membership?.let { m ->
            val name = m.tierName.ifBlank { tr(R.string.account_delete_member_fallback) }
            tr(R.string.account_delete_item_member, name, m.daysLeft.coerceAtLeast(1))
        },
        p.pointsTotal.takeIf { it > 0 }?.let { tr(R.string.account_delete_item_points, PointsCopy.number(it)) },
        if (p.hasGift) tr(R.string.account_delete_item_gift) else null,
    )

    /** 提醒正文(一段或几段,换行分开)。 */
    fun warning(state: DeletePreviewState): String = when (state) {
        DeletePreviewState.Loading -> tr(R.string.account_delete_checking)
        DeletePreviewState.Failed -> listOf(tr(R.string.account_delete_generic), tr(R.string.account_delete_rejoin))
            .joinToString("\n\n")
        is DeletePreviewState.Loaded -> {
            val p = state.preview
            val items = items(p)
            val lines = mutableListOf<String>()
            if (items.isEmpty()) {
                lines += tr(R.string.account_delete_nothing)
            } else {
                val list = items.joinToString(tr(R.string.account_delete_separator))
                lines += tr(if (items.size == 1) R.string.account_delete_forfeit_one else R.string.account_delete_forfeit_many, list)
                if (p.pointsPurchased > 0) lines += tr(R.string.account_delete_purchased, PointsCopy.number(p.pointsPurchased))
            }
            if (items.isNotEmpty() || p.paidOrders > 0) lines += tr(R.string.account_delete_no_refund)
            lines += tr(R.string.account_delete_rejoin)
            lines.joinToString("\n\n")
        }
    }

    /** 最终确认按钮:有权益要作废时写明「放弃权益」;取不到预览时按会作废写(宁可说重)。 */
    fun confirmLabel(state: DeletePreviewState): String {
        val forfeits = when (state) {
            is DeletePreviewState.Loaded -> items(state.preview).isNotEmpty()
            else -> true
        }
        return tr(if (forfeits) R.string.account_delete_confirm_forfeit else R.string.account_delete_confirm)
    }

    /** 取预览中不让点确认:用户得先看到要作废什么。 */
    fun canConfirm(state: DeletePreviewState): Boolean = state != DeletePreviewState.Loading
}
