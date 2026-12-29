package ai.xianhuang.agent.core.order

import ai.xianhuang.agent.core.tool.markShown
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.ride.RideCardPort
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.str
import ai.xianhuang.agent.core.uistate.INTERFACES
import ai.xianhuang.agent.core.uistate.lastSnapshot
import ai.xianhuang.agent.core.visual.Recall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * order_result_card:外卖、电商、团购或酒旅订单已经下单/付款/出券成功后,把订单页读到的原文做成一张订单结果卡放进对话。
 * 只在订单已经成功的页面出卡;购物车、结算确认页、等待付款收银台、已取消页一律拒绝出卡。
 * 复用 [RideCardPort] 存裁剪缩略图与发布卡片批次。
 */
internal object OrderResultCardTool : AgentTool {
    override val verb = Verb.OrderResultCard
    override val label = "订单结果卡"
    override val risk = Risk.Read
    override val offScreen = true
    override val deferred = true

    override val def = ToolDef(DeliveryResult.TOOL, Prompts.tool(DeliveryResult.TOOL), mapOf(
        "kind" to buildJsonObject {
            put("type", "string")
            put("enum", JsonArray(listOf("food", "shop", "deal", "travel").map(::JsonPrimitive)))
            put("description", "Order type, judged from the order page content, not the app or skill: food (delivered to the user's address within tens of minutes, rider/ETA today), deal (used in store: voucher code, validity, booking or queue number), shop (parcel shipping, tracking, arrives in days), travel (check-in dates, train/flight, passengers).")
        },
        "status" to str("Order state exactly as shown on the order page, e.g. 商家已接单, 已发货, 团购已出券; used to check completion and shown on the item line. The card writes its own title."),
        "merchant" to str("Shop, restaurant, or platform name as shown, e.g. 老乡鸡, 京东自营, 美团 · 海底捞."),
        "distance" to str("Distance or platform note as shown, e.g. 1.8 公里."),
        "eta" to str("Delivery/shipping/validity badge text as shown, e.g. 约 30 分钟送达, 预计明天送达, 购买后 90 天内有效."),
        "itemTitle" to str("Main item/dish/package title as shown, e.g. 农家小炒肉套餐 + 鸡汤."),
        "itemDetail" to str("Quantity, spec, discount, or rule summary as shown, e.g. 共 2 件 · 已用满减券省 8 元."),
        "price" to str("Paid amount exactly as shown, e.g. ¥36.8. Never convert or round."),
        "address" to str("Delivery/pickup/store address as shown, e.g. 光谷软件园 C3 栋 6 楼."),
        "orderTail" to str("Last 4 characters of order number or voucher code when shown (never full voucher code)."),
        "rider" to str("Courier/rider info when shown, e.g. 骑手王师傅配送中."),
        "screenshotId" to int("screenshotId to crop the item/store thumbnail from: prefer the order detail screen; if the success page has only a checkmark/text and no item thumbnail, pass the screenshotId of this order's item page seen earlier in this task. Not a spec-selection panel or promotion page.", 1),
        "imageBox" to buildJsonObject {
            put("type", "array"); put("minItems", 4); put("maxItems", 4)
            put("items", buildJsonObject { put("type", "integer"); put("minimum", 0); put("maximum", 999) })
            put("description", "Item/store thumbnail area on that screen as [left, top, right, bottom] on the 0-999 grid: fractions of the whole screenshot (same as element positions), not pixels. Cover the whole thumbnail, larger rather than smaller; it is snapped to the real picture on that screen.")
        },
    ), listOf("kind"))

