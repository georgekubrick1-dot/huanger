package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.account.cardui.CardOutcome
import ai.xianhuang.agent.account.cardui.CardPage
import ai.xianhuang.agent.account.cardui.CardQuery
import ai.xianhuang.agent.account.cardui.CardReportReason
import ai.xianhuang.agent.account.cardui.CardSort
import ai.xianhuang.agent.account.cardui.CardStats
import ai.xianhuang.agent.account.cardui.CardUse
import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.account.LikeState
import ai.xianhuang.agent.account.cardui.MyCardsPage
import ai.xianhuang.agent.account.cardui.ReportView
import ai.xianhuang.agent.account.cardui.RouteCard
import ai.xianhuang.agent.account.RoutebookClient
import ai.xianhuang.agent.account.cardui.SceneList
import ai.xianhuang.agent.ui.StuckShareGate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 假的卡片接口:记下每次查询,按给定的页返回。 */
class FakeCardBackend : CardBackend {
    val queries = mutableListOf<Pair<CardQuery, String?>>()
    var pages: (CardQuery, String?) -> CardPage = { _, _ -> CardPage(listOf(card("c1"), card("c2")), "n1") }
    var detailOf: (String) -> RouteCard = { card(it).copy(steps = emptyList()) }
    var reportCreated = true
    var likes = mutableListOf<Pair<String, Boolean>>()
    var mine = MyCardsPage()
    var used = CardPage()
    val shared = mutableListOf<String>()

    override suspend fun cards(query: CardQuery, cursor: String?): CardPage { queries += query to cursor; return pages(query, cursor) }
    override suspend fun detail(shareId: String) = detailOf(shareId)
    override suspend fun like(shareId: String, on: Boolean): LikeState { likes += shareId to on; return LikeState(if (on) 8 else 6, on) }
    override suspend fun use(shareId: String) = CardUse("u1", card(shareId))
    override suspend fun report(shareId: String, reason: CardReportReason, description: String?) = ReportView("r1", "PENDING", reportCreated)
    var sceneList: () -> SceneList = { SceneList() }
    var sceneCalls = 0
    override suspend fun scenes(): SceneList { sceneCalls++; return sceneList() }
    override suspend fun mine() = mine
    override suspend fun used() = used
    override suspend fun shareMine(shareId: String) { shared += shareId }
    override suspend fun withdraw(shareId: String) = 1

