package ai.xianhuang.agent.ui.biz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BizNavTest {
    @Test fun tabsAndDetails() {
        val nav = BizNavigator()
        nav.start(BizPage.Tab(BizTab.Discover))
        assertEquals(BizTab.Discover, nav.tab)
        nav.push(BizPage.Shop("s1"))
        nav.push(BizPage.Shop("s1"))
        assertNull(nav.tab)
        assertEquals(2, nav.stack.size)
        // 换 Tab 丢掉详情
        nav.selectTab(BizTab.Me)
        assertEquals(listOf<BizPage>(BizPage.Tab(BizTab.Me)), nav.stack)
        // 退空了告诉容器退出
        assertFalse(nav.back())
        assertNull(nav.current)
    }

    @Test fun cardOpensDetailDirectlyAndBackLeaves() {
        val nav = BizNavigator()
        nav.start(BizPage.Route("r1"))
        assertFalse(nav.back())
    }

    @Test fun directReplacedByConversation() {
        val nav = BizNavigator(listOf(BizPage.User("u"), BizPage.DirectWith("u")))
        nav.replace(BizPage.Conversation("c"))
        assertEquals(listOf(BizPage.User("u"), BizPage.Conversation("c")), nav.stack)
        assertTrue(nav.back())
        assertEquals(BizPage.User("u"), nav.current)
    }

    /**
     * 路书页点徽章:会员中心 › 分享路书 › 路书页时业务页还压在下面,勋章详情另起一层([BizNavigator.overlay]);
     * 详情退空回路书页(容器退出),再进业务页还是会员中心原来的栈。存取页面状态后也一样。
     */
    @Test fun overlayBadgeReturnsToUnderlyingStack() {
        val nav = BizNavigator()
        nav.start(BizPage.Tab(BizTab.Me))
        nav.push(BizPage.Membership)
        nav.overlay(BizPage.Badge("LUSHU_PIONEER"))
        assertEquals(listOf<BizPage>(BizPage.Badge("LUSHU_PIONEER")), nav.stack)
        nav.push(BizPage.BadgeWear)
        // 存下来再恢复(旋转屏、进程重建)
        val holder = object : androidx.compose.runtime.saveable.SaverScope { override fun canBeSaved(value: Any) = true }
        val restored = with(BizNavigator.Saver) { restore(holder.save(nav)!!) }!!
        listOf(nav, restored).forEach { n ->
            assertTrue(n.back())
            assertEquals(BizPage.Badge("LUSHU_PIONEER"), n.current)
            // 详情这一层退空:容器退出回路书页,下面那层原样换回来
            assertFalse(n.back())
            assertEquals(listOf(BizPage.Tab(BizTab.Me), BizPage.Membership), n.stack)
            assertTrue(n.back())
            assertFalse(n.back())
            assertNull(n.current)
        }
    }

    /** 不经业务页直接从侧栏进路书页再点徽章:start 只有详情一页,返回直接回路书页;start 会丢掉旧的叠层。 */
    @Test fun startClearsOverlay() {
        val nav = BizNavigator()
        nav.start(BizPage.Membership)
        nav.overlay(BizPage.Badge("LUSHU_PIONEER"))
        nav.start(BizPage.Badge("LUSHU_PIONEER"))
        assertFalse(nav.back())
        assertNull(nav.current)
    }

    /** 旧版存下的栈没有叠层行:照常恢复。 */
    @Test fun restoreWithoutResume() {
        val holder = object : androidx.compose.runtime.saveable.SaverScope { override fun canBeSaved(value: Any) = true }
        val restored = with(BizNavigator.Saver) { restore(arrayListOf("membership", "planview|Timeline")) }!!
        assertEquals(listOf<BizPage>(BizPage.Membership), restored.stack)
        assertFalse(restored.back())
        assertNull(restored.current)
        assertTrue(with(BizNavigator.Saver) { holder.save(restored) }!!.none { it.startsWith("resume|") })
    }

    @Test fun everyPageSurvivesEncoding() {
        val all = listOf(
            BizPage.Tab(BizTab.Friends), BizPage.Shop("s"), BizPage.Spot(SpotType.Hotel, "h"), BizPage.Spots(SpotType.Scenic),
            BizPage.Curation("l", "榜|单"), BizPage.Curation("l", null), BizPage.Curations("wuhan"), BizPage.Curations(null), BizPage.Route("r"), BizPage.User("u"),
            BizPage.Follows("me", FollowKind.Friends), BizPage.Conversation("c"), BizPage.DirectWith("p"), BizPage.Inbox,
            BizPage.EditProfile, BizPage.Favorites, BizPage.Membership, BizPage.Badge("DINING_RADAR"), BizPage.BadgeWear, BizPage.Contributions(), BizPage.Contributions("ACTIVE_DAYS"), BizPage.Tips, BizPage.Tip("t"),
            BizPage.TipCompose(TipKind.Photo), BizPage.TipCompose(TipKind.Dining, "t0"),
            BizPage.Rn("XhMe"), BizPage.Rn("XhRoute", """{"id":"r|1","tags":["a|b"]}"""),
        )
        all.forEach { assertEquals(it, BizPage.decode(BizPage.encode(it))) }
        assertNull(BizPage.decode("nope|x"))
        assertNull(BizPage.decode("spot|Bad|x"))
        assertNull(BizPage.decode("rn||{}"))
    }

    /** 旧的定时任务页(侧栏、通知、深链里的 "schedules")一律打开安排页,并切到「重复的」。 */
    @Test fun schedulesOpensPlanRepeating() {
        val nav = BizNavigator()
        assertEquals(PlanView.Timeline, nav.planView)
        nav.start(BizPage.decode("schedules")!!)
        assertEquals(listOf<BizPage>(BizPage.Tab(BizTab.Plan)), nav.stack)
        assertEquals(BizTab.Plan, nav.tab)
        assertEquals(PlanView.Repeating, nav.planView)
        // 底栏点别的再点回安排:停在上次看的那一面
        nav.selectTab(BizTab.Me)
        nav.selectTab(BizTab.Plan)
        assertEquals(PlanView.Repeating, nav.planView)
        // 在安排页里再点开也不会压出第二层
        nav.push(BizPage.Schedules)
        assertEquals(listOf<BizPage>(BizPage.Tab(BizTab.Plan)), nav.stack)
        nav.planView = PlanView.Timeline
        nav.push(BizPage.Route("r"))
        nav.push(BizPage.Schedules)
        assertEquals(listOf(BizPage.Tab(BizTab.Plan), BizPage.Route("r"), BizPage.Tab(BizTab.Plan)), nav.stack)
        assertEquals(PlanView.Repeating, nav.planView)
    }

    /** 旧版存下的页面栈里有 "schedules":恢复成安排页「重复的」,不崩;切换面跟着栈一起存。 */
    @Test fun restoredStackWithSchedules() {
        val restored = BizNavigator(listOf(BizPage.Tab(BizTab.Plan), BizPage.Schedules))
        assertEquals(listOf<BizPage>(BizPage.Tab(BizTab.Plan)), restored.stack)
        assertEquals(PlanView.Repeating, restored.planView)
        val fresh = BizNavigator(listOf(BizPage.Tab(BizTab.Plan)))
        assertEquals(PlanView.Timeline, fresh.planView)
        assertEquals(BizPage.Schedules, BizPage.decode(BizPage.encode(BizPage.Schedules)))
    }

    /** XH8-023:晃友 › 晃儿通知 › 会员中心,返回回到通知列表、再回晃友页;入口不管从通知条目还是从升级庆祝「去看看」进。 */
    @Test fun membershipFromInboxBacksToInbox() {
        val nav = BizNavigator()
        nav.start(BizPage.Tab(BizTab.Friends))
        nav.push(BizPage.Inbox)
        // 通知条目点开(RN openPage)
        nav.push(BizPage.Membership)
        assertTrue(nav.back()); assertEquals(BizPage.Inbox, nav.current)
        // 业务页显示着时从外面(庆祝弹窗、系统通知)进:压在上面,不清掉原来的栈
        nav.enter(BizPage.Membership, showing = true)
        assertEquals(listOf(BizPage.Tab(BizTab.Friends), BizPage.Inbox, BizPage.Membership), nav.stack)
        assertTrue(nav.back()); assertEquals(BizPage.Inbox, nav.current)
        assertTrue(nav.back()); assertEquals(BizPage.Tab(BizTab.Friends), nav.current)
        // 业务页没在显示(从对话页进):换成只有这一页,返回回对话页
        nav.enter(BizPage.Membership, showing = false)
        assertEquals(listOf<BizPage>(BizPage.Membership), nav.stack)
        assertFalse(nav.back())
    }
}
