package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageMenuItemsTest {
    // 长按插话和长按普通消息是同一个菜单:没有编辑、撤回
    @Test fun steerMenuHasNoEditOrWithdraw() {
        val tags = listOf(false, true).flatMap { b -> listOf(
            messageMenuItems(process = b, branch = b, branchRetry = b, delete = b),
            messageMenuItems(process = false, branch = false, branchRetry = false, delete = true),
        ) }.flatten().map { it.tag }.toSet()
        assertTrue(tags.none { "edit" in it || "withdraw" in it })
        assertFalse(MessageMenuItem.entries.any { "edit" in it.tag || "withdraw" in it.tag })
        assertEquals(listOf("message-menu-copy", "message-menu-quote", "message-menu-select", "message-menu-delete"),
            messageMenuItems(process = false, branch = false, branchRetry = false, delete = true).map { it.tag })
    }

    /** 晃儿的回答:复制后面是「朗读」,正在念这一条时换成「停止朗读」;用户的话没有。 */
    @Test fun answersCanBeReadAloudAndStopped() {
        assertEquals(listOf(MessageMenuItem.Copy, MessageMenuItem.ReadAloud, MessageMenuItem.Quote, MessageMenuItem.Select),
            messageMenuItems(process = false, branch = false, branchRetry = false, delete = false, readAloud = true))
        assertEquals(MessageMenuItem.StopReading,
            messageMenuItems(process = false, branch = false, branchRetry = false, delete = false, readAloud = true, reading = true)[1])
        assertFalse(messageMenuItems(process = true, branch = true, branchRetry = true, delete = true)
            .any { it == MessageMenuItem.ReadAloud || it == MessageMenuItem.StopReading })
    }
}
