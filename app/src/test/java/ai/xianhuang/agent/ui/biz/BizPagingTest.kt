package ai.xianhuang.agent.ui.biz

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BizPagingTest {
    private fun TestScope.pager(pages: Map<String?, Page<Int>>, fail: MutableSet<String?> = mutableSetOf()) =
        Pager(backgroundScope) { cursor, _ ->
            if (cursor in fail) { fail.remove(cursor); throw java.io.IOException("down") }
            pages.getValue(cursor)
        }

    @Test fun loadsPagesUntilNextCursorIsNull() = runTest(UnconfinedTestDispatcher()) {
        val p = pager(mapOf(null to Page(listOf(1, 2), "a"), "a" to Page(listOf(3), null)))
        p.loadMore(); advanceUntilIdle()
        assertEquals(listOf(1, 2), p.state.value.items)
        assertFalse(p.state.value.endReached)
        p.loadMore(); advanceUntilIdle()
        assertEquals(listOf(1, 2, 3), p.state.value.items)
        assertTrue(p.state.value.endReached)
        // 到底后不再请求
        p.loadMore(); advanceUntilIdle()
        assertEquals(listOf(1, 2, 3), p.state.value.items)
    }

    @Test fun errorStopsAutoLoadUntilRetry() = runTest(UnconfinedTestDispatcher()) {
        val p = pager(mapOf(null to Page(listOf(1), "a"), "a" to Page(listOf(2), null)), fail = mutableSetOf("a"))
        p.loadMore(); advanceUntilIdle()
        p.loadMore(); advanceUntilIdle()
        val s = p.state.value
        assertEquals("NETWORK", s.error?.code)
        assertFalse(s.initialError)
        // 出错后滑到底不重复发,只有重试才取
        p.loadMore(); advanceUntilIdle()
        assertEquals(listOf(1), p.state.value.items)
        p.retry(); advanceUntilIdle()
        assertEquals(listOf(1, 2), p.state.value.items)
        assertNull(p.state.value.error)
    }

    @Test fun emptyAndInitialStates() = runTest(UnconfinedTestDispatcher()) {
        val p = pager(mapOf(null to Page(emptyList(), null)))
        assertFalse(p.state.value.empty)
        p.loadMore(); advanceUntilIdle()
        assertTrue(p.state.value.empty)
        val f = pager(mapOf(null to Page(listOf(1), null)), fail = mutableSetOf(null))
        f.loadMore(); advanceUntilIdle()
        assertTrue(f.state.value.initialError)
    }

    @Test fun refreshReplacesList() = runTest(UnconfinedTestDispatcher()) {
        var n = 0
        val p = Pager(backgroundScope) { _, _ -> n++; Page(listOf(n), "x") }
        p.loadMore(); advanceUntilIdle()
        p.loadMore(); advanceUntilIdle()
        assertEquals(listOf(1, 2), p.state.value.items)
        p.refresh(); advanceUntilIdle()
        assertEquals(listOf(3), p.state.value.items)
        assertFalse(p.state.value.refreshing)
    }

    @Test fun keyOfDropsRepeatsAcrossPages() = runTest(UnconfinedTestDispatcher()) {
        // 翻页时排序变动,第二页又带回了 2:给了 keyOf 就只留一条(LazyColumn 同 key 会崩)
        val pages = mapOf(null to Page(listOf(1, 2), "a"), "a" to Page(listOf(2, 3), null))
        val p = Pager<Int>(backgroundScope, keyOf = { it }) { c, _ -> pages.getValue(c) }
        p.loadMore(); advanceUntilIdle()
        p.loadMore(); advanceUntilIdle()
        assertEquals(listOf(1, 2, 3), p.state.value.items)
    }

    @Test fun favoritePlacesWalkThroughThreeTypes() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply {
            favoritesFn = { t, c, _ ->
                when (t) {
                    FavoriteType.SHOP -> if (c == null) Page(listOf(FavoriteItem(t, "s1", "A", null)), "p2") else Page(listOf(FavoriteItem(t, "s2", "B", null)), null)
                    FavoriteType.SCENIC -> Page(emptyList(), null)
                    else -> Page(listOf(FavoriteItem(t, "h1", "H", null)), null)
                }
            }
        }
        val st = FavoritesState(fake, backgroundScope)
        repeat(4) { st.places.loadMore(); advanceUntilIdle() }
        assertEquals(listOf("s1", "s2", "h1"), st.places.state.value.items.map { it.targetId })
        assertTrue(st.places.state.value.endReached)
        assertEquals(listOf("fav:SHOP:null", "fav:SHOP:p2", "fav:SCENIC:null", "fav:HOTEL:null"), fake.calls)
    }

    @Test fun dealTotalAndNoteKeptAcrossPages() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply {
            dealsFn = { c -> if (c == null) Page(listOf(DealItem("d1", "套餐")), "n", total = 3, note = "价格以美团实时为准") else Page(listOf(DealItem("d2", "券")), null) }
        }
        val st = ShopDetailState(fake, backgroundScope, "s1")
        st.deals.loadMore(); advanceUntilIdle()
        st.deals.loadMore(); advanceUntilIdle()
        val s = st.deals.state.value
        assertEquals(listOf("d1", "d2"), s.items.map { it.id })
        assertEquals(3, s.total)
        assertEquals("价格以美团实时为准", s.note)
    }

    @Test fun tripsArePaged() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply {
            tripsFn = { c -> if (c == null) Page(listOf(TripItem(RouteItem("r1", "a"), "OWNER")), "n") else Page(listOf(TripItem(RouteItem("r2", "b"), "MEMBER")), null) }
        }
        val st = TripsState(fake, backgroundScope)
        st.trips.loadMore(); advanceUntilIdle()
        st.trips.loadMore(); advanceUntilIdle()
        assertEquals(listOf("r1", "r2"), st.trips.state.value.items.map { it.route.id })
        assertTrue(st.trips.state.value.endReached)
    }
}
