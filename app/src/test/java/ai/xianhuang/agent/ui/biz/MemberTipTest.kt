package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.biz.MembershipPulse
import ai.xianhuang.agent.core.biz.BizJson
import ai.xianhuang.agent.core.biz.BizDestination
import ai.xianhuang.agent.core.biz.Membership
import ai.xianhuang.agent.core.geo.Gcj02
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MemberTipTest {
    private val rule = TipRule(TipKind.Dining, "推荐宝藏店铺", true, 30, 500, 1, 9)
    private val body30 = "好".repeat(30)

    @Test fun detailsJsonOnlyHasFieldsOfThatType() {
        val d = TipDetails(reasonCodes = listOf("A"), perPersonCents = 3850, recommendedDishes = " 热干面 ", categoryCode = "PARK", ticketCents = 0, bestTime = "傍晚")
        assertEquals("""{"reasonCodes":["A"],"perPersonCents":3850,"recommendedDishes":"热干面"}""", TipForms.detailsJson(TipKind.Dining, d).toString())
        assertEquals("""{"categoryCode":"PARK","ticketCents":0}""", TipForms.detailsJson(TipKind.Fun, d).toString())
        assertEquals("""{"bestTime":"傍晚"}""", TipForms.detailsJson(TipKind.Photo, d).toString())
        // 空的选填项不发
        assertEquals("""{}""", TipForms.detailsJson(TipKind.Photo, TipDetails(bestTime = "  ")).toString())
        val back = TipForms.details(BizJson.parseToJsonElement("""{"reasonCodes":["A","B"],"perPersonCents":3850}""").jsonObject)
        assertEquals(listOf("A", "B"), back.reasonCodes); assertEquals(3850, back.perPersonCents)
    }

    @Test fun centsAndYuan() {
        assertNull(TipForms.cents(" "))
        assertEquals(3850, TipForms.cents("38.5"))
        assertEquals(0, TipForms.cents("0"))
        assertEquals(-1, TipForms.cents("abc"))
        assertEquals(-1, TipForms.cents("-3"))
        assertEquals("38.5", TipForms.yuan(3850)); assertEquals("38", TipForms.yuan(3800)); assertEquals("38.05", TipForms.yuan(3805)); assertEquals("", TipForms.yuan(null))
    }

    @Test fun problemsFollowTheRules() {
        val ok = TipFormState(name = "老汉口", body = body30, spot = TipSpot(30.5, 114.3), cityCode = "wuhan",
            images = listOf(TipFormImage("u", "m1")), reasons = listOf("A"))
        assertNull(TipForms.problem(rule, 5, ok))
        assertEquals("请填写店名", TipForms.problem(rule, 5, ok.copy(name = " ")))
        assertEquals("请先获取位置", TipForms.problem(rule, 5, ok.copy(spot = null)))
        assertTrue(TipForms.problem(rule, 5, ok.copy(body = "好".repeat(29)))!!.contains("至少 30"))
        // emoji 按一个字算
        assertNull(TipForms.problem(rule, 5, ok.copy(body = "😀".repeat(30))))
        assertEquals("至少传 1 张图片", TipForms.problem(rule, 5, ok.copy(images = emptyList())))
        assertEquals("图片还在上传，请稍等", TipForms.problem(rule, 5, ok.copy(images = listOf(TipFormImage("u")))))
        assertEquals("至少选 1 个推荐理由", TipForms.problem(rule, 5, ok.copy(reasons = emptyList())))
        assertEquals("人均请填数字", TipForms.problem(rule, 5, ok.copy(price = "十块")))
        val fun_ = rule.copy(kind = TipKind.Fun)
        assertEquals("请选择场所分类", TipForms.problem(fun_, 5, ok))
        val photo = TipRule(TipKind.Photo, "分享我的机位", false, 10, 200, 1, 3)
        assertNull(TipForms.problem(photo, 5, ok.copy(name = "", body = "好".repeat(10), reasons = emptyList())))
    }

    @Test fun composeUploadsThenSubmitsWithStableKey() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        var fail = true
        fake.submitTipFn = { s, _ -> if (fail) throw BizError(0, "NETWORK", "断网") else TipItem("t1", s.kind, s.name, null, s.body, "SUBMITTED") }
        val st = TipComposeState(fake, backgroundScope, TipKind.Dining)
        st.load(); advanceUntilIdle()
        // 新投稿进来就定位
        assertEquals("武汉市江汉路", st.form.value.spot?.address)
        st.edit { it.copy(name = "老汉口", body = body30) }
        st.submit()
        assertEquals("至少传 1 张图片", st.problem.value)
        st.addImage(PickedImage("content://1", ByteArray(3), "image/jpeg"), 9); advanceUntilIdle()
        assertEquals("tm-3", st.form.value.images.single().mediaId)
        st.toggleReason("AUTHENTIC_TASTE", 5)
        st.submit(); advanceUntilIdle()
        assertEquals("网络不通，请检查网络后重试", st.problem.value)
        // 原样重试用同一个幂等键;改了内容换新键
        fail = false
        st.submit(); advanceUntilIdle()
        assertEquals(listOf("submit:k1", "submit:k1"), fake.calls.filter { it.startsWith("submit") })
        assertEquals("t1", st.done.value?.id)
    }

    @Test fun resubmitPrefillsFromOriginal() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply {
            tipFn = { TipItem(it, TipKind.Fun, "江滩", "沿江大道", body30, "REJECTED", canResubmit = true, images = listOf(TipImageItem("m9", "https://x/9.jpg")),
                details = TipDetails(categoryCode = "PARK", ticketCents = 0), cityCode = "wuhan", spot = TipSpot(30.6, 114.3, "沿江大道")) }
        }
        var sent: TipSubmission? = null
        fake.submitTipFn = { s, _ -> sent = s; TipItem("t2", s.kind, s.name, null, s.body, "SUBMITTED") }
        val st = TipComposeState(fake, backgroundScope, TipKind.Fun, resubmissionOfId = "t0")
        st.load(); advanceUntilIdle()
        assertEquals("江滩", st.form.value.name); assertEquals("0", st.form.value.price); assertEquals("PARK", st.form.value.category)
        st.submit(); advanceUntilIdle()
        assertEquals("t0", sent!!.resubmissionOfId); assertEquals(listOf("m9"), sent!!.imageMediaIds); assertEquals(0, sent!!.details.ticketCents)
    }

    @Test fun tipsListFiltersByKind() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = TipsState(fake, backgroundScope)
        st.list.value.loadMore(); advanceUntilIdle()
        st.select(TipKind.Photo)
        st.list.value.loadMore(); advanceUntilIdle()
        assertEquals(listOf("tips:null:null", "tips:PHOTO_SPOT_HUNTER:null"), fake.calls)
    }

    @Test fun membershipFeaturedAndUnits() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = MembershipState(fake, backgroundScope)
        st.load(); advanceUntilIdle()
        assertTrue(st.info.value is Loadable.Ready)
        st.setFeatured(listOf("A", "B", "C", "D"))
        assertEquals("最多佩戴 3 枚", st.notice.value)
        st.setFeatured(listOf("DINING_RADAR")); advanceUntilIdle()
        assertEquals(listOf("DINING_RADAR"), (st.info.value as Loadable.Ready).value.featured)
        st.setFeatured(null); advanceUntilIdle()
        assertTrue(fake.calls.contains("featured:null"))
        st.selectTrack("DINING_RADAR")
        st.units.value.loadMore(); advanceUntilIdle()
        assertEquals("units:DINING_RADAR:null", fake.calls.last())
    }

    @Test fun wearableNeedsLevelOne() {
        val m = MembershipInfo(TrackInfo("TOTAL", "总等级", 0, 0, "LV0"),
            listOf(TrackInfo("A", "干饭雷达", 3, 1, "LV1"), TrackInfo("B", "吃货", 0, 0, "LV0")), listOf(CertInfo("LOCAL_GUIDE", "本地推荐官")))
        assertEquals(listOf("A", "LOCAL_GUIDE"), m.wearable)
        assertEquals("本地推荐官", m.nameOf("LOCAL_GUIDE"))
    }

    @Test fun missedUpgradesSinceLastCelebration() {
        val m = BizJson.decodeFromString(Membership.serializer(), """{"tracks":[
            {"code":"DINING_RADAR","name":"干饭雷达","level":3,"maxLevelAt":"2026-11-07T02:00:00.000Z"},
            {"code":"DINING_FOODIE","name":"吃货","level":1,"maxLevelAt":"2026-11-01T02:00:00.000Z"},
            {"code":"PLACE_PLAYER","name":"局头","level":0,"maxLevelAt":null}],
            "total":{"points":30,"level":1,"maxLevelAt":"2026-11-07T02:00:00.000Z"},"featuredMode":"MANUAL"}""")
        // 第一次:不补弹,只记最新时间
        val (first, latest) = MembershipPulse.missed(m, null)
        assertTrue(first.isEmpty()); assertEquals("2026-11-07T02:00:00.000Z", latest)
        val (missed, _) = MembershipPulse.missed(m, "2026-11-05T00:00:00Z")
        assertEquals(listOf("干饭雷达升到 L3", "总等级升到 L1"), missed.map { "${it.name}升到 L${it.toLevel}" })
        assertEquals("干饭雷达升到 L3、总等级升到 L1", Celebrations.text(missed))
        val info = BizApiPages.membershipInfo(m)
        assertTrue(info.featuredManual); assertEquals("L3", info.tracks.first().display)
        assertEquals("2026-11-07T02:00:00.000Z", info.tracks.first().maxLevelAt)
    }

    @Test fun medalWallGroupsLikeMiniapp() {
        val m = MembershipInfo(TrackInfo("TOTAL", "总等级", 120, 1, "LV1", 380),
            listOf(TrackInfo("DINING_RADAR", "干饭雷达", 6, 2, "LV2", 6, thresholds = listOf(1, 5, 12, 25, 43, 65, 100)),
                TrackInfo("ACTIVE_DAYS", "闲晃 X 天", 0, 0, "LV0", 8),
                TrackInfo("GROWTH_AMBASSADOR", "种草官", 53, 7, "顶级·1", null)),
            featured = listOf("DINING_RADAR"))
        val wall = MembershipLook.wall(m)
        assertEquals(listOf("ACTIVE_DAYS"), wall[MedalGroup.Behavior]!!.map { it.code })
        assertEquals(listOf("DINING_RADAR", "GROWTH_AMBASSADOR"), wall[MedalGroup.Contribution]!!.map { it.code })
        // 认证:没获得也显示成灰的
        assertEquals(listOf("LOCAL_GUIDE" to false), wall[MedalGroup.Certification]!!.map { it.code to it.lit })
        assertEquals(listOf("L2", "未解锁", "L7"), m.tracks.map(MembershipLook::levelText))
        assertEquals("距 L2 还差 380 分", MembershipLook.totalProgress(m.total))
        // 本级进度按门槛算:L2(5)→L3(12),已有 6
        assertEquals(1 to 7, MembershipLook.stepProgress(m.tracks[0]))
        assertEquals("距 L3 还差 6 家店铺", MembershipLook.nextLevelText(m.tracks[0]))
        assertEquals("+1 家", MembershipLook.unitPoints(UnitItem("u", "DINING_RADAR", 1, true, "", null)))
        assertEquals("-1 天", MembershipLook.unitPoints(UnitItem("u", "ACTIVE_DAYS", 1, false, "", null)))
        // 佩戴页:能戴的按等级降序在前
        assertEquals(listOf("GROWTH_AMBASSADOR", "DINING_RADAR"), MembershipLook.wearOptions(m).filter { it.lit }.map { it.code })
        assertEquals(listOf("A", "B", "C"), MembershipLook.toggle(listOf("A", "B", "C"), "D"))
        assertEquals(listOf("A", "C"), MembershipLook.toggle(listOf("A", "B", "C"), "B"))
        assertEquals(listOf("A", "C", "B"), MembershipLook.toggle(listOf("A", "C"), "B"))
    }

    @Test fun celebrationKeepsHighestPerTrack() {
        val c = Celebrations()
        c.add(listOf(UpgradeItem(null, "总等级", 1), UpgradeItem("DINING_RADAR", "干饭雷达", 3)))
        c.add(listOf(UpgradeItem(null, "总等级", 2), UpgradeItem("DINING_RADAR", "干饭雷达", 2), UpgradeItem("FUN_DETECTIVE", "乐子侦探", 1)))
        assertEquals("干饭雷达升到 L3、乐子侦探升到 L1、总等级升到 L2", Celebrations.text(c.pending.value))
    }

    @Test fun medalArtPaths() {
        assertEquals("membership/dining-radar-l3-lit.webp", MedalArt.path("DINING_RADAR", 3, true))
        assertEquals("membership/active-days-l1-unlit.webp", MedalArt.path("ACTIVE_DAYS", 0, false))
        assertEquals("membership/local-recommender-cert-unlit.webp", MedalArt.path("LOCAL_GUIDE", null, false))
        assertEquals("membership/total-level-l9-lit.webp", MedalArt.path("TOTAL", 9, true))
        assertEquals("membership/total-level-l10-lit.webp", MedalArt.path("TOTAL", 12, true))
        assertEquals("membership/route-pioneer-l4-unlit.webp", MedalArt.path("ROUTE_PIONEER", 4, false))
        assertEquals("membership/route-fixer-l2-lit.webp", MedalArt.path("ROUTE_FIXER", 2, true))
        assertEquals("membership/route-fixer-l1-unlit.webp", MedalArt.path(MedalArt.ROUTE_FIXER, 0, false))
        assertEquals("membership/route-fixer-l9-lit.webp", MedalArt.path(MedalArt.ROUTE_FIXER, 9, true))
        assertNull(MedalArt.path("UNKNOWN", 1, true))
        // 每个路径都打进了 assets
        val dir = java.io.File("src/main/assets")
        listOf("DINING_RADAR", "FUN_DETECTIVE", "PHOTO_SPOT_HUNTER", "GROWTH_AMBASSADOR", "DINING_FOODIE", "PLACE_PLAYER", "ACTIVE_DAYS", "ROUTE_PIONEER", "ROUTE_FIXER").forEach { c ->
            (1..10).forEach { lv -> listOf(true, false).forEach { lit -> assertTrue(java.io.File(dir, MedalArt.path(c, lv, lit)!!).isFile) } }
        }
        (1..10).forEach { assertTrue(java.io.File(dir, MedalArt.path("TOTAL", it, true)!!).isFile) }
    }

    @Test fun levelsUpToL10() {
        val top = TrackInfo("TOTAL", "总等级", 61000, 10, "顶级·1000", null, thresholds = listOf(100, 300, 800, 2000, 4500, 8000, 13000, 20000, 30000, 42000, 60000).take(10))
        assertEquals("L10", MembershipLook.levelText(top))
        assertEquals("L10·61000分", MembershipLook.totalProgress(top))
        assertEquals(10, MembershipLook.maxLevel(top))
        assertEquals(7, MembershipLook.maxLevel(top.copy(thresholds = emptyList())))
        assertEquals("距 L9 还差 5 分", MembershipLook.totalProgress(top.copy(level = 8, nextGap = 5)))
        // 0.7.1.2 起 L8~L10 有自己的图(Figma 勋章大图 L8~L10),更高级沿用 L10
        (8..10).forEach { assertEquals("membership/dining-radar-l$it-lit.webp", MedalArt.path("DINING_RADAR", it, true)) }
        assertEquals(10, MedalArt.artLevel(10)); assertEquals(10, MedalArt.artLevel(11))
        assertEquals(1, MedalArt.artLevel(null)); assertEquals(1, MedalArt.artLevel(0))
    }

    @Test fun routeFixerSitsRightAfterPioneer() {
        assertEquals(MedalGroup.Contribution, MembershipLook.groupOf("ROUTE_FIXER"))
        assertEquals(Quantity("次", "卡住的分享", "已分享"), MembershipLook.quantity("ROUTE_FIXER"))
        assertEquals("分享路书" to MemberAction.ShareRoutebook, MembershipLook.nextStep("ROUTE_FIXER"))
        fun t(code: String) = TrackInfo(code = code, name = code, level = 0, points = 0, display = "LV0", active = true)
        val wall = MembershipLook.wall(MembershipInfo(t("TOTAL"), listOf(t("DINING_RADAR"), t("ROUTE_FIXER"), t("FUN_DETECTIVE"), t("ROUTE_PIONEER"))))
        assertEquals(listOf("ROUTE_PIONEER", "ROUTE_FIXER", "DINING_RADAR", "FUN_DETECTIVE"), wall.getValue(MedalGroup.Contribution).map { it.code })
    }

    /** 0.7.2 新规则:两条线都按分享次数计,量词「次」。 */
    @Test fun routePioneerIsContributionCountedInShares() {
        assertEquals(MedalGroup.Contribution, MembershipLook.groupOf("ROUTE_PIONEER"))
        assertEquals(Quantity("次", "办成的分享", "已分享"), MembershipLook.quantity("ROUTE_PIONEER"))
        assertEquals("分享路书" to MemberAction.ShareRoutebook, MembershipLook.nextStep("ROUTE_PIONEER"))
        // 局头、吃货后端还没接业务,详情页不给按钮
        assertNull(MembershipLook.nextStep("PLACE_PLAYER"))
        assertNull(MembershipLook.nextStep("DINING_FOODIE"))
    }

    @Test fun contributionsStartOnTrack() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = MembershipState(fake, backgroundScope, "ACTIVE_DAYS")
        st.units.value.loadMore(); advanceUntilIdle()
        assertEquals("units:ACTIVE_DAYS:null", fake.calls.last())
    }

    @Test fun inboxOpensTipAndMembership() {
        assertEquals(BizPage.Tip("t1"), BizApiPages.page(BizDestination.ofInbox("TIP", "t1")!!))
        assertEquals(BizPage.Membership, BizApiPages.page(BizDestination.ofInbox("MEMBERSHIP", null)!!))
    }

    @Test fun gcjMatchesBackend() {
        // 与后端 wgsToGcj 同算法(期望值是后端 geo.math.ts 算出来的);国外原样
        val (lat, lng) = Gcj02.fromWgs84(30.5928, 114.3055)
        assertEquals(30.590390564305725, lat, 1e-9); assertEquals(114.31094488843175, lng, 1e-9)
        assertEquals(51.5 to -0.12, Gcj02.fromWgs84(51.5, -0.12))
    }

    @Test fun statusCopy() {
        val t = TipItem("t", TipKind.Dining, "店", null, "x", "REJECTED", canResubmit = true)
        assertEquals("没有通过，可以修改后重新提交一次", TipForms.statusHint(t))
        assertEquals("没有通过，已经重新提交过", TipForms.statusHint(t.copy(canResubmit = false, resubmissionId = "t2")))
        assertEquals("已采纳", TipForms.statusLabel("ADOPTED"))
        assertNotNull(JsonObject(emptyMap()))
    }

    @Test fun sameUpgradeFromThreeSourcesShowsOnce() {
        val store = Celebrations.ShownStore.Memory()
        val c = Celebrations(store)
        val up = UpgradeItem("ROUTEBOOK_PIONEER", "开路人", 1)
        c.add(listOf(up))                      // activeDay
        c.add(listOf(up))                      // 实时推送
        org.junit.Assert.assertEquals(1, c.pending.value.size)
        c.shown()
        c.add(listOf(up))                      // 回前台离线补弹
        org.junit.Assert.assertTrue(c.pending.value.isEmpty())
        // 进程重启:同一个存储,仍不弹
        val again = Celebrations(store)
        again.add(listOf(up))
        org.junit.Assert.assertTrue(again.pending.value.isEmpty())
        // 升到下一级照常弹
        again.add(listOf(up.copy(toLevel = 2)))
        org.junit.Assert.assertEquals(2, again.pending.value.single().toLevel)
    }

    @Test fun clearDoesNotMarkShown() {
        val c = Celebrations()
        val up = UpgradeItem(null, "总等级", 1)
        c.add(listOf(up)); c.clear(); c.add(listOf(up))
        org.junit.Assert.assertEquals(1, c.pending.value.size)
    }
}
