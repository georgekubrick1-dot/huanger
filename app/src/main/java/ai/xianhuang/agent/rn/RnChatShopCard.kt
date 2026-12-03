package ai.xianhuang.agent.rn

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.biz.ShopItem
import java.util.UUID

/** 真正嵌入发现页同一个 RN 组件，不在 Compose 复制它的样式。生命周期与回调见 [RnChatCardSurface]。 */
@Composable
fun RnChatShopCard(shop: ShopItem, width: Dp, onClick: () -> Unit) {
    val token = remember(shop.id) { UUID.randomUUID().toString() }
    val props = remember(shop, width, token) {
        mapOf("token" to token, "width" to width.value.toDouble(), "shop" to mapOf(
            "id" to shop.id, "name" to shop.name, "category" to shop.category,
            "district" to shop.district, "businessArea" to shop.businessArea, "address" to shop.address,
            "distanceM" to shop.distanceM, "avgPrice" to shop.avgPrice, "rating" to shop.rating,
            "oneLiner" to shop.oneLiner, "coverUrl" to shop.coverUrl, "features" to shop.features,
            "dealSummary" to shop.dealSummary, "note" to shop.note,
        ))
    }
    RnChatCardSurface("XhChatShopCard", token, props, width, initialHeight = (width.value * 352f / 330f).dp) { event ->
        if (event == "open") onClick()
    }
}
