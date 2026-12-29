package ai.xianhuang.agent.core.order

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.AskFirstChoice
import ai.xianhuang.agent.core.action.AskFirstConfirm
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.ride.RideCardPort
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.vision.JvmTestImageOps
import ai.xianhuang.agent.core.visual.Recall
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** order_result_card 与 price_compare_card:注册、成功/未成功 fixture 门禁、裁缩略图、price_table 自动取数、仅本轮已下单时隐藏比价卡按钮。 */
class OrderResultCardToolTest {

    private class Port : RideCardPort {
        val batches = mutableListOf<BizCardBatch>()
        val imgs = mutableListOf<ByteArray>()
        override fun runId() = "turn-order-1"
        override fun saveMap(png: ByteArray): String { imgs += png; return "/imgs/${imgs.size}.png" }
        override fun publish(batch: BizCardBatch) { batches += batch }
    }

    private fun tools(port: RideCardPort?, spec: RunSpec = RunSpec(RunId("r"), "帮我点外卖", "c1")) =
        toolDispatcher(FakeScreen(), conversationId = "c1", imageOps = JvmTestImageOps, runSpec = spec, rideCards = port)

    private suspend fun callOrder(t: ToolDispatcher, json: String) =
        t.execute(Part.ToolCall("x", DeliveryResult.TOOL, json), ActionPass()).content

    private suspend fun callCompare(t: ToolDispatcher, json: String) =
        t.execute(Part.ToolCall("y", PriceCompareResult.TOOL, json), ActionPass()).content

    private fun ToolDispatcher.shot(id: Int) =
        ctx.shots.remember(Recall(id, 1, "com.sankuai.meituan", JvmTestImageOps.encode(1080, 2400) { x, y -> (x + y) % 256 }, ""))

    @Test
    fun `只在提供端口的主任务提供 子任务与只读检查不提供`() {
        val names = tools(Port()).definitions().map { it.name }
        assertTrue(DeliveryResult.TOOL in names && PriceCompareResult.TOOL in names)
        val noPort = tools(null).definitions().map { it.name }
        assertFalse(DeliveryResult.TOOL in noPort || PriceCompareResult.TOOL in noPort)

        val child = RunSpec(RunId("c"), "子任务", "c1", provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended))
        val childNames = toolDispatcher(FakeScreen(), web = ai.xianhuang.agent.core.cap.web.FakeWebPort(), conversationId = "c1", runSpec = child, rideCards = Port()).definitions().map { it.name }
        assertFalse(DeliveryResult.TOOL in childNames || PriceCompareResult.TOOL in childNames)

