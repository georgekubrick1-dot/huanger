package ai.xianhuang.agent.ui.biz

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BizStatesTest {
    @Test fun discoverResetsShopsWhenFiltersChange() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply { shopsFn = { _, _, _, _, c, _ -> Page(listOf(ShopItem("s$c", "店")), if (c == null) "n" else null) } }
        val st = DiscoverState(fake, backgroundScope)
        st.shops.value.loadMore(); advanceUntilIdle()
        st.shops.value.loadMore(); advanceUntilIdle()
        assertEquals(2, st.shops.value.state.value.items.size)
        st.selectCity(City("wuhan", "武汉"))
        st.search("  热干面 ")
        st.selectSort(PlaceSort.Rating)
        st.shops.value.loadMore(); advanceUntilIdle()
        assertEquals(1, st.shops.value.state.value.items.size)
        assertEquals("shops:wuhan:热干面:rating:false:null", fake.calls.last())
    }

    @Test fun nearestSortNeedsLocation() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = DiscoverState(fake, backgroundScope)
        st.selectSort(PlaceSort.Distance); advanceUntilIdle()
        assertEquals(PlaceSort.Recommend, st.filters.value.sort)
        assertTrue(st.notice.value!!.contains("位置"))
        fake.locationFn = { GeoPoint(30.5, 114.3) }
        st.selectSort(PlaceSort.Distance); advanceUntilIdle()
        assertEquals(PlaceSort.Distance, st.filters.value.sort)
        st.shops.value.loadMore(); advanceUntilIdle()
        assertEquals("shops:null:null:distance:true:null", fake.calls.last())
    }

    @Test fun searchAlsoResetsPeople() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = DiscoverState(fake, backgroundScope)
        st.search("小明")
        st.people.value.loadMore(); advanceUntilIdle()
        assertEquals("users:小明", fake.calls.last())
    }

    @Test fun favoriteToggleRollsBackOnFailure() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply { setFavoriteFn = { _, _, _ -> throw BizError(503, "UNAVAILABLE", "服务暂不可用") } }
        val t = FavoriteToggle(fake, backgroundScope, FavoriteType.SHOP, "s1")
        t.toggle("店", null); advanceUntilIdle()
        assertFalse(t.state.value.on)
        assertFalse(t.state.value.busy)
        assertEquals("服务暂不可用", t.notice.value)
        fake.setFavoriteFn = { _, _, _ -> }
        t.toggle("店", null); advanceUntilIdle()
        assertTrue(t.state.value.on)
        assertEquals("已收藏", t.notice.value)
    }

    @Test fun routeActionsFollowViewer() = runTest(UnconfinedTestDispatcher()) {
        val st = RouteDetailState(FakePages(), backgroundScope, "r1")
        val r = RouteItem("r1", "t")
        assertEquals(RouteAction.SignIn, st.primaryAction(RouteInfo(r, null)))
        assertEquals(RouteAction.Apply, st.primaryAction(RouteInfo(r, RouteViewer(listOf("apply", "copy")))))
        assertEquals(RouteAction.Withdraw, st.primaryAction(RouteInfo(r, RouteViewer(listOf("withdraw"), applicationId = "a1"))))
        assertNull(st.primaryAction(RouteInfo(r, RouteViewer(listOf("edit")))))
    }

    @Test fun applyRefreshesDetail() = runTest(UnconfinedTestDispatcher()) {
        var applied = false
        val fake = FakePages().apply {
            routeFn = { RouteInfo(RouteItem(it, "t"), if (applied) RouteViewer(listOf("withdraw"), "a1", "PENDING") else RouteViewer(listOf("apply"))) }
            applyFn = { _, _ -> applied = true }
        }
        val st = RouteDetailState(fake, backgroundScope, "r1")
        st.load(); advanceUntilIdle()
        st.apply("  一起  "); advanceUntilIdle()
        assertTrue("apply:r1:一起" in fake.calls)
        val info = (st.info.value as Loadable.Ready).value
        assertEquals(RouteAction.Withdraw, st.primaryAction(info))
        assertEquals("报名已提交", st.notice.value)
        st.withdraw(); advanceUntilIdle()
        assertTrue("withdraw:a1" in fake.calls)
    }

    @Test fun followUpdatesCountsAndRollsBack() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply { userFn = { UserInfo(it, "小明", counts = Counts(1, 5, 0), relation = Relation(followedBy = true)) } }
        val st = UserPageState(fake, backgroundScope, "u1")
        st.load(); advanceUntilIdle()
        st.toggleFollow(); advanceUntilIdle()
        var u = (st.info.value as Loadable.Ready).value
        assertTrue(u.relation.friends)
        assertEquals(Counts(1, 6, 1), u.counts)
        fake.followFn = { _, _ -> throw BizError(0, "NETWORK", "") }
        st.toggleFollow(); advanceUntilIdle()
        u = (st.info.value as Loadable.Ready).value
        assertTrue(u.relation.following)
        assertEquals(Counts(1, 6, 1), u.counts)
    }

    @Test fun cannotFollowSelf() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages(myAccountId = "u1")
        val st = UserPageState(fake, backgroundScope, "u1")
        assertTrue(st.isMe)
        st.load(); advanceUntilIdle()
        st.toggleFollow(); advanceUntilIdle()
        assertTrue(fake.calls.none { it.startsWith("follow") })
    }

    @Test fun followRowsToggleInPlace() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val pager = Pager(backgroundScope) { _, _ -> Page(listOf(UserItem("a", "A"), UserItem("b", "B")), null) }
        pager.loadMore(); advanceUntilIdle()
        val rows = FollowRows(fake, backgroundScope) { pager }
        rows.toggle(pager.state.value.items[1]); advanceUntilIdle()
        assertEquals(listOf(false, true), pager.state.value.items.map { it.relation.following })
        assertEquals(listOf("follow:b"), fake.calls)
    }

    @Test fun editProfileValidatesThenSaves() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply { userFn = { UserInfo("me-id", "我", signature = "旧", tags = listOf("咖啡")) } }
        val st = EditProfileState(fake, backgroundScope)
        st.load(); advanceUntilIdle()
        assertEquals("我", st.form.value.name)
        st.setSignature("x".repeat(61))
        st.save(); advanceUntilIdle()
        assertEquals("个性签名最多 60 个字", st.notice.value)
        assertTrue(fake.calls.none { it.startsWith("update") })
        st.setSignature(" 新签名 ")
        st.addTag("徒步")
        st.addTag("徒步")
        st.uploadAvatar(byteArrayOf(1), "image/jpeg"); advanceUntilIdle()
        st.save(); advanceUntilIdle()
        assertEquals("update:我:新签名:[咖啡, 徒步]:media-1", fake.calls.last())
        assertTrue(st.form.value.saved)
    }

    @Test fun profileRules() {
        assertEquals("昵称不能为空", ProfileRules.problem(" ", "", emptyList()))
        assertEquals("个性标签最多 10 个", ProfileRules.problem("a", "", List(11) { "t$it" }))
        assertEquals("每个标签最多 10 个字", ProfileRules.problem("a", "", listOf("一二三四五六七八九十十")))
        assertNull(ProfileRules.problem("a", "😀".repeat(60), listOf("一二三四五六七八九十")))
        val full = List(10) { "t$it" }
        assertEquals(full, ProfileRules.addTag(full, "more"))
        assertEquals(listOf("a"), ProfileRules.addTag(emptyList(), "  a "))
    }
}