    override fun available(ctx: ToolContext) = ctx.config.rideCards != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val port = ctx.config.rideCards ?: return fail("unavailable", "Order result cards are not available in this task.")
        val rawStatus = a.str("status", min = 0, max = 100)
        DeliveryResult.unfinishedReason(rawStatus)?.let { code ->
            return fail(code, "Do not show an order result card while the order is unpaid, on checkout/cart, or cancelled ($rawStatus). Show it only after the order page confirms placement/payment.")
        }
        val order = DeliveryResult.parse { k -> a.str(k, min = 0, max = 200) }
        if (order.merchant == null && order.itemTitle == null && order.price == null) {
            return fail("empty_order", "Provide at least one of merchant, itemTitle, or price read from the completed order page.")
        }
        // 填的类型和填的内容明显对不上时提醒一次,让模型对照订单页自己确认;再调用就按它填的出卡
        val kindNote = if (ctx.orderKindChecked) null else OrderKindCheck.check(order.kind) { k -> a.str(k, min = 0, max = 200) }?.let { m ->
            Feedback.format("order.kind_check", "kind" to order.kind, "evidence" to m.evidence.joinToString(", "), "like" to m.like)
        }
        // 没带商品图、但本任务留着能回看的截图时提醒一次;页面确实没有小图的,再调用一次照常出卡
        val shotId = a.int("screenshotId", 1, Int.MAX_VALUE)
        val noImageArgs = a.o["screenshotId"] == null || a.o["imageBox"] == null
        // 页面上认得出订单详情页商品图或商品页主图时,不必再让模型补框(见 OrderThumb)
        val imageNote = if (ctx.orderImageChecked || !noImageArgs || ctx.shots.recalls.none { it.png != null } ||
            (ctx.config.imageOps?.let { ops -> OrderThumb.choose(ctx.shots.recalls.toList(), null, null, null, ops).pick } != null)) null
            else Feedback["order.image_missing"]
        if (kindNote != null || imageNote != null) {
            if (kindNote != null) ctx.orderKindChecked = true
            if (imageNote != null) ctx.orderImageChecked = true
            return when {
                kindNote != null && imageNote != null ->
                    failWithRecalls(ctx, "kind_check", Feedback.format("order.check_both", "kind_check" to kindNote, "image_missing" to imageNote), shotId)
                kindNote != null -> fail("kind_check", kindNote)
                else -> failWithRecalls(ctx, "image_missing", imageNote!!, shotId)
            }
        }
        val box = OrderImageBox.fromJson(a.o["imageBox"] as? JsonArray)
        val badBox = a.o["imageBox"] != null && box == null
        // 带了图但框裁不出来(太小、越界、截图没留着)时提醒重框一次,与没带图的提醒共用一次;再调用照常出卡,裁不出就无图
        if (!ctx.orderImageChecked && a.o["screenshotId"] != null && a.o["imageBox"] != null) {
            (pageRejectedNote(ctx, shotId) ?: imageInvalidNote(ctx, shotId, box, a.o["imageBox"].toString()))?.let { note ->
                ctx.orderImageChecked = true
                return failWithRecalls(ctx, "image_invalid", note, shotId)
            }
        }
        val (imgPath, imgNote) = if (badBox) null to "image_box_invalid" else cropImage(ctx, port, shotId, box)
        val runId = port.runId() ?: ctx.config.runSpec?.id?.value ?: "order"
        val id = "order-" + (shotId ?: ctx.clock())
        port.publish(BizCardBatch(runId, DeliveryResult.TOOL, listOf(order.toCard(id, imgPath)), ctx.clock()))
        // F3E B4:出卡只是显示,不再置 orderPlacedOrHandedOff;「这一单下了」改记账本里的 order 条目(字段是模型自填的,只算派发,
        // 交回答前按订单页上的状态再读一次)。比价卡收不收按钮看 [ToolContext.orderSettled]
        noteOrder(ctx, order, rawStatus)
        // 外卖单记进本机的常点清单(店、菜、地址、实付),以后判「常规外卖」用(见 RoutineOrder);只记本机,不上传
        if (order.kind == DeliveryResult.KIND_FOOD) runCatching {
            ctx.config.routineOrders?.record(ai.xianhuang.agent.core.action.RoutineOrder.PastOrder(
                ctx.lastSnapshot?.packageName, order.merchant, order.itemTitle, order.address, order.price))
        }
        return ok {
            markShown("order card")
            put("shown", true)
            put("kind", order.kind)
            put("image", imgPath != null)
            imgNote?.let { put("imageNote", it) }
            put("missing", buildJsonArray {
                listOf(
                    "merchant" to order.merchant, "eta" to order.eta, "itemTitle" to order.itemTitle,
                    "itemDetail" to order.itemDetail, "price" to order.price, "address" to order.address,
                ).filter { it.second == null }.forEach { add(JsonPrimitive(it.first)) }
            })
        }
    }

    /**
     * 账本记一笔 order(e.ledger 为 off 时不记):期望订单页上读到这个状态(没写状态时读到商家或商品名)。
     * 写了状态的这笔核实了就说明订单已经付过款([ai.xianhuang.agent.core.agent.Effect.provesPaid]):待付款、收银台、支付失败、
     * 已取消这类状态上面已经拒绝出卡([DeliveryResult.unfinishedReason]),走到这里的状态都是付过款之后才会有的;
     * 交回答前还要在订单页上读到这个状态才算核实。之前交给用户的付款据此确认,同一笔订单按实付金额认。
     */
    private fun noteOrder(ctx: ToolContext, order: DeliveryResult, status: String?) {
        if (ai.xianhuang.agent.core.rules.Rules.tier(ai.xianhuang.agent.core.agent.EffectSwitches.LEDGER) == ai.xianhuang.agent.core.rules.Tier.Off) return
        val stated = status?.trim()?.takeIf { it.isNotEmpty() }
        val text = stated ?: order.itemTitle ?: order.merchant ?: return
        val target = listOfNotNull(order.merchant, order.itemTitle).joinToString(" ").ifEmpty { text }
        ctx.effects.record(ctx.currentStep, ctx.callId, DeliveryResult.TOOL, ai.xianhuang.agent.core.agent.EffectKind.Order, target,
            ai.xianhuang.agent.core.agent.EffectExpect.Present(text, ctx.lastSnapshot?.packageName), ai.xianhuang.agent.core.agent.EffectStatus.Dispatched, null, ctx.evidence.ledger.lastId,
            amount = order.price, provesPaid = stated != null)
    }

    /**
     * 模型挑的是规格面板或促销页、本任务又认不出订单详情页商品图和商品页主图时,提醒一次换一屏(规格不是实际买的那份、图带促销字)。
     * 能自己认出时不拦,裁图时直接换用那张。
     */
    private fun pageRejectedNote(ctx: ToolContext, shotId: Int?): String? {
        val recalls = ctx.shots.recalls.toList()
        val r = shotId?.let { id -> recalls.lastOrNull { it.id == id && it.png != null } } ?: return null
        val page = OrderThumb.page(r.elementsText)
        if (page != OrderThumb.Page.SPEC && page != OrderThumb.Page.PROMO) return null
        val ops = ctx.config.imageOps ?: return null
        if (OrderThumb.choose(recalls, null, null, r.app, ops).pick != null) return null
        return Feedback.format("order.image_invalid", "reason" to Feedback.format("order.image_invalid.page", "id" to shotId))
    }

    /** 框不合格时给模型的说明(为什么、截图宽高、最小边长、坐标单位);合格或无法判断时返回 null。 */
    private fun imageInvalidNote(ctx: ToolContext, shotId: Int?, box: List<Int>?, rawBox: String): String? {
        val ops = ctx.config.imageOps ?: return null
        val png = shotId?.let { id -> ctx.shots.recalls.lastOrNull { it.id == id }?.png }
        val reason = if (png == null) {
            Feedback.format("order.image_invalid.not_kept", "id" to (shotId ?: "?"))
        } else {
            val (w, h) = runCatching { ops.size(png) }.getOrNull() ?: return null
            // 框在 0–999 内、能裁出来就不拦;越界的框能吸附到页面上的真实图片也不拦
            if (box != null && box.all { it in 0..999 } && OrderImageBox.normalized(box, w, h) != null) return null
            val clamped = box?.takeIf { it.size == 4 }?.map { it.coerceIn(0, 999) }?.toIntArray()
            val recall = ctx.shots.recalls.lastOrNull { it.id == shotId }
            if (clamped != null && recall != null && OrderThumb.snap(clamped, recall.images) != null) return null
            val vars = arrayOf<Pair<String, Any?>>(
                "id" to shotId, "box" to rawBox, "width" to w, "height" to h, "min" to OrderImageBox.MIN_SIDE,
                "min_w" to OrderImageBox.minGrid(w), "min_h" to OrderImageBox.minGrid(h),
            )
            when (OrderImageBox.problem(box, w, h)) {
                null -> return null
                "format" -> Feedback.format("order.image_invalid.format", *vars)
                "out_of_grid" -> Feedback.format("order.image_invalid.out_of_grid", *vars)
                "reversed" -> Feedback.format("order.image_invalid.reversed", *vars)
                else -> Feedback.format("order.image_invalid.too_small", *vars)
            }
        }
        return Feedback.format("order.image_invalid", "reason" to reason)
    }

    /** 缺图或框错拦截时,把本任务留着的候选截图(最新结果页 + 请求的屏 + 更早间隔开的详情/确认页,最多 3 张)一并附给能看图的模型。 */
    private fun failWithRecalls(ctx: ToolContext, error: String, message: String, requestedId: Int? = null): ToolExecution {
        val picked = pickRecallImages(ctx, requestedId)
        val content = buildJsonObject {
            put("ok", false)
            put("error", error)
            put("message", message)
            put("recoverable", true)
            if (picked.isNotEmpty()) {
                put("attachedScreenshots", JsonArray(picked.map { r ->
                    buildJsonObject {
                        put("id", r.id)
                        put("step", r.step)
                        r.app?.let { put("app", it) }
                    }
                }))
            }
        }
        return ToolExecution(content, images = picked.mapNotNull { it.png }, imageIds = picked.map { it.id })
    }

    internal fun pickRecallImages(ctx: ToolContext, requestedId: Int? = null): List<Recall> {
        if (!ctx.config.visionEnabled) return emptyList()
        val withImage = ctx.shots.recalls.filter { it.png != null }
        if (withImage.isEmpty()) return emptyList()
        val picked = LinkedHashMap<Int, Recall>()
        val latest = withImage.last()
        picked[latest.id] = latest
        if (requestedId != null) {
            withImage.lastOrNull { it.id == requestedId }?.let { picked[it.id] = it }
        }
        val need = 3 - picked.size
        if (need > 0) {
            val currentApp = ctx[INTERFACES]?.let { runCatching { ctx.lastSnapshot?.packageName }.getOrNull() } ?: latest.app
            val rest = withImage.filter { it.id !in picked }
            val sameApp = if (currentApp != null) rest.filter { it.app == currentApp } else emptyList()
            val pool = sameApp.ifEmpty { rest }
            when {
                pool.size <= need -> pool.forEach { picked[it.id] = it }
                need == 1 -> picked[pool[pool.size / 2].id] = pool[pool.size / 2]
                else -> {
                    picked[pool.first().id] = pool.first()
                    picked[pool[pool.size / 2].id] = pool[pool.size / 2]
                }
            }
        }
        return picked.values.sortedBy { it.id }
    }

    /**
     * 裁商品小图(规则见 [OrderThumb]):模型的框吸附到页面上的真实图片;订单详情页商品图优先,其次商品页主图;
     * 模型挑了规格面板、促销页时不用它那张;读不出图片位置时照模型的框裁,框越界或裁出来大半是空白时不出图。
     */
    private fun cropImage(ctx: ToolContext, port: RideCardPort, shotId: Int?, box: List<Int>?): Pair<String?, String?> {
        val ops = ctx.config.imageOps ?: return null to (if (shotId == null || box == null) null else "no_image_tools")
        val recalls = ctx.shots.recalls.toList()
        val requested = shotId?.let { id -> recalls.lastOrNull { it.id == id && it.png != null } }
        if (shotId != null && box != null && requested == null) {
            // 指定的截图没留着:还能自己认出订单页/商品页的图就用,否则照旧说明原因
            return OrderThumb.choose(recalls, null, null, null, ops).pick?.let { save(ops, port, it) } ?: (null to "screenshot_not_kept")
        }
        // 模型的框:越界(多半传了像素)的不直接用,只用来吸附;能裁出的框才算数
        val inGrid = box != null && box.size == 4 && box.all { it in 0..999 }
        val modelBox = if (requested == null || box == null) null else runCatching {
            val (w, h) = ops.size(requested.png!!)
            if (inGrid) OrderImageBox.normalized(box, w, h) else null
        }.getOrNull()
        val rawBox = box?.takeIf { it.size == 4 }?.map { it.coerceIn(0, 999) }?.toIntArray()
        val choice = when {
            modelBox != null -> OrderThumb.choose(recalls, requested, modelBox, requested!!.app, ops)
            // 越界的框还能吸附到真实图片时用那张图;吸附不上就当没给框
            requested != null && rawBox != null && OrderThumb.snap(rawBox, requested.images) != null ->
                OrderThumb.choose(recalls, requested, rawBox, requested.app, ops).let { c ->
                    if (c.pick != null && !c.pick.snapped) OrderThumb.Choice(null, false) else c
                }
            else -> OrderThumb.choose(recalls, requested, null, requested?.app, ops)
        }
        val pick = choice.pick ?: return null to when {
            choice.rejected -> OrderThumb.NOTE_PAGE_REJECTED
            shotId == null || box == null -> null
            else -> "image_box_invalid"
        }
        return save(ops, port, pick)
    }

    private fun save(ops: ai.xianhuang.agent.core.vision.ImageOps, port: RideCardPort, pick: OrderThumb.Pick): Pair<String?, String?> {
        val png = pick.recall.png ?: return null to "screenshot_not_kept"
        val crop = runCatching {
            val (w, h) = ops.size(png)
            OrderImageBox.normalized(pick.box.toList(), w, h)?.let { ops.crop(png, it) }
        }.getOrNull() ?: return null to "image_box_invalid"
        if (!pick.snapped && OrderThumb.mostlyBlank(ops, crop)) return null to OrderThumb.NOTE_BLANK
        return (runCatching { port.saveMap(crop) }.getOrNull() ?: return null to "image_not_saved") to null
    }
}
