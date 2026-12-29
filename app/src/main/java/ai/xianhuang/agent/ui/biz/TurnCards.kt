package ai.xianhuang.agent.ui.biz

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.core.biz.BizCardRules
import ai.xianhuang.agent.ui.theme.HuangerTheme
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

/**
 * 对话里的业务卡片怎么接进对话页(docs/dev/chat-biz-cards.md 第一节):[batches] 按运行编号取这一轮的卡片批次,
 * 每批画在晃儿气泡里出卡之后的那段话上面(见 `bodyRows`);[render] 画其中一批。没有业务能力时对话页拿到的是 null,不画卡。
 */
class TurnCardsHost(
    val batches: (runId: String) -> RunCardBatches,
    val render: @Composable (batch: CardBatchItem, send: ((String) -> Boolean)?) -> Unit,
)

/** 没有业务能力时的对话页接线:null。有就按 [pages] 取批次、用 [TurnCardBatch] 画。 */
fun turnCardsHost(pages: BizPages?, open: (BizPage) -> Unit): TurnCardsHost? = pages?.let { p ->
    TurnCardsHost(p::batches) { batch, send -> TurnCardBatch(batch, open, send) }
}

/**
 * 各轮(按 [runIds],null 表示这一轮没有运行编号)显示的卡片批次,已套 [CardRules.forTurn]。
 * 初始值取各批次此刻的值:滚回屏幕、重开对话的第一帧就有卡,不先画 0 高度再撑开。
 */
@Composable
fun rememberTurnCardBatches(host: TurnCardsHost?, runIds: List<String?>): List<List<CardBatchItem>> {
    val sources = remember(host, runIds) {
        if (host == null) emptyList() else runIds.map { id -> id?.let(host.batches) ?: RunCardBatches.Empty }
    }
    val initial = remember(sources) { sources.map { CardRules.forTurn(it.current()) } }
    val flow = remember(sources) {
        if (sources.isEmpty()) flowOf(emptyList())
        else combine(sources.map { it.updates }) { all -> all.map { CardRules.forTurn(it) } }
    }
    val shown by flow.collectAsState(initial)
    return shown
}

/**
 * 对话里的一批业务卡片,画在晃儿气泡里那段话的上面:一行横向滑动(LazyRow),不换行。宽度按气泡里能用的宽算:
 * 普通卡约 [CARD_WIDTH],露出下一张一角;路线大卡 [ROUTE_WIDTH](占满)。只有一张也同宽、靠左。横向手势归这一行,纵向手势照常交给外层对话流。
 * 点开按实体类型进 App 里的页面(店铺、地点、精选、路线),团购开美团链接,不跳转的不响应点击。
 */
