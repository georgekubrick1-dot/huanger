package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.biz.BizCardRules
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** 第二轮:对话卡片规则、路线详情(草稿、地图)、我的行程草稿态。 */
@OptIn(ExperimentalCoroutinesApi::class)
class RouteRound2Test {
    private fun place(type: String, id: String) = CardItem(type, id, id, target = BizPage.Shop(id))
    private fun route(id: String) = CardItem("route", id, "线$id", target = BizPage.Route(id))

    private fun batch(index: Int, vararg cards: CardItem, at: Long = index.toLong()) = CardBatchItem(index, at, BizCardRules.SHOW_TOOL, cards.toList())

    /** 出哪些、什么顺序由模型定:界面不再只留路线卡、不再把可点开的排前、不再截到 6 张。 */
    @Test fun forTurnKeepsTheModelsChoice() {
        val many = List(8) { place("scenic", "c$it") }
        val shown = CardRules.forTurn(listOf(batch(0, place("shop", "b"), route("r1"), place("scenic", "a").copy(target = null)), batch(1, *many.toTypedArray())))
        assertEquals(listOf(listOf("b", "r1", "a"), many.map { it.entityId }), shown.map { b -> b.cards.map { it.entityId } })
    }

    /** 后面一批重复了前面显示过的实体去掉它;整批重复就不显示。序号和时刻不变(列表键、排序靠它们)。 */
    @Test fun laterBatchesDropRepeatsAndEmptyBatchesVanish() {
        val shown = CardRules.forTurn(listOf(
            batch(0, place("shop", "a"), place("shop", "b")),
            batch(1, place("shop", "a"), at = 5),
            batch(2, place("shop", "b"), place("scenic", "b"), place("shop", "b"), at = 9),
        ))
        assertEquals(listOf(0, 2), shown.map { it.index })
        assertEquals(9L, shown[1].at)
        // 类型不同就是不同实体;一批里自己重复的也只留一张
        assertEquals(listOf("scenic:b"), shown[1].cards.map { "${it.entityType}:${it.entityId}" })
    }

    /** 旧对话里自动发的批次有会员、消息等点不开的卡:套白名单滤掉,滤空的整批不显示。 */
    @Test fun oldBatchesKeepOnlyWhitelistedTypes() {
        val old = listOf(
            CardBatchItem(0, 1, "biz_membership", listOf(CardItem("membership_total", "m", "总等级"), CardItem("certification", "c", "认证"))),
            CardBatchItem(1, 2, "biz_messages", listOf(CardItem("message", "x", "我"), CardItem("notification", "n", "通知"))),
            CardBatchItem(2, 3, "biz_shop_search", listOf(CardItem("shop", "s", "店"), CardItem("deal", "d", "团"), CardItem("hotel", "h", "酒店"),
                CardItem("curation", "q", "精选"), CardItem("route_application", "ra", "报名"), CardItem("scenic", "sc", "景"), route("r"))),
        )
        val shown = CardRules.forTurn(old)
        assertEquals(listOf(2), shown.map { it.index })
        assertEquals(listOf("shop", "hotel", "curation", "scenic", "route"), shown.single().cards.map { it.entityType })
        assertEquals(BizCardRules.TYPES - BizCardRules.DEAL - BizCardRules.AMAP, shown.single().cards.map { it.entityType }.toSet())
    }

    /** 团购券卡只在模型展示的批次里出现,带我们返回的链接。 */
    @Test fun dealCardsOnlyFromShowCards() {
        val deal = CardItem("deal", "d", "双人餐", external = ExternalLink("https://click.meituan.com/t?p=d", "imeituan://www.meituan.com/x?p=d"),
            extra = mapOf("price" to "98", "originalPrice" to "168", "partySize" to "2", "validity" to "有效期至 12-31"))
        val shown = CardRules.forTurn(listOf(CardBatchItem(0, 1, BizCardRules.SHOW_TOOL, listOf(deal))))
        assertEquals(listOf(deal), shown.single().cards)
        assertEquals("98", DealCopy.price(deal.extra["price"]))
        assertEquals("2人 · 有效期至 12-31", DealCopy.line(deal.extra))
    }

