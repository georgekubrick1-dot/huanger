package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.components.BackStackKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.17 返回保持锚点:每一层页面的界面状态(滚动位置等)挂在页面栈上,
 * 进下一页时下面那层留着,返回时原样恢复;退出去的那层丢掉。
 */
class BackStackStatesTest {
    @Test fun eachLayerOfTheAppStackHasItsOwnKeyAndChatIsShared() {
        val keys = BackStackKeys.of(listOf(Route.Chat, Route.Settings, Route.Account), Route::name, shared = { it == Route.Chat })
        assertEquals(listOf("Chat", "1:Settings", "2:Account"), keys)
        // 对话页压在来源页上面时,和栈底的对话页共用一份(列表位置、输入内容)
        val over = BackStackKeys.of(listOf(Route.Chat, Route.Biz, Route.Chat), Route::name, shared = { it == Route.Chat })
        assertEquals(listOf("Chat", "1:Biz", "Chat"), over)
    }

    @Test fun pushingKeepsTheLowerLayerAndBackDropsOnlyTheTopOne() {
        val settings = BackStackKeys.of(listOf(Route.Chat, Route.Settings), Route::name)
        val account = BackStackKeys.of(listOf(Route.Chat, Route.Settings, Route.Account), Route::name)
        // 设置 › 账号与会员:设置那一层不丢
        assertEquals(emptySet<String>(), BackStackKeys.dropped(settings, account))
        // 返回:只丢账号与会员那一层,设置的滚动位置还在
        assertEquals(setOf("2:Account"), BackStackKeys.dropped(account, settings))
    }

    @Test fun reenteringAfterLeavingStartsFromTheTop() {
        val nav = NavStack(listOf(Route.Settings))
        val inSettings = BackStackKeys.of(nav.stack, Route::name)
        nav.back()
        // 退回对话页:设置那一层的状态丢掉,下次进来从顶上开始
        assertEquals(setOf("1:Settings"), BackStackKeys.dropped(inSettings, BackStackKeys.of(nav.stack, Route::name)))
    }

    @Test fun settingsSubPagesHangUnderTheirParents() {
        assertEquals(listOf(SettingsPage.Home), settingsPath(SettingsPage.Home))
        assertEquals(listOf(SettingsPage.Home, SettingsPage.Advanced), settingsPath(SettingsPage.Advanced))
        assertEquals(listOf(SettingsPage.Home, SettingsPage.Advanced, SettingsPage.Recovery, SettingsPage.SelfCheck), settingsPath(SettingsPage.SelfCheck))
        assertEquals(listOf(SettingsPage.Home, SettingsPage.Advanced, SettingsPage.Developer, SettingsPage.RunStats), settingsPath(SettingsPage.RunStats))
        assertEquals(listOf(SettingsPage.Home, SettingsPage.PhoneOps), settingsPath(SettingsPage.PhoneOps))
        // 按应用设置节奏挂在「任务运行」下面,返回回到任务运行
        assertEquals(listOf(SettingsPage.Home, SettingsPage.DuringWork, SettingsPage.AppPace), settingsPath(SettingsPage.AppPace))
        // 从专业设置的子页返回专业设置,专业设置的位置还在;返回首页时丢掉专业设置那层
        val pro = settingsPath(SettingsPage.Advanced).map { it.name }
        val home = settingsPath(SettingsPage.Home).map { it.name }
        assertEquals(emptySet<String>(), BackStackKeys.dropped(settingsPath(SettingsPage.Sandbox).map { it.name }, pro) - "Sandbox")
        assertEquals(setOf("Advanced"), BackStackKeys.dropped(pro, home))
    }

    /** 0.7.3.3 路书广场:点开一本时列表压在下面留着,关掉详情只丢详情那层,列表回到进去时看的那一条。 */
    @Test fun lushuDetailKeepsPlazaListUnderneath() {
        val list = LushuCopy.pageKeys(detailOpen = false)
        val opened = LushuCopy.pageKeys(detailOpen = true)
        assertEquals(1, list.size)
        assertEquals(list.first(), opened.first())
        assertEquals(2, opened.size)
        assertEquals(emptySet<String>(), BackStackKeys.dropped(list, opened))
        assertEquals(setOf(opened.last()), BackStackKeys.dropped(opened, list))
    }

    @Test fun anchorWaitsUntilContentIsTallEnough() {
        assertFalse(BackStackKeys.reachable(anchor = 0, maxValue = 500))
        assertFalse(BackStackKeys.reachable(anchor = 800, maxValue = 300))
        assertTrue(BackStackKeys.reachable(anchor = 800, maxValue = 800))
        assertTrue(BackStackKeys.reachable(anchor = 800, maxValue = 1200))
    }
}