@Composable
fun TurnCardBatch(batch: CardBatchItem, open: (BizPage) -> Unit, send: ((String) -> Boolean)? = null) {
    if (batch.cards.isEmpty()) return
    val context = LocalContext.current
    // 卡片存下来的封面是短时有效的签名地址;过期取不到时按实体问一个新地址
    val pages = remember(context) { BizWiring.pages(context) }
    // 卡片颜色跟对话页深浅色走同一套令牌(XhCardColors);店铺卡是 RN 组件,自己按宿主深浅色取发现页令牌
    CompositionLocalProvider(LocalXhCardColors provides xhCardColors(HuangerTheme.colors)) {
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("biz-cards")) {
    val room = maxWidth
    LazyRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(XhShopCard.Gap),
    ) {
        items(batch.cards, key = { it.entityType + ":" + it.entityId }) { card ->
            val click: (() -> Unit)? = when {
                card.target != null -> ({ open(card.target) })
                card.external != null -> ({ openExternal(context, card.external) })
                else -> null
            }
            val refresh: (suspend () -> String?)? = pages?.let { p -> { p.cardImage(card) } }
            if (card.entityType == CardRules.ROUTE) {
                // 路线卡嵌入发现页「今日路线」同款 RN 卡(RnChatRouteCard)。发布不跳发布页:替用户在对话里发一句「把这条路线发布」,
                // 由晃儿接着办;发出去后按钮收起,不重复发
                val request = CardRules.publishRequest(card)?.takeIf { send != null }
                var asked by rememberSaveable(card.entityId) { mutableStateOf(false) }
                ai.xianhuang.agent.rn.RnChatRouteCard(card, room * ROUTE_WIDTH, onClick = { click?.invoke() },
                    publishLabel = CardRules.PUBLISH,
                    onPublish = if (request != null && !asked) ({ if (send?.invoke(request) == true) asked = true }) else null)
            }
            else if (card.entityType == "shop") {
                val screen = LocalConfiguration.current.screenWidthDp.toFloat()
                val columns = maxOf(2, kotlin.math.floor((screen - 32f + 10f) / 175f).toInt())
                val listWidth = ((screen - 32f - 10f * (columns - 1)) / columns).dp
                ai.xianhuang.agent.rn.RnChatShopCard(card.asShop(), width = minOf(listWidth, room), onClick = { click?.invoke() })
            }
            // 打车结果卡(ride_result_card 出的):不跳转,宽占满气泡
            else if (card.entityType == ai.xianhuang.agent.core.ride.RideResult.TYPE) {
                ai.xianhuang.agent.core.ride.RideResult.of(card.entityType, card.extra)?.let { ride ->
                    // 挂单等接单(0.7.1):「刷新状态」「取消叫车」都只替用户发一句话,由晃儿接着办;取消前晃儿照样弹确认卡
                    val ref = RideCardActions.ref(ride)
                    val refreshText = androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.ride_card_refresh_request, ref)
                    val cancelText = androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.ride_card_cancel_request, ref)
                    val actions = RideCardActions.shown(ride, send != null)
                    RideResultCard(ride, card.extra[ai.xianhuang.agent.core.ride.RideResult.K_MAP]?.let { java.io.File(it) }, room, HuangerTheme.colors.isDark,
                        onRefresh = if (actions) ({ send?.invoke(refreshText) }) else null,
                        onCancel = if (actions) ({ send?.invoke(cancelText) }) else null)
                }
            }
            // 外卖/电商/团购下单结果卡(order_result_card 出的):不跳转,宽占满气泡
            else if (card.entityType == ai.xianhuang.agent.core.order.DeliveryResult.TYPE) {
                ai.xianhuang.agent.core.order.DeliveryResult.of(card.entityType, card.extra)?.let { order ->
                    DeliveryResultCard(order, card.extra[ai.xianhuang.agent.core.order.DeliveryResult.K_IMAGE]?.let { java.io.File(it) }, room, HuangerTheme.colors.isDark)
                }
            }
            // 比价结果卡(price_compare_card 出的):宽占满气泡;「帮我下单」走 send 回复通道发一条用户消息,不直接下单
            else if (card.entityType == ai.xianhuang.agent.core.order.PriceCompareResult.TYPE) {
                ai.xianhuang.agent.core.order.PriceCompareResult.of(card.entityType, card.extra)?.let { cmp ->
                    var picked by rememberSaveable(card.entityId) { mutableStateOf<Int?>(null) }
                    PriceCompareCard(
                        result = cmp,
                        width = room,
                        dark = HuangerTheme.colors.isDark,
                        picked = picked,
                        onThink = if (send != null) ({ picked = 0 }) else null,
                        onOrder = if (send != null) ({ if (send.invoke(cmp.orderRequestText)) picked = 1 }) else null,
                    )
                }
            }
            // 询问卡(inquiry_card 出的,0.7.2.7):决策卡的样子、卡头「询问」;回话按钮替用户发一句话,跳页按钮进 App 里的页,关闭只收起
            else if (card.entityType == ai.xianhuang.agent.core.inquiry.Inquiry.TYPE) {
                val actions = ai.xianhuang.agent.core.inquiry.Inquiry.decode(card.extra[ai.xianhuang.agent.core.inquiry.Inquiry.K_ACTIONS])
                if (actions != null) {
                    var done by rememberSaveable(card.entityId) { mutableStateOf<String?>(null) }
                    val prompt = listOfNotNull(card.extra[ai.xianhuang.agent.core.inquiry.Inquiry.K_QUESTION] ?: card.title,
                        card.extra[ai.xianhuang.agent.core.inquiry.Inquiry.K_DETAIL]).joinToString("\n")
                    val inquiry = ai.xianhuang.agent.core.inquiry.Inquiry(actions)
                    androidx.compose.foundation.layout.Box(Modifier.width(room)) {
                        if (done != null || send == null) ai.xianhuang.agent.ui.InquiryDecided(prompt, inquiry, done, null, null)
                        else ai.xianhuang.agent.ui.InquiryDecision(prompt, inquiry, null, onReply = { r -> if (send.invoke(r)) done = r })
                    }
                }
            }
            // 团购券:只用我们返回的链接打开(card.external),没有链接不可点
            else if (card.entityType == BizCardRules.DEAL) ChatDealCard(card, card.external?.let { l -> { openExternal(context, l) } }, room * DEAL_WIDTH, refresh = refresh)
            else ResultCard(card, click, room * CARD_WIDTH, refresh = refresh)
        }
    }
    }
    }
}

/** 使用原始结构化字段适配列表卡，不从拼接的副标题反解析价格或地址。 */
internal fun CardItem.asShop() = ShopItem(
    id = entityId, name = title,
    category = extra["category"], district = extra["district"], businessArea = extra["businessArea"],
    address = extra["address"], distanceM = extra["distanceM"]?.toDoubleOrNull(),
    avgPrice = extra["avgPrice"]?.toDoubleOrNull(), rating = extra["rating"]?.toDoubleOrNull(),
    oneLiner = extra["oneLiner"], coverUrl = imageUrl, dealSummary = extra["dealSummary"], note = extra["note"],
    features = extra["features"]?.let { raw -> runCatching {
        (kotlinx.serialization.json.Json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonArray)
            ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
    }.getOrNull() }.orEmpty(),
)

/** 普通卡(店铺、景区、酒店、精选)占气泡内宽的比例:露出下一张一角。 */
const val CARD_WIDTH = 0.62f
/** 路线大卡占气泡内宽的比例。 */
const val ROUTE_WIDTH = 1f

/** 打车结果卡的按钮规则(0.7.1 待修清单第 9 节):只有挂单等接单、并且有回复通道时才放;话里点名订单号,没有订单号时点名终点。 */
internal object RideCardActions {
    fun shown(ride: ai.xianhuang.agent.core.ride.RideResult, canSend: Boolean): Boolean = ride.pending && canSend
    fun ref(ride: ai.xianhuang.agent.core.ride.RideResult): String = ride.orderId ?: ride.dropoff ?: ""
}