    companion object {
        fun card(id: String, outcome: String = CardOutcome.ACHIEVED) =
            RouteCard(shareId = id, title = "卡片 $id", outcome = outcome, stats = CardStats(uses = 3, likes = 7),
                chain = listOf(ai.xianhuang.agent.account.cardui.CardApp("com.ctrip", "携程"), ai.xianhuang.agent.account.cardui.CardApp("me.ele", "饿了么")))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class CardPlazaViewModelTest {
    @Test fun defaultsToAchievedAndRefetchesOnFilters() = runTest(UnconfinedTestDispatcher()) {
        val b = FakeCardBackend()
        val vm = CardPlazaViewModel(backgroundScope, b) { true }
        vm.start()
        assertEquals(CardOutcome.ACHIEVED, b.queries.single().first.outcome)
        val ready = vm.ui.value.items as Load.Ready
        assertEquals(listOf("c1", "c2"), ready.data.map { it.shareId })
        assertEquals(mapOf("com.ctrip" to "携程", "me.ele" to "饿了么"), vm.ui.value.apps)
        vm.scene("food_delivery"); vm.apps(listOf("me.ele")); vm.outcome(CardOutcome.FAILED); vm.sort(CardSort.New)
        val last = b.queries.last().first
        assertEquals(CardQuery("food_delivery", listOf("me.ele"), CardOutcome.FAILED, CardSort.New), last)
        // 同样的筛选不重取
        val n = b.queries.size
        vm.sort(CardSort.New)
        assertEquals(n, b.queries.size)
    }

    @Test fun signedOutShowsSignIn() = runTest(UnconfinedTestDispatcher()) {
        val b = FakeCardBackend()
        val vm = CardPlazaViewModel(backgroundScope, b) { false }
        vm.start()
        assertTrue((vm.ui.value.items as Load.Error).signedOut)
        assertTrue(b.queries.isEmpty())
    }

    @Test fun moreAppendsWithoutDuplicates() = runTest(UnconfinedTestDispatcher()) {
        val b = FakeCardBackend()
        b.pages = { _, c -> if (c == null) CardPage(listOf(FakeCardBackend.card("c1")), "n1") else CardPage(listOf(FakeCardBackend.card("c1"), FakeCardBackend.card("c3")), null) }
        val vm = CardPlazaViewModel(backgroundScope, b) { true }
        vm.start(); vm.more()
        assertEquals(listOf("c1", "c3"), (vm.ui.value.items as Load.Ready).data.map { it.shareId })
        assertNull(vm.ui.value.next)
    }

    @Test fun detailGoneShowsErrorAndLikeIsOptimistic() = runTest(UnconfinedTestDispatcher()) {
        val b = FakeCardBackend()
        val vm = CardPlazaViewModel(backgroundScope, b) { true }
        vm.start()
        vm.open(FakeCardBackend.card("c1"))
        vm.toggleLike()
        val d = (vm.ui.value.detail as Load.Ready).data
        assertTrue(d.likedByMe); assertEquals(8, d.stats.likes)
        assertEquals(listOf("c1" to true), b.likes)
        assertEquals(8, (vm.ui.value.items as Load.Ready).data.first { it.shareId == "c1" }.stats.likes)
        b.detailOf = { throw HuangerError(410, "gone") }
        vm.open(FakeCardBackend.card("c2"))
        assertTrue(vm.ui.value.detail is Load.Error)
        vm.closeDetail()
        assertNull(vm.ui.value.detail)
    }

    @Test fun reportNotices() = runTest(UnconfinedTestDispatcher()) {
        val b = FakeCardBackend()
        val vm = CardPlazaViewModel(backgroundScope, b) { true }
        val got = mutableListOf<CardPlazaViewModel.Notice>()
        backgroundScope.launch { vm.notices.collect { got += it } }
        vm.report(FakeCardBackend.card("c1"), CardReportReason.Spam, null)
        b.reportCreated = false
        vm.report(FakeCardBackend.card("c1"), CardReportReason.Spam, null)
        assertEquals(listOf(CardPlazaViewModel.Notice.Reported, CardPlazaViewModel.Notice.AlreadyReported), got)
    }

    @Test fun myCardsLoadsSharedAndUsed() = runTest(UnconfinedTestDispatcher()) {
        val b = FakeCardBackend()
        b.mine = MyCardsPage(items = listOf(FakeCardBackend.card("m1").copy(status = "pending"), FakeCardBackend.card("m2", CardOutcome.FAILED).copy(status = "shared")))
        b.used = CardPage(listOf(FakeCardBackend.card("u1").copy(lastResult = "pay_stop"), FakeCardBackend.card("u2").copy(state = "removed")))
        val vm = MyCardsViewModel(backgroundScope, b) { true }
        vm.load()
        val mine = (vm.ui.value.shared as Load.Ready).data.items
        assertTrue(MyCardsViewModel.pending(mine[0])); assertFalse(MyCardsViewModel.pending(mine[1]))
        val used = (vm.ui.value.used as Load.Ready).data
        assertTrue(MyCardsViewModel.usedOk(used[0]))
        assertFalse(used[1].usable)
        vm.share(mine[0])
        assertEquals(listOf("m1"), b.shared)
    }
}

class RoutebookCardsTest {
    @Test fun queryParamsDefaultAchievedAndCapApps() {
        assertEquals("outcome=achieved&sort=hot", CardQuery().params(null))
        val q = CardQuery("food_delivery", (1..7).map { "a.b$it" }, CardOutcome.ALL, CardSort.Likes, " 外卖 ")
        val p = q.params("c 1")
        assertTrue(p, p.startsWith("scene=food_delivery&app=a.b1%2Ca.b2%2Ca.b3%2Ca.b4%2Ca.b5&outcome=all&sort=likes&q="))
        assertTrue(p, p.endsWith("&cursor=c%201"))
        assertFalse(p, p.contains("a.b6"))
    }

    /** 契约 §1.1 的卡片:未知键忽略、全部可选;卡片里只有 money 标记,没有付款保护字段(决定 13)。 */
    @Test fun parsesContractCard() {
        val json = """{"shareId":"rs_1","origin":"official","outcome":"failed","title":"查高铁再点外卖","scene":"food_delivery",
            "trigger":{"kind":"relative","label":"发车前 1 小时","anchor":"s1.departAt"},
            "steps":[{"n":1,"app":{"package":"com.ctrip","name":"携程"},"goal":"查车次","outputs":[{"key":"departAt","type":"time"}]},
                     {"n":2,"app":{"package":"me.ele","name":"饿了么"},"goal":"下单","inputs":["s1.departAt","s1.seat"],"money":"pay_entry","result":"failed"}],
            "asks":[{"key":"addr","label":"送到哪","source":"context"},{"key":"taste","label":"口味"}],
            "money":"pay_entry","failure":{"stuckStep":2,"stuckReason":"page_changed","stuckApp":"me.ele"},
            "stats":{"uses":12,"okRate":0.83,"likes":4},"author":{"nick":"测**","level":4},"futureField":{"x":1}}"""
        val c = RoutebookClient.json.decodeFromString(RouteCard.serializer(), json)
        assertTrue(c.official); assertFalse(c.achieved); assertFalse(c.usable)
        assertEquals(listOf("携程", "饿了么"), c.apps.map { it.name })
        assertEquals(2, c.stuckStep); assertEquals("饿了么", c.stuckAppName)
        assertTrue(c.hasMoney)
        assertEquals(listOf(1), c.steps[1].usesSteps)
        assertEquals(83, ai.xianhuang.agent.ui.RouteCardCopy.okPercent(c))
        assertEquals(listOf("口味"), ai.xianhuang.agent.ui.RouteCardCopy.asked(c.asks))
        assertEquals(listOf("送到哪"), ai.xianhuang.agent.ui.RouteCardCopy.fromPhone(c.asks))
        assertEquals("1", ai.xianhuang.agent.ui.RouteCardCopy.usesText(c.steps[1]))
        assertEquals("外卖", ai.xianhuang.agent.ui.RouteCardCopy.sceneName("food_delivery", null))
        assertEquals("携", ai.xianhuang.agent.ui.RouteCardCopy.glyph(" 携程"))
        val names = RouteCard::class.java.declaredFields.map { it.name.lowercase() }
        assertTrue(names.none { "protect" in it || "payswitch" in it })
    }

    /** 方案 §3.1 / 决定 6:没办成、走过至少 3 步、不是用户自己停的,才给「分享这次卡住的情况」。 */
    @Test fun stuckShareGate() {
        assertTrue(StuckShareGate.show(false, 3, "page_changed"))
        assertTrue(StuckShareGate.show(false, 5, null))
        assertFalse(StuckShareGate.show(false, 2, "page_changed"))
        assertFalse(StuckShareGate.show(false, 9, "user_cancel"))
        assertFalse(StuckShareGate.show(true, 9, null))
    }

    /** 契约 I-4:清零的三条线庆祝记录按规则版本分开,老记录(ROUTE_PIONEER:3)不挡新规则下的 L3。 */
    @Test fun celebrationKeysCarryRuleVersion() {
        val k = { c: String?, l: Int -> ai.xianhuang.agent.ui.biz.Celebrations.key(ai.xianhuang.agent.ui.biz.UpgradeItem(c, "x", l)) }
        assertEquals("r2:ROUTE_PIONEER:3", k("ROUTE_PIONEER", 3))
        assertEquals("r2:ROUTE_FIXER:1", k("ROUTE_FIXER", 1))
        assertEquals("r2:TOTAL:2", k(null, 2))
        assertEquals("DINING_RADAR:2", k("DINING_RADAR", 2))
    }
}

/** 场景条(0.7.2.x):广场固定显示全部场景、选到空场景给空状态;我的路书按卡片自己的场景本机筛。 */
@OptIn(ExperimentalCoroutinesApi::class)
class CardSceneFilterTest {
    private val list = ai.xianhuang.agent.account.cardui.SceneList(1, listOf(ai.xianhuang.agent.account.cardui.SceneGroup("travel", "出行", listOf(
        ai.xianhuang.agent.account.cardui.SceneItem("ride_hailing", "打车", 2), ai.xianhuang.agent.account.cardui.SceneItem("train", "火车高铁", 0)))))

    @Test fun plazaEmptySceneShowsEmptyStateAndRefreshKeepsScene() = runTest(UnconfinedTestDispatcher()) {
        val b = FakeCardBackend()
        b.sceneList = { list }
        b.pages = { q, _ -> if (q.scene == "train") CardPage() else CardPage(listOf(FakeCardBackend.card("c1"))) }
        val vm = CardPlazaViewModel(backgroundScope, b) { true }
        vm.start()
        assertEquals(listOf("ride_hailing", "train"), ai.xianhuang.agent.ui.RouteCardCopy.sceneChips(vm.ui.value.scenes)?.map { it.code })
        assertFalse(vm.ui.value.sceneEmpty)
        vm.scene("train")
        assertTrue(vm.ui.value.sceneEmpty)
        // 下拉刷新:还是这个场景,清单不重取
        vm.refresh()
        assertEquals("train", b.queries.last().first.scene)
        assertEquals("train", vm.ui.value.query.scene)
        assertEquals(1, b.sceneCalls)
        // 「全部」里一张也没有不算「这类」空
        b.pages = { _, _ -> CardPage() }
        vm.scene(null)
        assertFalse(vm.ui.value.sceneEmpty)
    }

    @Test fun plazaHidesBarWhenListFailsAndRetriesOnRefresh() = runTest(UnconfinedTestDispatcher()) {
        val b = FakeCardBackend()
        b.sceneList = { throw java.io.IOException("offline") }
        val vm = CardPlazaViewModel(backgroundScope, b) { true }
        vm.start()
        assertNull(vm.ui.value.scenes)
        assertNull(ai.xianhuang.agent.ui.RouteCardCopy.sceneChips(vm.ui.value.scenes))
        b.sceneList = { list }
        vm.refresh()
        assertEquals(list, vm.ui.value.scenes)
    }

    @Test fun plazaSignedOutNeverAsksForScenes() = runTest(UnconfinedTestDispatcher()) {
        val b = FakeCardBackend()
        b.sceneList = { list }
        val vm = CardPlazaViewModel(backgroundScope, b) { false }
        vm.start(); vm.refresh()
        assertEquals(0, b.sceneCalls)
        assertNull(vm.ui.value.scenes)
    }

    @Test fun myCardsFilterBySceneFieldNotTitle() {
        val cards = listOf(
            FakeCardBackend.card("a").copy(title = "打车回家", scene = "food_delivery"),
            FakeCardBackend.card("b").copy(title = "点外卖", scene = "ride_hailing"),
            FakeCardBackend.card("c").copy(title = "查车次", scene = "other", scenes2 = listOf("ride_hailing")),
            FakeCardBackend.card("d").copy(title = "打车", scene = ""),
        )
        assertEquals(listOf("a", "b", "c", "d"), MyCardsViewModel.inScene(cards, null).map { it.shareId })
        assertEquals(listOf("b", "c"), MyCardsViewModel.inScene(cards, "ride_hailing").map { it.shareId })
        assertEquals(listOf("a"), MyCardsViewModel.inScene(cards, "food_delivery").map { it.shareId })
        assertEquals(emptyList<String>(), MyCardsViewModel.inScene(cards, "train").map { it.shareId })
    }

    /** 一组有卡一组空:不画整页空状态,空的那组单独标;两组都空才整页一句;没选场景时不算。 */
    @Test fun mineSceneEmptyIsPerGroup() {
        val shared = MyCardsPage(items = listOf(FakeCardBackend.card("m1").copy(title = "美团一键查订单", scene = "other")))
        val used = listOf(FakeCardBackend.card("u1").copy(scene = "train"))
        val ui = MyCardsUi(Load.Ready(shared), Load.Ready(used), scene = "other")
        val v = MyCardsViewModel.sceneView(ui)
        assertFalse(v.allEmpty)
        assertEquals(listOf("m1"), v.shared?.map { it.shareId })
        assertEquals(emptyList<String>(), v.used?.map { it.shareId })
        val onlyUsed = MyCardsViewModel.sceneView(ui.copy(scene = "train"))
        assertFalse(onlyUsed.allEmpty)
        assertEquals(emptyList<String>(), onlyUsed.shared?.map { it.shareId })
        assertTrue(MyCardsViewModel.sceneView(ui.copy(scene = "food_delivery")).allEmpty)
        // 「全部」、或有一组还在读:不画整页空状态
        assertFalse(MyCardsViewModel.sceneView(MyCardsUi(Load.Ready(MyCardsPage()), Load.Ready(emptyList()))).allEmpty)
        assertFalse(MyCardsViewModel.sceneView(MyCardsUi(Load.Ready(MyCardsPage()), Load.Loading, scene = "train")).allEmpty)
    }

    @Test fun myCardsSceneSurvivesReload() = runTest(UnconfinedTestDispatcher()) {
        val b = FakeCardBackend()
        b.mine = MyCardsPage(items = listOf(FakeCardBackend.card("m1").copy(scene = "train")))
        val vm = MyCardsViewModel(backgroundScope, b) { true }
        vm.load()
        vm.scene("train")
        vm.load()
        assertEquals("train", vm.ui.value.scene)
        assertEquals(listOf("m1"), MyCardsViewModel.inScene((vm.ui.value.shared as Load.Ready).data.items, vm.ui.value.scene).map { it.shareId })
        vm.scene(null)
        assertNull(vm.ui.value.scene)
    }
}
