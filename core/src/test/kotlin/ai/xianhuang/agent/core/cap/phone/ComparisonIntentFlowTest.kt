package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.FollowUp
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.child.ChildPhase
import ai.xianhuang.agent.core.child.ChildResult
import ai.xianhuang.agent.core.child.ComparisonIntent
import ai.xianhuang.agent.core.child.ComparisonScreenLimit
import ai.xianhuang.agent.core.child.PhoneComparisonHost
import ai.xianhuang.agent.core.child.PhoneComparisonRequest
import ai.xianhuang.agent.core.child.PhoneComparisonResult
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val JD = "com.jingdong.app.mall"
private const val TB = "com.taobao.taobao"
private const val PDD = "com.xunmeng.pinduoduo"
private const val MT = "com.sankuai.meituan"

/**
 * XH2-013 合入 0.6.16 的三条规则(用户拍板):
 * 1. 子任务和主任务同一套规则和风控(禁购、不可逆拦截都管子任务);
 * 2. 「比比看」比完对选中的那一个加购物车(加不了收藏),只这一个;「找最便宜的下单」走到下单、付款交给用户、不另外加购;
 *    用户说过别下单时「下单」降为「比比看」;
 * 3. 同时开几块副屏按会员额度,超出的如实写 skipped 并告诉用户升级。
 */