        val readOnlyNames = tools(Port(), RunSpec(RunId("k"), "检查", "c1", readOnly = true)).definitions().map { it.name }
        assertFalse(DeliveryResult.TOOL in readOnlyNames || PriceCompareResult.TOOL in readOnlyNames)
    }

    @Test
    fun `成功态 fixture 出卡并裁剪商品缩略图 价格原样保留`() = runBlocking {
        val port = Port()
        val t = tools(port)
        t.shot(8)
        val r = callOrder(
            t,
            """{"kind":"food","status":"已帮你下单","merchant":"老乡鸡","distance":"1.8 公里","eta":"约 30 分钟送达",
               "itemTitle":"农家小炒肉套餐 + 鸡汤","itemDetail":"共 2 件 · 已用满减券省 8 元","price":"¥36.8",
               "address":"光谷软件园 C3 栋 6 楼","screenshotId":8,"imageBox":[40,300,240,384]}""",
        )
        assertEquals(JsonPrimitive(true), r["shown"])
        assertEquals(JsonPrimitive(true), r["image"])
        val batch = port.batches.single()
        assertEquals("turn-order-1", batch.runId)
        assertEquals(DeliveryResult.TOOL, batch.tool)
        val card = batch.items.single()
        assertEquals("/imgs/1.png", card.extra[DeliveryResult.K_IMAGE])
        val parsed = DeliveryResult.of(card.entityType, card.extra)!!
        assertEquals("¥36.8", parsed.priceValue)
        assertEquals("老乡鸡 · 距您 1.8 公里", parsed.subLine)
    }

    @Test
    fun `未成功态 fixture 拒绝出卡 批次为空`() = runBlocking {
        val port = Port()
        val t = tools(port)
        val unpaid = callOrder(
            t,
            """{"kind":"shop","status":"待付款","merchant":"京东自营","itemTitle":"iPhone 16","price":"¥4,999"}""",
        )
        assertEquals(JsonPrimitive("order_not_completed"), unpaid["error"])
        val checkout = callOrder(
            t,
            """{"kind":"food","status":"确认订单","merchant":"老乡鸡","itemTitle":"农家小炒肉套餐","price":"¥36.8"}""",
        )
        assertEquals(JsonPrimitive("order_not_completed"), checkout["error"])
        assertTrue(port.batches.isEmpty())
    }

    @Test
    fun `比价结果卡 支持显式传行或从 price_table 自动生成 禁购时仍显示按钮并温和截断催单尾巴`() = runBlocking {
        val port = Port()
        val t = tools(port, RunSpec(RunId("r"), "比比看哪家便宜", "c1"))
        t.ctx.priceTable.put("京东 · 自营", 4999.0, "详情页", "次日达", 1, 1000L)
        t.ctx.priceTable.put("拼多多 · 百亿补贴", 4799.0, "详情页", "百亿补贴", 2, 2000L)
        t.ctx.priceTable.put("淘宝 · 旗舰店", 5099.0, "详情页", "需领店铺券", 3, 3000L)

        val r1 = callCompare(t, """{"product":"iPhone 16 128G 黑色","conclusion":"对比出来拼多多价格更优惠，需要我帮您下单吗？"}""")
        assertEquals(JsonPrimitive(true), r1["shown"])
        assertEquals(JsonPrimitive("拼多多 ¥4799"), r1["best"])
        assertEquals(JsonPrimitive(true), r1["actionsShown"])
        val c1 = PriceCompareResult.of(PriceCompareResult.TYPE, port.batches.last().items.single().extra)!!
        assertEquals(listOf("拼多多", "京东", "淘宝"), c1.rows.map { it.platform })
        assertTrue(c1.showActions)

        // 用户说了「别下单」进入禁购:底部双按钮照样显示,仅温和截断结论里的催单尾巴
        t.ctx.purchaseBan.userSaid("只比价别下单")
        assertTrue(t.ctx.purchaseBan.active)
        val r2 = callCompare(t, """{"product":"iPhone 16 128G 黑色","conclusion":"对比出来拼多多价格更优惠，需要我帮您下单吗？"}""")
        assertEquals(JsonPrimitive(true), r2["actionsShown"])
        val c2 = PriceCompareResult.of(PriceCompareResult.TYPE, port.batches.last().items.single().extra)!!
        assertTrue(c2.showActions)
        assertEquals("对比出来拼多多价格更优惠", c2.conclusion)
        assertNull(c2.rows.firstOrNull { it.platform.isBlank() })
    }

    private fun compareTools(port: Port): ToolDispatcher {
        val t = tools(port, RunSpec(RunId("r"), "帮我在淘宝和闲鱼比比维达抽纸的价格", "c1"))
        t.ctx.priceTable.put("淘宝 · 旗舰店", 29.9, "详情页", "", 1, 1000L)
        t.ctx.priceTable.put("闲鱼 · 个人", 25.0, "详情页", "", 2, 2000L)
        return t
    }

    @Test
    fun `比价结果卡 普通比价显示按钮 且 Schema 不再包含 showActions 强传会被拒绝`() = runBlocking {
        val spec = PriceCompareCardTool.def.spec()
        assertFalse(spec.parametersJsonSchema.contains("showActions"))

        val port = Port()
        val t = compareTools(port)
        val r = callCompare(t, """{"product":"维达抽纸 3 层 100 抽 24 包"}""")
        assertEquals(JsonPrimitive(true), r["actionsShown"])
        val c = PriceCompareResult.of(PriceCompareResult.TYPE, port.batches.last().items.single().extra)!!
        assertTrue(c.showActions)

        // 强传已移除的 showActions 会按未知参数拒绝
        val bad = callCompare(t, """{"product":"维达抽纸 3 层 100 抽 24 包","showActions":false}""")
        assertEquals(JsonPrimitive(false), bad["ok"])
        assertEquals(JsonPrimitive("invalid_arguments"), bad["error"])
        assertEquals(1, port.batches.size)
    }

    @Test
    fun `比价结果卡 用户说只看不买时仍显示按钮 点帮我下单发出的消息可解除禁买`() = runBlocking {
        val port = Port()
        val t = compareTools(port)
        t.ctx.purchaseBan.userSaid("帮我在淘宝和闲鱼比比维达抽纸的价格，只看不买，别下单")
        assertTrue(t.ctx.purchaseBan.active)

        val r = callCompare(t, """{"product":"维达抽纸"}""")
        assertEquals(JsonPrimitive(true), r["actionsShown"])
        val cmp = PriceCompareResult.of(PriceCompareResult.TYPE, port.batches.last().items.single().extra)!!
        assertTrue(cmp.showActions)
        assertEquals("帮我在闲鱼下单 维达抽纸", cmp.orderRequestText)

        // 用户点击「帮我下单」发出的新用户消息经 observeUser 正常解除禁买
        assertFalse(t.ctx.purchaseBan.observeUser(cmp.orderRequestText))
        assertFalse(t.ctx.purchaseBan.active)
    }

    @Test
    fun `比价结果卡 仅本轮触发三个真实下单硬动作之一时隐藏按钮 加购收藏看价不置位`() = runBlocking {
        // 1) 成功发布 order_result_card → 账本记一笔 order 并收起按钮(未完成态被拒不记)。
        //    F3E B4:出卡只是显示,不再置 orderPlacedOrHandedOff(原句:OrderResultCardTool.kt:109 `ctx.orderPlacedOrHandedOff = true`)
        val p1 = Port()
        val t1 = compareTools(p1)
        val unpaid = callOrder(t1, """{"kind":"shop","status":"待付款","merchant":"京东自营","itemTitle":"维达抽纸","price":"¥29.9"}""")
        assertEquals(JsonPrimitive("order_not_completed"), unpaid["error"])
        assertFalse(t1.ctx.orderPlacedOrHandedOff)
        assertFalse("被拒的卡不进账本(反例)", t1.ctx.orderSettled)
        val okOrder = callOrder(t1, """{"kind":"shop","status":"已付款","merchant":"闲鱼","itemTitle":"维达抽纸","price":"¥25"}""")
        assertEquals(JsonPrimitive(true), okOrder["shown"])
        assertFalse("出卡不再置下单标记", t1.ctx.orderPlacedOrHandedOff)
        val order = t1.ctx.effects.all.single()
        assertEquals(ai.xianhuang.agent.core.agent.EffectKind.Order, order.kind)
        assertEquals(ai.xianhuang.agent.core.agent.EffectStatus.Dispatched, order.status)
        assertEquals(ai.xianhuang.agent.core.agent.EffectExpect.Present("已付款", null), order.expect)
        assertTrue(t1.ctx.orderSettled)
        val c1 = callCompare(t1, """{"product":"维达抽纸"}""")
        assertEquals(JsonPrimitive(false), c1["actionsShown"])
        assertFalse(PriceCompareResult.of(PriceCompareResult.TYPE, p1.batches.last().items.single().extra)!!.showActions)

        // 2) hand_to_user(reason=payment) → 置位并收起按钮(login 接管不置位)
        val p2 = Port()
        val t2 = compareTools(p2)
        t2.execute(Part.ToolCall("h1", "hand_to_user", """{"reason":"login","message":"请先登录淘宝"}"""), ActionPass())
        assertFalse(t2.ctx.orderPlacedOrHandedOff)
        t2.execute(Part.ToolCall("h2", "hand_to_user", """{"reason":"payment","message":"请完成付款","item":"维达抽纸","amount":"¥25"}"""), ActionPass())
        assertTrue(t2.ctx.orderPlacedOrHandedOff)
        val c2 = callCompare(t2, """{"product":"维达抽纸"}""")
        assertEquals(JsonPrimitive(false), c2["actionsShown"])
        assertFalse(PriceCompareResult.of(PriceCompareResult.TYPE, p2.batches.last().items.single().extra)!!.showActions)

        // 3) ActionExecutor 点击提交订单成功(purchaseAttempt != null && succeeded) → 置位;而加购物车、收藏、去结算看价均不置位
        var buttons = listOf("加入购物车", "收藏", "去结算", "提交订单")
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ScreenSnapshot("s1", "com.taobao.taobao", listOf(
                UiElement("@e0", "TextView", "维达抽纸 合计 ¥25.00", 500, 100, listOf(0, 50, 999, 150), null, false, false, false),
            ) + buttons.mapIndexed { i, b ->
                UiElement("@e${i + 1}", "Button", b, 500, 250 + i * 120, listOf(0, 200 + i * 120, 999, 300 + i * 120), null, true, false, false)
            }, 1080, 2400)
            override suspend fun peek() = snapshot()
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Ok(changed = true)
        }
        val p3 = Port()
        val utterances = ai.xianhuang.agent.core.memory.UserUtterances().apply { add("帮我加购物车收藏看看结算价再下单维达抽纸") }
        val t3 = toolDispatcher(screen, conversationId = "c1", imageOps = JvmTestImageOps,
            runSpec = RunSpec(RunId("r3"), "帮我下单维达抽纸", "c1"), rideCards = p3, utterances = utterances)
        t3.ctx.priceTable.put("淘宝 · 旗舰店", 29.9, "详情页", "", 1, 1000L)
        t3.ctx.priceTable.put("闲鱼 · 个人", 25.0, "详情页", "", 2, 2000L)
        val recorder = ActionRecorder(object : RunSink { override fun event(e: RunEvent) {} })
        val ex = ActionExecutor(t3, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true,
            askFirstConfirm = AskFirstConfirm { AskFirstChoice.Once })
        t3.execute(Part.ToolCall("obs", "phone_observe", "{}"))
        // 加购物车(@e1)、收藏(@e2)、去结算(@e3) 均成功执行但绝不置位
        for (ref in listOf("@e1", "@e2", "@e3")) {
            val out = ex.run(Part.ToolCall("tap-$ref", "phone_tap", """{"ref":"$ref","snapshotId":"s1"}"""), Origin.Model(1))
            assertTrue("expected Ran for $ref but got $out", out is ActionOutcome.Ran)
            assertFalse("$ref 不应置位 orderPlacedOrHandedOff", t3.ctx.orderPlacedOrHandedOff)
        }
        assertEquals(JsonPrimitive(true), callCompare(t3, """{"product":"维达抽纸"}""")["actionsShown"])

        // 真正点击「提交订单」(@e4) 并成功 → 置位 orderPlacedOrHandedOff,之后比价卡收起按钮
        val submitOut = ex.run(Part.ToolCall("tap-submit", "phone_tap", """{"ref":"@e4","snapshotId":"s1"}"""), Origin.Model(2))
        assertTrue("expected Ran for submit but got $submitOut", submitOut is ActionOutcome.Ran)
        assertTrue(t3.ctx.orderPlacedOrHandedOff)
        val c3 = callCompare(t3, """{"product":"维达抽纸"}""")
        assertEquals(JsonPrimitive(false), c3["actionsShown"])
        assertFalse(PriceCompareResult.of(PriceCompareResult.TYPE, p3.batches.last().items.single().extra)!!.showActions)
    }

    // 第三轮根治:工具与技能说明均已移除废弃的 showActions 传参条目,改为系统自动展示双按钮,且保留比比看自动加购/收藏规则
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test
    fun `比价卡口径 已移除showActions传参说明且保留自动加购规则`() {
        val skill = javaClass.classLoader.getResource("skills/price-compare/SKILL.md")!!.readText()
        val card = javaClass.classLoader.getResource("prompts/tools/price_compare_card.md")!!.readText()
        assertFalse(skill.contains("showActions"))
        assertFalse(card.contains("showActions"))
        assertFalse(skill.contains("只要比价并加购物车/收藏"))
        assertFalse(skill.contains("加购物车/收藏、或已经下过单时传 false"))
        assertTrue(skill.contains("(卡片底部会自动带上「我再想想」「帮我下单」按钮)"))
        assertTrue(card.contains("automatically shows 我再想想 and 帮我下单"))
        // 0727 cmpcard:比比看比完先出比价卡,下一步交给用户,不再自动加购、收藏
        assertFalse(skill.contains("在它的平台点「加入购物车」"))
        assertTrue(skill.contains("比比看:已出比价卡,下一步交给用户"))
    }

    // 第二轮修复:「不要主动提议下单」只管回答文字和 ask_user 选项,不挡比价卡按钮
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test
    fun `比价技能 卡片按钮不算主动提议下单`() {
        val skill = javaClass.classLoader.getResource("skills/price-compare/SKILL.md")!!.readText()
        assertTrue(skill.contains("不算主动提议"))
        assertTrue(skill.contains("用户点了「帮我下单」才去下单"))
        assertFalse(skill.contains("不要主动提议下单:回答结尾"))
    }

    @Test
    fun `类型和内容对不上时提醒一次 再调用照出`() = runBlocking {
        val port = Port()
        val t = tools(port)
        val dealWithRider = """{"kind":"deal","status":"商家已接单","merchant":"淘宝闪购 · 拾惠客24H超市",
            "eta":"预计今天15:43-15:53送达","itemTitle":"雪花啤酒","price":"¥11.9","rider":"骑手正赶往商家"}"""
        val first = callOrder(t, dealWithRider)
        assertEquals(JsonPrimitive("kind_check"), first["error"])
        val msg = (first["message"] as JsonPrimitive).content
        assertTrue(msg, msg.contains("deal") && msg.contains("food") && msg.contains("骑手正赶往商家") && msg.contains("15:43-15:53送达"))
        assertTrue(port.batches.isEmpty())
        // 模型确认后仍填 deal:按它填的出卡,不替它改
        val second = callOrder(t, dealWithRider)
        assertEquals(JsonPrimitive(true), second["shown"])
        assertEquals(JsonPrimitive("deal"), second["kind"])
        assertEquals(1, port.batches.size)
    }

    @Test
    fun `类型和内容一致 没有强信号 平台名都不拦`() = runBlocking {
        val port = Port()
        val t = tools(port)
        val food = callOrder(t, """{"kind":"food","status":"商家已接单","merchant":"淘宝闪购 · 拾惠客24H超市",
            "eta":"约 30 分钟送达","itemTitle":"雪花啤酒","price":"¥11.9","rider":"骑手正赶往商家"}""")
        assertEquals(JsonPrimitive(true), food["shown"])
        // 平台名(美团、淘宝闪购、点评)出现在 merchant 里不影响判断;没有强信号直接出
        val plain = callOrder(t, """{"kind":"shop","merchant":"美团 · 大众点评团购","itemTitle":"雪花啤酒","price":"¥11.9"}""")
        assertEquals(JsonPrimitive(true), plain["shown"])
        assertEquals(2, port.batches.size)
    }

    @Test
    fun `类型自查 只看强信号 只指向一种类型才算矛盾`() {
        fun chk(kind: String, vararg kv: Pair<String, String>) = OrderKindCheck.check(kind, mapOf(*kv)::get)
        assertEquals("food", chk("deal", "rider" to "骑手王师傅配送中")?.like)
        assertEquals("food", chk("shop", "eta" to "预计今天15:43-15:53送达")?.like)
        assertEquals("food", chk("deal", "eta" to "约 30 分钟送达")?.like)
        assertEquals("deal", chk("food", "eta" to "购买后 90 天内有效")?.like)
        assertEquals("deal", chk("shop", "orderTail" to "券码 9088")?.like)
        assertEquals("shop", chk("food", "eta" to "预计明天发货")?.like)
        assertEquals("shop", chk("deal", "itemDetail" to "已发快递 · 物流已揽收")?.like)
        assertNull(chk("food", "rider" to "骑手王师傅配送中", "eta" to "约 30 分钟送达"))
        assertNull(chk("food", "eta" to "预计明天送达"))
        assertNull(chk("food", "merchant" to "美团团购", "itemTitle" to "淘宝闪购"))
        // 同时指向两种类型就不报
        assertNull(chk("travel", "rider" to "骑手配送中", "eta" to "48 小时内发货"))
    }

    @Test
    fun `没带商品图且有留存截图时提醒一次 再调用照出`() = runBlocking {
        val port = Port()
        val t = tools(port)
        t.shot(5)
        val noImg = """{"kind":"food","status":"商家已接单","merchant":"拾惠客24H超市","itemTitle":"雪花啤酒","price":"¥11.9"}"""
        val first = callOrder(t, noImg)
        assertEquals(JsonPrimitive("image_missing"), first["error"])
        assertTrue((first["message"] as JsonPrimitive).content.contains("imageBox"))
        assertTrue(port.batches.isEmpty())
        val second = callOrder(t, noImg)
        assertEquals(JsonPrimitive(true), second["shown"])
        assertEquals(JsonPrimitive(false), second["image"])
        assertEquals(1, port.batches.size)
    }

    @Test
    fun `带了商品图直接出卡 没有留存截图也直接出`() = runBlocking {
        val port = Port()
        val t = tools(port)
        t.shot(6)
        val withImg = callOrder(t, """{"kind":"shop","merchant":"京东自营","itemTitle":"iPhone 16","price":"¥4,999",
            "screenshotId":6,"imageBox":[40,300,240,384]}""")
        assertEquals(JsonPrimitive(true), withImg["shown"])
        assertEquals(JsonPrimitive(true), withImg["image"])

        val port2 = Port()
        val noShots = callOrder(tools(port2), """{"kind":"deal","merchant":"肥肥虾庄","itemTitle":"双人餐","price":"¥272"}""")
        assertEquals(JsonPrimitive(true), noShots["shown"])
        assertEquals(1, port2.batches.size)
        assertEquals("已帮你买好", port2.batches.single().items.single().title)
    }

    @Test
    fun `类型矛盾和没带图同时触发 合并提醒一次 两项都算提醒过`() = runBlocking {
        val port = Port()
        val t = tools(port)
        t.shot(7)
        val json = """{"kind":"deal","merchant":"拾惠客24H超市","itemTitle":"雪花啤酒","price":"¥11.9","rider":"骑手正赶往商家"}"""
        val first = callOrder(t, json)
        assertEquals(JsonPrimitive("kind_check"), first["error"])
        val msg = (first["message"] as JsonPrimitive).content
        assertTrue(msg, msg.contains("looks more like food") && msg.contains("imageBox"))
        assertTrue(t.ctx.orderKindChecked && t.ctx.orderImageChecked)
        assertEquals(JsonPrimitive(true), callOrder(t, json)["shown"])
    }

    @Test
    fun `小图框太窄时提醒重框一次 再调用照出无图`() = runBlocking {
        val port = Port()
        val t = tools(port)
        t.shot(9)
        // 1080 宽的截图上 25 格只有 27px,不到 36px
        val narrow = """{"kind":"shop","status":"已发货","merchant":"京东自营","itemTitle":"iPhone 16","price":"¥4,999",
            "screenshotId":9,"imageBox":[5,240,30,300]}"""
        val first = callOrder(t, narrow)
        assertEquals(JsonPrimitive("image_invalid"), first["error"])
        val msg = (first["message"] as JsonPrimitive).content
        assertTrue(msg, msg.contains("1080x2400") && msg.contains("36 px") && msg.contains("0-999") && msg.contains("not pixels"))
        assertTrue(port.batches.isEmpty())
        assertTrue(t.ctx.orderImageChecked)
        val second = callOrder(t, narrow)
        assertEquals(JsonPrimitive(true), second["shown"])
        assertEquals(JsonPrimitive(false), second["image"])
        assertEquals(JsonPrimitive("image_box_invalid"), second["imageNote"])
        assertEquals(1, port.batches.size)
    }

    @Test
    fun `小图框越界或截图没留着时提醒重框一次 再调用照出`() = runBlocking {
        val port = Port()
        val t = tools(port)
        t.shot(10)
        // 传了像素坐标,超出 0-999,夹回后裁不出来
        val pixels = """{"kind":"food","merchant":"老乡鸡","itemTitle":"小炒肉","price":"¥36.8","screenshotId":10,"imageBox":[1100,600,1300,1200]}"""
        val first = callOrder(t, pixels)
        assertEquals(JsonPrimitive("image_invalid"), first["error"])
        assertTrue((first["message"] as JsonPrimitive).content.contains("outside 0-999"))
        val second = callOrder(t, pixels)
        assertEquals(JsonPrimitive(true), second["shown"])
        assertEquals(JsonPrimitive(false), second["image"])

        val port2 = Port()
        val t2 = tools(port2)
        t2.shot(11)
        val notKept = """{"kind":"food","merchant":"老乡鸡","itemTitle":"小炒肉","price":"¥36.8","screenshotId":99,"imageBox":[40,300,240,384]}"""
        val a = callOrder(t2, notKept)
        assertEquals(JsonPrimitive("image_invalid"), a["error"])
        assertTrue((a["message"] as JsonPrimitive).content.contains("not kept"))
        val b = callOrder(t2, notKept)
        assertEquals(JsonPrimitive(true), b["shown"])
        assertEquals(JsonPrimitive("screenshot_not_kept"), b["imageNote"])
    }

    @Test
    fun `合格小图框直接带图出卡 已提醒过补图的任务不再提醒重框`() = runBlocking {
        val port = Port()
        val t = tools(port)
        t.shot(12)
        val ok = callOrder(t, """{"kind":"food","merchant":"老乡鸡","itemTitle":"小炒肉","price":"¥36.8","screenshotId":12,"imageBox":[40,300,240,384]}""")
        assertEquals(JsonPrimitive(true), ok["shown"])
        assertEquals(JsonPrimitive(true), ok["image"])
        assertFalse(t.ctx.orderImageChecked)

        // 先因没带图被提醒(image_missing),再带一个太窄的框:不再拦,照常出无图卡
        val port2 = Port()
        val t2 = tools(port2)
        t2.shot(13)
        val noImg = callOrder(t2, """{"kind":"food","merchant":"老乡鸡","itemTitle":"小炒肉","price":"¥36.8"}""")
        assertEquals(JsonPrimitive("image_missing"), noImg["error"])
        val narrow = callOrder(t2, """{"kind":"food","merchant":"老乡鸡","itemTitle":"小炒肉","price":"¥36.8","screenshotId":13,"imageBox":[5,240,30,300]}""")
        assertEquals(JsonPrimitive(true), narrow["shown"])
        assertEquals(JsonPrimitive(false), narrow["image"])
        assertEquals(1, port2.batches.size)
    }

    @Test
    fun `小图框检查 纯函数`() {
        assertNull(OrderImageBox.problem(listOf(40, 300, 240, 384), 1080, 2400))
        assertEquals("too_small", OrderImageBox.problem(listOf(5, 240, 30, 300), 720, 1600))
        assertEquals("out_of_grid", OrderImageBox.problem(listOf(1100, 600, 1300, 1200), 1080, 2400))
        assertEquals("reversed", OrderImageBox.problem(listOf(300, 300, 200, 400), 1080, 2400))
        assertEquals("format", OrderImageBox.problem(listOf(1, 2, 3), 1080, 2400))
        assertEquals(50, OrderImageBox.minGrid(720))
        assertEquals(34, OrderImageBox.minGrid(1080))
        // 检查只用于提醒,合格的框 normalized 也能裁
        assertTrue(OrderImageBox.normalized(listOf(40, 300, 240, 384), 1080, 2400) != null)
    }

    @Test
    fun `省流模式下缺图提醒时附带留底截图 二次传详情页 screenshotId 成功裁出有图卡`() = runBlocking {
        val port = Port()
        val t = toolDispatcher(
            FakeScreen(),
            visionEnabled = true,
            adaptiveVision = true,
            conversationId = "c1",
            imageOps = JvmTestImageOps,
            runSpec = RunSpec(RunId("r"), "帮我买蜜雪冰城团购券", "c1"),
            rideCards = port,
        )
        // 模拟 Step 6 团购详情页(id=2,有商品图)与 Step 15 购买成功页(id=5,只有绿勾)均在 recalls 留底
        t.ctx.shots.remember(Recall(2, 6, "com.sankuai.meituan", JvmTestImageOps.encode(1080, 2400) { x, y -> (x * 2 + y) % 256 }, "详情页"))
        t.ctx.shots.remember(Recall(5, 15, "com.sankuai.meituan", JvmTestImageOps.encode(1080, 2400) { x, y -> (x + y * 2) % 256 }, "购买成功"))

        // 第 1 次无图调用 -> 拦回 image_missing,附带 2 张候选截图及 imageIds=[2, 5]
        val exec1 = t.execute(
            Part.ToolCall("c1", DeliveryResult.TOOL, """{"kind":"deal","status":"购买成功","merchant":"蜜雪冰城","eta":"2026/12/04 23:59 到期","itemTitle":"雪王爆款8选1","price":"¥5.5"}"""),
            ActionPass(),
        )
        assertEquals(JsonPrimitive("image_missing"), exec1.content["error"])
        assertEquals(2, exec1.images.size)
        assertEquals(listOf<Int?>(2, 5), exec1.imageIds)
        val attached = (exec1.content["attachedScreenshots"] as kotlinx.serialization.json.JsonArray).map {
            ((it as kotlinx.serialization.json.JsonObject)["id"] as JsonPrimitive).content.toInt()
        }
        assertEquals(listOf(2, 5), attached)
        assertTrue(port.batches.isEmpty())

        // 第 2 次模型看到图后传入详情页 screenshotId=2 与合格框 -> 成功裁出详情页商品缩略图并出有图卡
        val exec2 = t.execute(
            Part.ToolCall("c2", DeliveryResult.TOOL, """{"kind":"deal","status":"购买成功","merchant":"蜜雪冰城","eta":"2026/12/04 23:59 到期","itemTitle":"雪王爆款8选1","price":"¥5.5","screenshotId":2,"imageBox":[40,220,320,500]}"""),
            ActionPass(),
        )
        assertEquals(JsonPrimitive(true), exec2.content["shown"])
        assertEquals(JsonPrimitive(true), exec2.content["image"])
        val card = port.batches.single().items.single()
        assertEquals("已帮你买好", card.title)
        assertEquals("/imgs/1.png", card.extra[DeliveryResult.K_IMAGE])
    }

    @Test
    fun `错框提醒与合并提醒最多挑 3 张截图 关看图时不附图`() = runBlocking {
        val port = Port()
        val t = toolDispatcher(
            FakeScreen(),
            visionEnabled = true,
            adaptiveVision = true,
            conversationId = "c1",
            imageOps = JvmTestImageOps,
            runSpec = RunSpec(RunId("r"), "买东西", "c1"),
            rideCards = port,
        )
        for (id in 1..5) {
            t.ctx.shots.remember(Recall(id, id * 2, "com.sankuai.meituan", JvmTestImageOps.encode(1080, 2400) { x, y -> (x + y + id) % 256 }, "s$id"))
        }
        // 第 1 次传极窄框 -> image_invalid,带最多 3 张截图(含请求的 id=3 与最新 id=5,按升序去重)
        val narrow = t.execute(
            Part.ToolCall("n1", DeliveryResult.TOOL, """{"kind":"shop","status":"已发货","merchant":"京东","itemTitle":"抽纸","price":"¥32.9","screenshotId":3,"imageBox":[5,240,30,300]}"""),
            ActionPass(),
        )
        assertEquals(JsonPrimitive("image_invalid"), narrow.content["error"])
        assertEquals(3, narrow.images.size)
        assertTrue(narrow.imageIds.containsAll(listOf(3, 5)))
        assertEquals(narrow.imageIds.sortedBy { it ?: 0 }, narrow.imageIds)
        // 第 2 次不传图片参数 -> 保底发布无图卡
        val fallback = callOrder(t, """{"kind":"shop","status":"已发货","merchant":"京东","itemTitle":"抽纸","price":"¥32.9"}""")
        assertEquals(JsonPrimitive(true), fallback["shown"])
        assertEquals(JsonPrimitive(false), fallback["image"])

        // visionEnabled=false 时触发 image_missing -> images 为空,安全降级
        val textOnly = tools(Port())
        textOnly.shot(4)
        val noVisionExec = textOnly.execute(
            Part.ToolCall("nv1", DeliveryResult.TOOL, """{"kind":"food","merchant":"老乡鸡","itemTitle":"小炒肉","price":"¥36.8"}"""),
            ActionPass(),
        )
        assertEquals(JsonPrimitive("image_missing"), noVisionExec.content["error"])
        assertTrue(noVisionExec.images.isEmpty())
        assertNull(noVisionExec.content["attachedScreenshots"])
    }

    @Test
    fun `AgentLoop 透传订单结果卡补图提醒的留底截图与各自 screenshotId`() = runBlocking {
        val port = Port()
        val dispatcher = toolDispatcher(
            FakeScreen(),
            visionEnabled = true,
            adaptiveVision = true,
            inlineScreen = true,
            conversationId = "c1",
            imageOps = JvmTestImageOps,
            runSpec = RunSpec(RunId("r"), "帮我买蜜雪冰城团购券", "c1"),
            rideCards = port,
        )
        dispatcher.ctx.shots.remember(Recall(2, 6, "com.sankuai.meituan", JvmTestImageOps.encode(1080, 2400) { x, y -> (x + y) % 256 }, "详情页"))
        dispatcher.ctx.shots.remember(Recall(5, 15, "com.sankuai.meituan", JvmTestImageOps.encode(1080, 2400) { x, y -> (x * 3 + y) % 256 }, "购买成功"))

        val firstCall = Part.ToolCall("oc1", DeliveryResult.TOOL, """{"kind":"deal","status":"购买成功","merchant":"蜜雪冰城","itemTitle":"雪王爆款8选1","price":"¥5.5"}""")
        val secondCall = Part.ToolCall("oc2", DeliveryResult.TOOL, """{"kind":"deal","status":"购买成功","merchant":"蜜雪冰城","itemTitle":"雪王爆款8选1","price":"¥5.5","screenshotId":2,"imageBox":[40,220,320,500]}""")
        val model = ai.xianhuang.agent.core.agent.FakeModel(
            ai.xianhuang.agent.core.model.ModelReply(listOf(firstCall), ai.xianhuang.agent.core.model.StopReason.ToolUse, null),
            ai.xianhuang.agent.core.model.ModelReply(listOf(secondCall), ai.xianhuang.agent.core.model.StopReason.ToolUse, null),
            ai.xianhuang.agent.core.testing.answerReply("已经帮你买好啦。"),
        )
        ai.xianhuang.agent.core.agent.AgentLoop(model, dispatcher, "BASE").run("帮我买蜜雪冰城团购券")

        // 第 2 轮发给模型的历史中,紧跟 oc1 ToolResult 后面的 User 消息带有 recalled_note 及 screenshotId=[2, 5] 的两张图
        val reqAfterBlock = model.requests[1]
        val toolIdx = reqAfterBlock.indexOfFirst { m -> m.parts.any { it is Part.ToolResult && it.callId == "oc1" } }
        assertTrue(toolIdx >= 0)
        val imgMsg = reqAfterBlock[toolIdx + 1]
        assertEquals(ai.xianhuang.agent.core.model.Role.User, imgMsg.role)
        val imgs = imgMsg.parts.filterIsInstance<Part.Image>()
        assertEquals(listOf<Int?>(2, 5), imgs.map { it.screenshotId })
        assertTrue(imgMsg.parts.filterIsInstance<Part.Text>().any { it.text == ai.xianhuang.agent.core.prompt.Feedback["recalled_note"] })
        assertEquals("/imgs/1.png", port.batches.single().items.single().extra[DeliveryResult.K_IMAGE])
    }

    @Test
    fun `类型说明按订单页内容判断 不再写平台对应类型`() {
        val kindDesc = (OrderResultCardTool.def.props.getValue("kind"))["description"].toString()
        for (p in listOf("美团", "点评", "淘宝", "京东", "拼多多")) assertFalse("kind 参数说明不应出现 $p", kindDesc.contains(p))
        val kindLine = javaClass.classLoader.getResource("prompts/tools/order_result_card.md")!!.readText()
            .lines().single { it.startsWith("- kind:") }
        for (p in listOf("京东", "拼多多", "点评", "淘宝/", "美团/")) assertFalse("工具说明 kind 一条不应按平台分类型: $p", kindLine.contains(p))
        assertTrue(kindLine.contains("order page"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test
    fun `下单类技能不再写死卡片类型`() {
        for (skill in listOf("food-delivery", "grocery", "errand-delivery", "shop-order", "group-deal", "restaurant-booking",
            "hotel-booking", "flight-ticket", "train-ticket", "tickets-attraction", "show-ticket", "car-rental",
            "flight-change", "train-rebook")) {
            val text = javaClass.classLoader.getResource("skills/$skill/SKILL.md")!!.readText()
            assertTrue("$skill 应提到 order_result_card", text.contains(DeliveryResult.TOOL))
            assertFalse("$skill 不应写死 kind=", text.contains("kind=\""))
        }
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test
    fun `技能说明包含结果卡且未改动确认点与支付验证`() {
        for ((skill, toolName) in listOf(
            "food-delivery" to "order_result_card",
            "shop-order" to "order_result_card",
            "group-deal" to "order_result_card",
            "price-compare" to "price_compare_card",
            "hotel-booking" to "order_result_card",
            "flight-ticket" to "order_result_card",
            "train-ticket" to "order_result_card",
            "tickets-attraction" to "order_result_card",
            "show-ticket" to "order_result_card",
            "car-rental" to "order_result_card",
            "flight-change" to "order_result_card",
            "train-rebook" to "order_result_card",
        )) {
            val text = javaClass.classLoader.getResource("skills/$skill/SKILL.md")!!.readText()
            assertTrue("$skill 应提到 $toolName", text.contains(toolName))
            assertTrue("$skill 保留确认点标题", text.contains("## 确认点(停下来问用户)"))
        }
    }
}
