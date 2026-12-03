package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavStackTest {
    @Test fun backReturnsToWhereYouCameFrom() {
        val nav = NavStack()
        assertEquals(Route.Chat, nav.current)
        assertFalse(nav.canGoBack)
        assertFalse(nav.back())

        // 侧栏进记忆,返回回到对话;从设置进记忆,返回回到设置
        nav.push(Route.Memory)
        assertTrue(nav.back())
        assertEquals(Route.Chat, nav.current)
        nav.push(Route.Settings)
        nav.push(Route.Memory)
        assertEquals(listOf(Route.Chat, Route.Settings, Route.Memory), nav.stack)
        nav.back()
        assertEquals(Route.Settings, nav.current)
    }

    @Test fun samePageIsNotPushedTwice() {
        val nav = NavStack()
        nav.push(Route.PhoneSetup)
        nav.push(Route.PhoneSetup)
        assertEquals(listOf(Route.Chat, Route.PhoneSetup), nav.stack)
    }

    @Test fun resetAndChatGoBackToTheRoot() {
        val nav = NavStack(listOf(Route.Settings, Route.Memory))
        assertEquals(listOf(Route.Chat, Route.Settings, Route.Memory), nav.stack)
        nav.push(Route.Chat)
        assertEquals(listOf(Route.Chat), nav.stack)
        nav.push(Route.Browser)
        nav.reset()
        assertEquals(listOf(Route.Chat), nav.stack)
    }

    @Test fun restoredStackAlwaysStartsWithChat() {
        assertEquals(listOf(Route.Chat, Route.Run), NavStack(listOf(Route.Chat, Route.Chat, Route.Run)).stack)
        assertEquals(listOf(Route.Chat), NavStack(emptyList()).stack)
    }

    @Test fun backFromAPageOpenedInTheDrawerReturnsToChat() {
        val nav = NavStack()
        nav.push(Route.Memory)
        nav.push(Route.Settings)
        assertTrue(nav.back())
        assertTrue(nav.back())
        assertEquals(listOf(Route.Chat), nav.stack)
        assertFalse(nav.back())
    }

    @Test fun backToChatFromAPageEnteredInTheDrawerReopensTheDrawer() {
        val nav = NavStack()
        nav.enterFromDrawer { nav.push(Route.Settings) }
        nav.push(Route.Memory)
        assertTrue(nav.back())
        assertFalse("还没退回对话页", nav.reopenDrawer)
        assertTrue(nav.back())
        assertEquals(listOf(Route.Chat), nav.stack)
        assertTrue("退回对话页时侧栏重新打开", nav.reopenDrawer)
        nav.drawerReopened()
        assertFalse(nav.reopenDrawer)
        // 只开一次:之后从对话页别处进去再退回来不打开
        nav.push(Route.Run)
        nav.back()
        assertFalse(nav.reopenDrawer)
    }

    @Test fun pagesOpenedElsewhereReturnToAClosedDrawer() {
        val nav = NavStack()
        nav.push(Route.Biz)
        nav.back()
        assertFalse(nav.reopenDrawer)
        // 从侧栏进去后又经「晃儿」或打开对话回到对话页:不算返回,不打开
        nav.enterFromDrawer { nav.push(Route.Biz) }
        nav.reset()
        assertFalse(nav.reopenDrawer)
        nav.push(Route.Run)
        nav.back()
        assertFalse(nav.reopenDrawer)
        // 侧栏入口没真的进页面(例如提示一句就完)时不记
        nav.enterFromDrawer { }
        nav.push(Route.Source)
        nav.back()
        assertFalse(nav.reopenDrawer)
    }

    @Test fun drawerOriginSurvivesSaveAndRestore() {
        val nav = NavStack()
        nav.enterFromDrawer { nav.push(Route.Account) }
        val restored = NavStack(listOf(Route.Chat, Route.Account), drawerDepth = 1)
        restored.back()
        assertTrue(restored.reopenDrawer)
        assertTrue(nav.back())
        assertTrue(nav.reopenDrawer)
    }

    @Test fun chatOpenedFromABizPageGoesBackToIt() {
        val nav = NavStack()
        nav.push(Route.Biz)
        nav.openChat()
        assertEquals(listOf(Route.Chat, Route.Biz, Route.Chat), nav.stack)
        assertTrue("有来源:返回回到业务页", nav.chatHasSource)
        assertTrue(nav.back())
        assertEquals(Route.Biz, nav.current)
        assertFalse(nav.reopenDrawer)
        assertTrue(nav.back())
        assertFalse("没有来源", nav.chatHasSource)
        // 在对话页上再打开对话不重复压栈
        nav.openChat()
        assertEquals(listOf(Route.Chat), nav.stack)
    }

    @Test fun drawerPageFromAChatWithASourceReopensTheDrawerOnThatChat() {
        val nav = NavStack()
        nav.push(Route.Biz)
        nav.openChat()
        nav.enterFromDrawer { nav.push(Route.Memory) }
        assertTrue(nav.back())
        assertTrue("退回到那一层对话页,侧栏打开", nav.reopenDrawer)
        nav.drawerReopened()
        assertTrue(nav.chatHasSource)
        assertTrue(nav.back())
        assertEquals(Route.Biz, nav.current)
        assertFalse(nav.reopenDrawer)
    }

    @Test fun stackWithAChatOverASourceSurvivesRestore() {
        val nav = NavStack(listOf(Route.Chat, Route.Biz, Route.Chat, Route.Settings), drawerDepth = 3)
        assertEquals(listOf(Route.Chat, Route.Biz, Route.Chat, Route.Settings), nav.stack)
        nav.back()
        assertTrue(nav.reopenDrawer)
        // 记录的层不是对话页时不认
        assertFalse(NavStack(listOf(Route.Chat, Route.Biz, Route.Settings), drawerDepth = 2).also { it.back(); it.back() }.reopenDrawer)
    }

    @Test fun backOnLoginPageWhileSignedOutLeavesTheApp() {
        // g1-D1:没登录停在登录页,返回不能弹掉登录页露出对话页
        val nav = NavStack()
        nav.show(Route.Welcome)
        assertEquals(listOf(Route.Chat, Route.Welcome), nav.stack)
        assertTrue(nav.canGoBack)
        assertTrue(nav.backLeavesApp(signedIn = false))
        // 已登录时的登录页、没登录时的其他页照常返回
        assertFalse(nav.backLeavesApp(signedIn = true))
        nav.show(Route.Intro)
        assertFalse(nav.backLeavesApp(signedIn = false))
        nav.reset()
        assertFalse(nav.backLeavesApp(signedIn = false))
    }
}
