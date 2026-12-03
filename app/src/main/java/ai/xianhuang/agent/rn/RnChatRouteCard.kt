package ai.xianhuang.agent.rn

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.biz.CardItem
import java.util.UUID

/**
 * 对话里的路线卡:嵌入 RN 根 XhChatRouteCard,画发现页「今日路线」的同一张卡(DiscoverRouteCard → MiniRouteCard)。
 * RN 按路线编号自己取完整路线;取到前、取不到时用这里传的轻量字段画同款卡兜底。
 * [onPublish] 不为 null 时卡片下方画「发布到闲晃找搭子」按钮([publishLabel]),点了回调;调用方发出去后传 null 收起。
 */
@Composable
fun RnChatRouteCard(card: CardItem, width: Dp, onClick: () -> Unit, publishLabel: String, onPublish: (() -> Unit)?) {
    val token = remember(card.entityId) { UUID.randomUUID().toString() }
    val showPublish = onPublish != null
    val props = remember(card, width, token, showPublish, publishLabel) {
        chatRouteProps(card, token, width.value.toDouble(), publishLabel, showPublish)
    }
    RnChatCardSurface("XhChatRouteCard", token, props, width,
        initialHeight = (width.value * ROUTE_ASPECT + if (showPublish) PUBLISH_HEIGHT else 0f).dp) { event ->
        when (event) {
            "open" -> onClick()
            "publish" -> onPublish?.invoke()
        }
    }
}

/** RN 测高前的占位:小程序路线卡大致的高宽比与发布按钮高度,只是第一帧的估计,RN 报来实际高度后替换。 */
private const val ROUTE_ASPECT = 0.62f
private const val PUBLISH_HEIGHT = 52f

/** 传给 XhChatRouteCard 的属性(纯函数,便于单测):结构化字段原样带上,不从副标题反解析。 */
internal fun chatRouteProps(card: CardItem, token: String, width: Double, publishLabel: String, showPublish: Boolean): Map<String, Any?> =
    mapOf(
        "token" to token, "routeId" to card.entityId, "width" to width,
        "publishLabel" to publishLabel, "showPublish" to showPublish,
        "seed" to mapOf(
            "title" to card.title, "cityName" to card.extra["cityName"], "date" to card.extra["date"],
            "coverUrl" to card.imageUrl, "status" to card.extra["status"],
            "stopCount" to card.extra["stopCount"]?.toIntOrNull()?.toDouble(),
        ),
    )
