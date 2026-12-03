package ai.xianhuang.agent.ui.biz

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 业务页先摆上次取到的、后台静默刷新;按账号隔离,退出登录清空。 */
@OptIn(ExperimentalCoroutinesApi::class)
class BizMemoTest {
    @Test fun memoIsPerAccountAndClears() {
        BizMemo.clear()
        BizMemo.put("a1", "k", 1)
        assertEquals(1, BizMemo.get<Int>("a1", "k"))
        assertNull(BizMemo.get<Int>("a2", "k"))
        assertNull(BizMemo.get<Int>(null, "k"))
        BizMemo.put(null, "k", 2)
        assertEquals(1, BizMemo.get<Int>("a1", "k"))
        BizMemo.clear()
        assertNull(BizMemo.get<Int>("a1", "k"))
    }

    @Test fun memoDropsOldestOverMax() {
        BizMemo.clear()
        repeat(BizMemo.MAX + 5) { BizMemo.put("a", "k$it", it) }
        assertNull(BizMemo.get<Int>("a", "k0"))
        assertEquals(BizMemo.MAX + 4, BizMemo.get<Int>("a", "k${BizMemo.MAX + 4}"))
    }

    @Test fun secondVisitShowsCachedThenSwapsSilently() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        var name = "旧名字"
        fake.userFn = { UserInfo(it, name) }
        val first = MeState(fake, backgroundScope)
        first.load(); advanceUntilIdle()
        assertEquals("旧名字", (first.me.value as Loadable.Ready).value.displayName)

        // 第二次进来:请求还没回来,首帧就是上次的(不是加载中)
        val gate = CompletableDeferred<Unit>()
        name = "新名字"
        fake.userFn = { UserInfo(it, name) }
        val slow = object : BizPages by fake {
            override suspend fun user(accountId: String): UserInfo { gate.await(); return fake.user(accountId) }
        }
        val second = MeState(slow, backgroundScope)
        second.load()
        assertEquals("旧名字", (second.me.value as Loadable.Ready).value.displayName)
        gate.complete(Unit); advanceUntilIdle()
        assertEquals("新名字", (second.me.value as Loadable.Ready).value.displayName)
    }

    @Test fun backgroundFailureKeepsCached() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val ok = MembershipState(fake, backgroundScope)
        ok.load(); advanceUntilIdle()
        assertTrue(ok.info.value is Loadable.Ready)
        val failing = object : BizPages by fake {
            override suspend fun membership(): MembershipInfo = throw BizError(500, "X", "坏了")
        }
        val again = MembershipState(failing, backgroundScope)
        again.load(); advanceUntilIdle()
        assertTrue(again.info.value is Loadable.Ready)
    }

    @Test fun otherAccountDoesNotSeeCached() = runTest(UnconfinedTestDispatcher()) {
        val a = FakePages("a1")
        MeState(a, backgroundScope).also { it.load(); advanceUntilIdle() }
        val gate = CompletableDeferred<Unit>()
        val fakeB = FakePages("b2")
        BizMemo.put("a1", "user:me", UserInfo("a1", "A 的"))
        val b = object : BizPages by fakeB {
            override suspend fun user(accountId: String): UserInfo { gate.await(); return UserInfo("b2", "B 的") }
        }
        val st = MeState(b, backgroundScope)
        st.load()
        assertEquals(Loadable.Loading, st.me.value)
        gate.complete(Unit); advanceUntilIdle()
        assertEquals("B 的", (st.me.value as Loadable.Ready).value.displayName)
    }

    @Test fun featuredSaveUpdatesSharedMembershipCache() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = MembershipState(fake, backgroundScope)
        st.load(); advanceUntilIdle()
        st.setFeatured(listOf("DINING_RADAR")); advanceUntilIdle()
        assertEquals(listOf("DINING_RADAR"), BizMemo.get<MembershipInfo>("me-id", MeState.MEMBERSHIP)?.featured)
    }
}
