package ai.xianhuang.agent.rn

import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerSnapshot
import ai.xianhuang.agent.core.trigger.TriggerWindow
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import ai.xianhuang.agent.ui.biz.BizPage
import ai.xianhuang.agent.ui.biz.BizTab
import ai.xianhuang.agent.ui.biz.FollowKind
import ai.xianhuang.agent.ui.biz.RnBizPages
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Test

/** 晃友、人物两组 RN 页的原生侧:登记名、属性,以及桥上给的本机提醒。 */
class RnFriendsPagesTest {
    @Test fun friendsTabAndPeoplePagesHaveRnNames() {
        assertEquals("XhFriends", RnBizPages.forTab(BizTab.Friends))
        assertEquals(mapOf("accountId" to "u2"), RnBizPages.userProps(BizPage.User("u2")))
        assertEquals(mapOf("accountId" to "me", "kind" to "Followers"), RnBizPages.followsProps(BizPage.Follows("me", FollowKind.Followers)))
    }

    @Test fun deliveredRemindersAreTheSameAsReminderFeedLocal() {
        val remind = TriggerDefinition("t1", "c9", "提醒", nextAtMs = 0, reminderText = "给妈妈打电话")
        val task = TriggerDefinition("t2", "c9", "查天气", nextAtMs = 0)
        val windows = listOf(
            TriggerWindow("t1", 1000, 0, state = TriggerWindowState.Delivered),
            TriggerWindow("t1", 2000, 0, state = TriggerWindowState.Failed),
            TriggerWindow("t2", 3000, 0, state = TriggerWindowState.Delivered),
            TriggerWindow("gone", 4000, 0, state = TriggerWindowState.Delivered),
        )
        val arr = Json.parseToJsonElement(RnReminders.json(TriggerSnapshot(listOf(remind, task), windows))).jsonArray
        assertEquals(1, arr.size)
        val o = arr[0].jsonObject
        assertEquals("t1", o["triggerId"]!!.jsonPrimitive.content)
        assertEquals("c9", o["threadId"]!!.jsonPrimitive.content)
        assertEquals("给妈妈打电话", o["text"]!!.jsonPrimitive.content)
        assertEquals(1000L, o["atMs"]!!.jsonPrimitive.long)
        assertEquals("[]", RnReminders.json(TriggerSnapshot(emptyList(), emptyList())))
    }

    @Test fun oneShotRemindersComeBackFromConversationHistory() {
        // 一次性提醒送达后计划表里已删掉,只剩对话里的送达轮
        val history = mapOf(
            "c1" to listOf(
                ai.xianhuang.agent.core.agent.Turn("提醒喝水", "该喝水啦", "succeeded", runId = "reminder:t9:1794301467000"),
                ai.xianhuang.agent.core.agent.Turn("hi", "你好", "succeeded", runId = "abc"),
                ai.xianhuang.agent.core.agent.Turn("坏的", "x", "succeeded", runId = "reminder:oops"),
            ),
        )
        val arr = Json.parseToJsonElement(RnReminders.json(TriggerSnapshot(emptyList(), emptyList()), history)).jsonArray
        assertEquals(1, arr.size)
        val o = arr[0].jsonObject
        assertEquals("t9", o["triggerId"]!!.jsonPrimitive.content)
        assertEquals("c1", o["threadId"]!!.jsonPrimitive.content)
        assertEquals("该喝水啦", o["text"]!!.jsonPrimitive.content)
        assertEquals(1794301467000L, o["atMs"]!!.jsonPrimitive.long)
        // 计划表里还在的同一次送达不重复
        val remind = TriggerDefinition("t9", "c1", "提醒", nextAtMs = 0, reminderText = "该喝水啦")
        val win = listOf(TriggerWindow("t9", 1794301467000, 0, state = TriggerWindowState.Delivered))
        assertEquals(1, Json.parseToJsonElement(RnReminders.json(TriggerSnapshot(listOf(remind), win), history)).jsonArray.size)
    }
}