    @Test fun onlySavedDraftRouteCardsOfferPublish() {
        // 新批次:批次工具是 biz_show_cards,查到它的工具在 extra[sourceTool]
        val saved = CardItem("route", "r1", " 周末西湖线 ", tool = BizCardRules.SHOW_TOOL,
            extra = mapOf("status" to "SAVED", BizCardRules.SOURCE_TOOL to CardRules.ROUTE_SAVE))
        // 点了不跳发布页,替用户在对话里请晃儿发布;话里带标题和路线编号
        val ask = "把路线「周末西湖线」发布到闲晃找搭子（路线编号 r1）"
        assertEquals(ask, CardRules.publishRequest(saved))
        assertEquals(ask, CardRules.publishRequest(saved.copy(extra = mapOf("status" to "DRAFT", BizCardRules.SOURCE_TOOL to CardRules.ROUTE_SAVE))))
        // 旧对话:批次工具本身就是 biz_route_save
        assertEquals(ask, CardRules.publishRequest(saved.copy(tool = CardRules.ROUTE_SAVE, extra = mapOf("status" to "SAVED"))))
        // 已发布、已结束的不再给;查到的(别人的)路线不给;展示出来但不是存下的不给;地点卡不给
        assertEquals(null, CardRules.publishRequest(saved.copy(extra = saved.extra + ("status" to "PUBLISHED"))))
        assertEquals(null, CardRules.publishRequest(saved.copy(extra = saved.extra + ("status" to "FINISHED"))))
        assertEquals(null, CardRules.publishRequest(saved.copy(extra = mapOf("status" to "SAVED", BizCardRules.SOURCE_TOOL to "biz_route_search"))))
        assertEquals(null, CardRules.publishRequest(saved.copy(extra = mapOf("status" to "SAVED"))))
        assertEquals(null, CardRules.publishRequest(saved.copy(tool = "biz_route_search", extra = mapOf("status" to "SAVED"))))
        assertEquals(null, CardRules.publishRequest(place("shop", "a").copy(extra = mapOf(BizCardRules.SOURCE_TOOL to CardRules.ROUTE_SAVE))))
        assertEquals("发布到闲晃找搭子", CardRules.PUBLISH)
    }

    @Test fun routeCardLine() {
        assertEquals("武汉 · 2026-11-08 · 5 个地点", BizCopy.routeCardLine("武汉", "2026-11-08", 5))
        assertEquals("武汉 · 未定日期", BizCopy.routeCardLine("武汉", null, 0))
        assertEquals("草稿", BizCopy.routeStatus("SAVED"))
        assertEquals("招募中", BizCopy.routeStatus("PUBLISHED", "OPEN"))
        assertEquals("已发布", BizCopy.routeStatus("PUBLISHED"))
        assertEquals("已结束", BizCopy.routeStatus("FINISHED"))
    }

    @Test fun metricsFormatting() {
        assertEquals("待确认", BizCopy.duration(null))
        assertEquals("约45分钟", BizCopy.duration(45))
        assertEquals("约2.5小时", BizCopy.duration(150))
        assertEquals("约3小时", BizCopy.duration(180))
        assertEquals("直线约3.2公里", BizCopy.routeDistance(3.2))
        assertEquals("待确认", BizCopy.routeDistance(null))
        val now = Instant.parse("2026-11-06T02:00:00Z") // 上海 10:00
        assertEquals("今日 14:30", BizCopy.meetingTime("2026-11-06T06:30:00Z", now))
        assertEquals("明日 09:00", BizCopy.meetingTime("2026-11-07T01:00:00Z", now))
        assertEquals("11月9日 09:00", BizCopy.meetingTime("2026-11-09T01:00:00Z", now))
        assertEquals("待确认", BizCopy.meetingTime(null, now))
        assertEquals("步行 约12分钟", BizCopy.leg("walk", 12))
        assertEquals("驾车", BizCopy.leg("drive", null))
        assertNull(BizCopy.leg(null, 0))
        assertEquals("3小时前发布", BizCopy.publishedAgo("2026-11-05T23:00:00Z", now))
    }