class ComparisonIntentFlowTest {
    /** 商品页:标题、价格和几个按钮;包名可换(模拟父任务切到别的 App)。按编号点,记下点了什么。 */
    private class Shop(var pkg: String, private val buttons: List<String>) : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        private fun rows() = listOf("AirPods Pro 2", "¥1499") + buttons
        private fun read() = ScreenSnapshot("s1", pkg, rows().mapIndexed { i, r ->
            UiElement("@e${i + 1}", if (i >= 2) "Button" else "TextView", r, 500, 100 * i + 50, listOf(0, 100 * i, 999, 100 * i + 90), null,
                clickable = i >= 2, editable = false, scrollable = false)
        }, 1080, 2400)
        override suspend fun snapshot() = read()
        override suspend fun peek() = read()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            taps += rows()[ref.removePrefix("@e").toInt() - 1]
            return ActionResult.Ok(changed = true)
        }
        fun ref(name: String) = "@e" + (rows().indexOf(name) + 1)
    }

    private fun said(vararg w: String) = UserUtterances().also { u -> w.forEach { u.add(it) } }

    private fun host(limit: ComparisonScreenLimit = ComparisonScreenLimit(null), seen: MutableList<PhoneComparisonRequest>? = null) = object : PhoneComparisonHost {
        override fun screenLimit() = limit
        override suspend fun compare(parent: RunSpec, requests: List<PhoneComparisonRequest>): List<PhoneComparisonResult> {
            seen?.addAll(requests)
            return requests.mapIndexed { i, r -> PhoneComparisonResult(r.packageName, 10 + i, ChildResult(RunId("c$i"), ChildPhase.Completed, "到手价 ¥${1499 + i * 10}")) }
        }
    }

    private val parent = RunSpec(RunId("parent"), "比价", "conversation")
    private val two = """{"targets":[{"package":"$JD","question":"AirPods Pro 2 到手价"},{"package":"$TB","question":"AirPods Pro 2 到手价"}]}"""

    private fun executor(tools: ToolDispatcher, spec: RunSpec = parent) = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {},
        recorder = ActionRecorder(object : RunSink { override fun event(e: RunEvent) {} }), provenance = spec.provenance, autonomous = true)

    private suspend fun ActionExecutor.tap(screen: Shop, name: String) =
        run(Part.ToolCall("t$name", "phone_tap", """{"ref":"${screen.ref(name)}","snapshotId":"s1"}"""), Origin.Model(1), FollowUp.NONE)

    private suspend fun compare(tools: ToolDispatcher, args: String = two): JsonObject =
        tools.execute(Part.ToolCall("c", "phone_parallel_compare", args)).content

    private fun refusedWith(r: ActionOutcome, code: String, reason: String? = null): Boolean =
        r is ActionOutcome.Refused && r.code == code && (reason == null || r.content["reason"]?.jsonPrimitive?.content == reason)

    @Test fun intentFollowsTheUsersWords() {
        assertEquals(ComparisonIntent.Decided(ComparisonIntent.Compare, false), ComparisonIntent.of(listOf("帮我比比看京东和淘宝哪家便宜"), banned = false))
        assertEquals(ComparisonIntent.Decided(ComparisonIntent.Order, false), ComparisonIntent.of(listOf("找京东和淘宝里最便宜的下单"), banned = false))
        // 用户说过别下单:下单降为比比看
        assertEquals(ComparisonIntent.Decided(ComparisonIntent.Compare, true), ComparisonIntent.of(listOf("找最便宜的下单", "算了先别下单"), banned = true))
    }

    /** 比比看(0727 cmpcard 起):比完先出比价卡,下一步交给用户;用户没说要加购、收藏就不做,nextStep 不再叫模型去加购。 */
    @Test fun compareShowsCardAndDoesNotAddToCartUnasked() = runTest {
        val shop = Shop(JD, listOf("加入购物车", "收藏"))
        val tools = toolDispatcher(shop, runSpec = parent, phoneComparisonHost = host(), utterances = said("帮我比比看京东和淘宝上 AirPods Pro 2 哪家便宜"))
        val out = compare(tools)
        assertEquals("compare", out["intent"]!!.jsonPrimitive.content)
        // F5 B3:不再在结果里给 nextStep 一段话;比比看由程序直接给上比价结果卡,加购、收藏由门禁拦(下面)
        assertNull(out["nextStep"])
        assertFalse(tools.ctx.loadedTools.toString(), "order_result_card" in tools.ctx.loadedTools)
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val ex = executor(tools)
        assertTrue(refusedWith(ex.tap(shop, "加入购物车"), Refusals.NOT_ASKED))
        assertTrue(refusedWith(ex.tap(shop, "收藏"), Refusals.NOT_ASKED))
        assertTrue(shop.taps.isEmpty())
        assertNull(tools.ctx.comparisonPick!!.chosen)
    }

    /** 比比看但用户原话明说了加购:只对选中的那一个加,别的平台不加购也不收藏。 */
    @Test fun compareAddsToCartOnlyWhenAskedAndOnlyThePickedOne() = runTest {
        val shop = Shop(JD, listOf("加入购物车", "收藏"))
        val tools = toolDispatcher(shop, runSpec = parent, phoneComparisonHost = host(), utterances = said("比比看京东和淘宝上 AirPods Pro 2 哪家便宜,便宜的那家加到购物车"))
        compare(tools)
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val ex = executor(tools)
        assertTrue(ex.tap(shop, "加入购物车") is ActionOutcome.Ran)
        shop.pkg = TB
        tools.execute(Part.ToolCall("o2", "phone_observe", "{}"))
        assertTrue(refusedWith(ex.tap(shop, "加入购物车"), Refusals.NOT_ASKED, "not_chosen"))
        assertEquals(listOf("加入购物车"), shop.taps)
    }

    /** 比比看:领券、收藏、拼单都不点(没说)。 */
    @Test fun compareTapsNothingUnasked() = runTest {
        val shop = Shop(PDD, listOf("收藏", "领券", "拼单购买"))
        val tools = toolDispatcher(shop, runSpec = parent, phoneComparisonHost = host(), utterances = said("比比看拼多多和淘宝哪家便宜"))
        compare(tools, """{"targets":[{"package":"$PDD","question":"p"},{"package":"$TB","question":"p"}]}""")
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val ex = executor(tools)
        assertTrue(refusedWith(ex.tap(shop, "收藏"), Refusals.NOT_ASKED))
        assertTrue(refusedWith(ex.tap(shop, "领券"), Refusals.NOT_ASKED))
        assertTrue(shop.taps.isEmpty())
    }

    /** 并行比价 2 个参比 App 中 1 成 1 败:主代理在主屏补查失败的参比 App 后点加入购物车放行;未参比的第 3 个 App 点加入购物车仍拦。 */
    @Test fun partialFailureAllowsMainScreenFallbackCartOnFailedComparedAppAndBlocksThirdApp() = runTest {
        val partialHost = object : PhoneComparisonHost {
            override fun screenLimit() = ComparisonScreenLimit(null)
            override suspend fun compare(parent: RunSpec, requests: List<PhoneComparisonRequest>): List<PhoneComparisonResult> = listOf(
                PhoneComparisonResult(requests[0].packageName, 10, ChildResult(RunId("c0"), ChildPhase.Completed, "到手价 ¥29.9")),
                PhoneComparisonResult.of(requests[1].packageName, 11, RunId("c1"), null), // 淘宝后台子代理超时/失败
            )
        }
        val shop = Shop(PDD, listOf("加入购物车", "收藏"))
        val tools = toolDispatcher(shop, runSpec = parent, phoneComparisonHost = partialHost, utterances = said("给我在闲鱼和淘宝上找一些便宜的维达纸巾，比比价，便宜的加购物车"))
        val out = compare(tools, """{"targets":[{"package":"$JD","question":"维达纸巾 到手价"},{"package":"$TB","question":"维达纸巾 到手价"}]}""")
        assertEquals("compare", out["intent"]!!.jsonPrimitive.content)
        assertEquals(setOf(JD, TB), tools.ctx.comparisonPick!!.compared)
        val ex = executor(tools)

        // 1) 未参比的第 3 个购物 App(拼多多):加购物车被拦且不占用 chosen
        tools.execute(Part.ToolCall("o-pdd", "phone_observe", "{}"))
        assertTrue(refusedWith(ex.tap(shop, "加入购物车"), Refusals.NOT_ASKED, "not_chosen"))
        assertNull(tools.ctx.comparisonPick!!.chosen)

        // 2) 主屏补查刚才子代理失败的参比 App(淘宝),发现淘宝更便宜并点「加入购物车」:放行!
        shop.pkg = TB
        tools.execute(Part.ToolCall("o-tb", "phone_observe", "{}"))
        assertTrue(ex.tap(shop, "加入购物车") is ActionOutcome.Ran)
        assertEquals(TB, tools.ctx.comparisonPick!!.chosen)

        // 3) 选定淘宝后再去京东点加购:因只认选中的那一家,被拦
        shop.pkg = JD
        tools.execute(Part.ToolCall("o-jd", "phone_observe", "{}"))
        assertTrue(refusedWith(ex.tap(shop, "加入购物车"), Refusals.NOT_ASKED, "not_chosen"))
        assertEquals(listOf("加入购物车"), shop.taps)
    }

    /** 下单那一档:不另外加购物车(用户明说了才加)。 */
    @Test fun orderIntentDoesNotAddToCart() = runTest {
        val shop = Shop(JD, listOf("加入购物车", "立即购买"))
        val tools = toolDispatcher(shop, runSpec = parent, phoneComparisonHost = host(), utterances = said("找京东和淘宝里最便宜的 AirPods Pro 2 下单"))
        val out = compare(tools)
        assertEquals("order", out["intent"]!!.jsonPrimitive.content)
        // F5 B3:下单那一档由程序给上订单结果卡,不再给 nextStep 一段话(付款交给用户由 PaymentAuth 门禁兜底)
        assertNull(out["nextStep"])
        if ("order_result_card" in tools.ctx.deferrable) assertTrue(tools.ctx.loadedTools.toString(), "order_result_card" in tools.ctx.loadedTools)
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        assertTrue(refusedWith(executor(tools).tap(shop, "加入购物车"), Refusals.NOT_ASKED, "ordering"))
        assertTrue(shop.taps.isEmpty())
    }

    /** 用户说过别下单:「找最便宜的下单」降为比比看(出卡、不加购),结论里说明;下单那一步照样拦。 */
    @Test fun purchaseBanDemotesOrderToCart() = runTest {
        val shop = Shop(JD, listOf("加入购物车", "立即购买"))
        val tools = toolDispatcher(shop, runSpec = parent, phoneComparisonHost = host(), utterances = said("找最便宜的下单", "算了先别下单"))
        tools.ctx.purchaseBan.userSaid("算了先别下单")
        val out = compare(tools)
        assertEquals("compare", out["intent"]!!.jsonPrimitive.content)
        assertNotNull(out["intentNote"])
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val ex = executor(tools)
        assertTrue(refusedWith(ex.tap(shop, "立即购买"), Refusals.PURCHASE_BANNED))
        // 0727 cmpcard:降为比比看后同样只出卡,不自动加购
        assertTrue(refusedWith(ex.tap(shop, "加入购物车"), Refusals.NOT_ASKED))
        assertTrue(shop.taps.isEmpty())
    }

    /** 父任务在禁购时,子任务拿到同一个禁购;子任务问不到人,下单、付款一律不派发(和主任务同一道不可逆拦截)。 */
    @Test fun childIsBoundByPurchaseBanAndIrreversibleGate() = runTest {
        val seen = mutableListOf<PhoneComparisonRequest>()
        val tools = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host(seen = seen), utterances = said("比比看,别下单"))
        tools.ctx.purchaseBan.userSaid("比比看,别下单")
        compare(tools)
        assertEquals(listOf("比比看,别下单", "比比看,别下单"), seen.map { it.purchaseBan })
        assertEquals(listOf(ComparisonIntent.Compare, ComparisonIntent.Compare), seen.map { it.intent })

        val child = RunSpec(RunId("kid"), seen[0].goal(), "conversation", parent = RunId("parent"),
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), capabilities = setOf("phone"),
            phoneComparison = true, comparisonQuery = "p", comparisonIntent = ComparisonIntent.Compare, userWords = seen[0].userWords, purchaseBan = seen[0].purchaseBan)
        // 禁购:子任务里点「立即购买」被拦(AgentLoop.run(spec) 开局按 RunSpec.purchaseBan 沿用,这里直接装上)
        val shop = Shop(JD, listOf("立即购买", "提交订单"))
        val kidTools = toolDispatcher(shop, runSpec = child, utterances = said(*child.userWords.toTypedArray()))
        kidTools.ctx.purchaseBan.inherit(child.purchaseBan!!)
        kidTools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val ex = executor(kidTools, child)
        assertTrue(refusedWith(ex.tap(shop, "立即购买"), Refusals.PURCHASE_BANNED))
        // 不禁购的子任务:提交订单是要花钱的一步,子任务问不到人,不派发
        val free = Shop(JD, listOf("提交订单"))
        val freeTools = toolDispatcher(free, runSpec = child.copy(purchaseBan = null), utterances = said("找最便宜的下单"))
        freeTools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val gated = ActionExecutor(freeTools, OperationGuards(), ConfirmationGate(), gate = {},
            recorder = ActionRecorder(object : RunSink { override fun event(e: RunEvent) {} }), provenance = child.provenance)
        assertFalse(gated.tap(free, "提交订单") is ActionOutcome.Ran)
        assertTrue(shop.taps.isEmpty() && free.taps.isEmpty())
    }

    /** 子任务开局:用户原话、禁购按父任务转交的算(RunSpec.userWords / purchaseBan)。 */
    @Test fun childLoopTakesParentWordsAndBan() = runTest {
        val child = RunSpec(RunId("kid"), "You are working in one app for the parent comparison.", "conversation", parent = RunId("parent"),
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), capabilities = setOf("phone"),
            phoneComparison = true, comparisonIntent = ComparisonIntent.Compare, userWords = listOf("比比看京东和淘宝"), purchaseBan = "别下单")
        val words = UserUtterances()
        val tools = toolDispatcher(FakeScreen(), runSpec = child, utterances = words)
        val loop = ai.xianhuang.agent.core.agent.AgentLoop(ai.xianhuang.agent.core.agent.FakeModel(ai.xianhuang.agent.core.testing.answerReply("到手价 ¥1499")),
            tools, "BASE", confirmations = null)
        loop.run(child, ai.xianhuang.agent.core.run.RunInbox())
        assertEquals(listOf("比比看京东和淘宝"), words.all)
        assertTrue(tools.ctx.purchaseBan.active)
        assertEquals("别下单", tools.ctx.purchaseBan.source)
    }

    /** 会员副屏额度 2:三家只比前两家,第三家如实写 skipped,并给出升级那句。 */
    @Test fun memberLimitTruncatesAndTellsTheUser() = runTest {
        val seen = mutableListOf<PhoneComparisonRequest>()
        val tools = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host(ComparisonScreenLimit(member = 2), seen), utterances = said("比比看三家"))
        tools.ctx.evidence.appLabels.putAll(mapOf(JD to "京东", TB to "淘宝", PDD to "拼多多"))
        val out = compare(tools, """{"targets":[{"package":"$JD","question":"p"},{"package":"$TB","question":"p"},{"package":"$PDD","question":"p"}]}""")
        assertEquals(listOf(JD, TB), seen.map { it.packageName })
        assertEquals(2, out["limit"]!!.jsonPrimitive.content.toInt())
        assertEquals(listOf(PDD), out["skipped"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("false", out["ok"]!!.jsonPrimitive.content)
        assertEquals("你的会员最多同时开 2 块副屏，这次先比 京东、淘宝，拼多多 接着查；升级会员可以同时比更多。",
            out["upgradeNote"]!!.jsonPrimitive.content)
        assertEquals(out["upgradeNote"], out["limitNote"])
        assertNotNull(out["skippedNote"])
        // 没比的不算比过:不在选中范围里
        assertFalse(tools.ctx.comparisonPick!!.compared.contains(PDD))
        // 设备能力更小时(不是会员额度压的)不提示升级
        val device = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host(ComparisonScreenLimit(member = 3, device = 2)))
        val d = compare(device, """{"targets":[{"package":"$JD","question":"p"},{"package":"$TB","question":"p"},{"package":"$PDD","question":"p"}]}""")
        assertNotNull(d["skipped"])
        assertNull(d["upgradeNote"])
        // 0.6.16 B2:设备上限压的也如实说(不提升级),不再一句不说
        assertTrue(d["limitNote"]!!.jsonPrimitive.content.startsWith("这台手机这次最多同时开 2 块副屏"))
        // 额度够时不截断、不带 skipped
        val plenty = compare(toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host(ComparisonScreenLimit(member = 3))))
        assertNull(plenty["skipped"])
        assertEquals("true", plenty["ok"]!!.jsonPrimitive.content)
    }

    /**
     * 0.6.16 B2(PHW110 畅享额度 3、点了 4 家):屏数上限那句由执行层直接发到正文,不靠模型转述;
     * 会员额度(member 3、device 不限)时是会员那句,带升级。
     */
    @Test fun limitNoteIsPublishedToTheBodyByTheLoop() = runTest {
        val tools = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host(ComparisonScreenLimit(member = 3)), utterances = said("比比看四家"))
        tools.ctx.evidence.appLabels.putAll(mapOf(JD to "京东", TB to "淘宝", PDD to "拼多多", MT to "美团"))
        val call = ai.xianhuang.agent.core.model.Part.ToolCall("c1", "phone_parallel_compare",
            """{"targets":[{"package":"$JD","question":"p"},{"package":"$TB","question":"p"},{"package":"$PDD","question":"p"},{"package":"$MT","question":"p"}]}""")
        val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
        val sink = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e } }
        val loop = ai.xianhuang.agent.core.agent.AgentLoop(ai.xianhuang.agent.core.agent.FakeModel(
            ai.xianhuang.agent.core.model.ModelReply(listOf(call), ai.xianhuang.agent.core.model.StopReason.ToolUse, null),
            ai.xianhuang.agent.core.testing.answerReply("好了")),
            tools, "BASE", confirmations = null, sink = sink)
        loop.run(parent, ai.xianhuang.agent.core.run.RunInbox())
        val body = events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.BodyMessage>().map { it.text }
        assertTrue(body.toString(), body.contains("你的会员最多同时开 3 块副屏，这次先比 京东、淘宝、拼多多，美团 接着查；升级会员可以同时比更多。"))
    }

    /** 会员额度只有 1 块:不开副屏,告诉用户上限和升级。 */
    @Test fun oneScreenMemberGetsTheUpgradeLine() = runTest {
        var called = false
        val h = object : PhoneComparisonHost {
            override fun screenLimit() = ComparisonScreenLimit(member = 1)
            override suspend fun compare(parent: RunSpec, requests: List<PhoneComparisonRequest>) = emptyList<PhoneComparisonResult>().also { called = true }
        }
        val out = compare(toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = h))
        assertFalse(called)
        assertEquals("parallel_limit", out["error"]!!.jsonPrimitive.content)
        assertEquals(listOf(TB), out["skipped"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertTrue(out["upgradeNote"]!!.jsonPrimitive.content.contains("最多同时开 1 块副屏"))
    }

    /** F5 B3:nextStep 删掉后,比完要用的卡由程序按意图给上(本任务提供了才给);反例:另一张卡不给。 */
    @Test fun intentLoadsTheNextCardInsteadOfNextStep() = runTest {
        val cards = mapOf("price_compare_card" to "d", "order_result_card" to "d")
        val cmp = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host(), utterances = said("帮我比比看京东和淘宝哪家便宜"))
        cmp.ctx.deferrable = cards
        assertNull(compare(cmp)["nextStep"])
        assertTrue(cmp.ctx.loadedTools.toString(), "price_compare_card" in cmp.ctx.loadedTools && "order_result_card" !in cmp.ctx.loadedTools)
        val ord = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host(), utterances = said("找京东和淘宝里最便宜的下单"))
        ord.ctx.deferrable = cards
        assertNull(compare(ord)["nextStep"])
        // 比价卡在调多副屏比价时本来就会给上(ToolDispatcher 既有行为),这里只验下单这一档多给了订单卡
        assertTrue(ord.ctx.loadedTools.toString(), "order_result_card" in ord.ctx.loadedTools)
        // 本任务没提供的卡不凭空给
        val none = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host(), utterances = said("帮我比比看京东和淘宝哪家便宜"))
        none.ctx.deferrable = emptyMap()
        compare(none)
        assertTrue(none.ctx.loadedTools.isEmpty())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun promptsCarryTheRules() {
        val tool = java.io.File("src/main/resources/prompts/tools/phone_parallel_compare.md").readText()
        val skill = java.io.File("src/main/resources/skills/price-compare/SKILL.md").readText()
        assertFalse(tool.contains("2-3"))
        listOf("skipped", "upgradeNote", "favorite").forEach { assertTrue(it, tool.contains(it)) }
        // F5 B3:nextStep 字段已删,工具说明不再叫模型照它做
        assertFalse(tool.contains("nextStep"))
        listOf("比价卡", "下一步交给用户", "不加购物车、不收藏", "找最便宜的下单", "支付那一步交给用户", "会员的副屏额度").forEach { assertTrue(it, skill.contains(it)) }
        assertTrue(tool.contains("5 minutes"))
        assertFalse(skill.contains("要不要改成收藏"))
    }
}