    @Test fun coverFallsBackToFirstNodeImage() {
        val r = RouteItem("r", "t", nodes = listOf(RouteNodeItem("a"), RouteNodeItem("b", coverUrl = "https://x/b.jpg")))
        assertEquals("https://x/b.jpg", coverOf(r))
        assertEquals("https://x/c.jpg", coverOf(r.copy(coverUrl = "https://x/c.jpg")))
        assertNull(coverOf(RouteItem("r", "t")))
    }

    @Test fun durationFallsBackToNodes() {
        val r = RouteItem("r", "t", nodes = listOf(
            RouteNodeItem("a", startAt = "2026-11-08T01:00:00Z", durationMin = 60),
            RouteNodeItem("b", startAt = "2026-11-08T03:00:00Z", durationMin = 30),
        ))
        assertEquals(150, durationFromNodes(r))
        assertNull(durationFromNodes(RouteItem("r", "t", nodes = listOf(RouteNodeItem("a")))))
    }

    @Test fun mapSizeStaysInBackendRange() {
        assertEquals(690 to 360, mapSize(0f, 0f))
        assertEquals(1024 to 534, mapSize(1380f, 720f))
        assertEquals(400 to 200, mapSize(400f, 120f))
    }

    @Test fun draftShowsPublishAndDeleteNotApply() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = RouteDetailState(fake, backgroundScope, "r1")
        val draft = RouteInfo(RouteItem("r1", "t", status = "DRAFT", ownerId = "me-id"), RouteViewer(listOf("edit", "publish", "delete"), role = "OWNER"))
        assertTrue(st.isOwnDraft(draft))
        assertEquals(RouteAction.Publish, st.primaryAction(draft))
        assertTrue(st.canDelete(draft))
        assertTrue(requirementItems(draft.route, true).isEmpty())
        // 别人的公开路线照旧报名
        val open = RouteInfo(RouteItem("r1", "t", status = "PUBLISHED", ownerId = "x", maxParticipants = 6), RouteViewer(listOf("apply")))
        assertFalse(st.isOwnDraft(open))
        assertEquals(RouteAction.Apply, st.primaryAction(open))
        assertFalse(st.canDelete(open))
        assertTrue("6人同行" in requirementItems(open.route, false))
    }

    @Test fun deleteDraftLeavesPage() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = RouteDetailState(fake, backgroundScope, "r1")
        st.delete(); advanceUntilIdle()
        assertTrue("delete:r1" in fake.calls)
        assertTrue(st.deleted.value)
        assertEquals("草稿已删除", st.notice.value)
    }

    @Test fun mapImageCachedPerSizeAndRetriesAfterFailure() = runTest(UnconfinedTestDispatcher()) {
        var fail = true
        val fake = FakePages().apply {
            mapImageFn = { _, _, _ -> if (fail) throw BizError(503, "DEPENDENCY_UNAVAILABLE", "x") else byteArrayOf(1, 2) }
            mapFn = { RouteMapInfo(listOf(MapPoint(2, "乙", 30.0, 114.0), MapPoint(1, "甲", 30.1, 114.1)), null, "straight") }
        }
        val map = RouteMapState(fake, backgroundScope, "r1")
        map.loadPoints(); advanceUntilIdle()
        assertEquals(listOf("甲", "乙"), map.points.value!!.map { it.title })
        val img = map.image(690, 360); advanceUntilIdle()
        assertTrue(img.value is Loadable.Failed)
        fail = false
        map.retry(690, 360); advanceUntilIdle()
        assertArrayEquals(byteArrayOf(1, 2), (img.value as Loadable.Ready).value)
        map.image(690, 360); advanceUntilIdle()
        assertEquals(2, fake.calls.count { it == "mapImage:r1:690x360" })
    }

    @Test fun tripsShowDraftBadge() {
        val d = TripItem(RouteItem("r", "t", status = "SAVED"), "OWNER", draft = true)
        assertEquals("草稿", BizCopy.tripBadge(d))
        assertEquals("草稿", BizCopy.tripBadge(TripItem(RouteItem("r", "t", status = "DRAFT"), "OWNER")))
        assertEquals("已加入", BizCopy.tripBadge(TripItem(RouteItem("r", "t", status = "PUBLISHED"), "MEMBER")))
    }
}
