package ai.xianhuang.agent.cap.phone.a11y

import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.runAction
import ai.xianhuang.agent.core.model.Part
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 真机测试:虚拟屏上点了只弹提示条、页面不动,结果里要有原文,且不说没点上。 */
@RunWith(AndroidJUnit4::class)
class ToastDeviceTest {
    private val agent = DeviceSupport.newAgent()

    @After fun tearDown() = agent.release()

    @Test fun toastAfterTapIsInTheResult() = tapAndExpect(drawn = false)

    /** App 没有通知权限时自己加小窗口当提示条(航旅纵横)。 */
    @Test fun drawnToastAfterTapIsInTheResult() = tapAndExpect(drawn = true)

    private fun tapAndExpect(drawn: Boolean) = runBlocking<Unit> {
        DeviceSupport.sh("am start --display ${agent.display.displayId} -f 0x18000000 -n ${DeviceSupport.TEST_PACKAGE}/${ToastTestActivity::class.java.name} --ez drawn $drawn")
        DeviceSupport.pollUntil(8_000) { true.takeIf { runBlocking { agent.screen.peek() }.elements.any { it.name == "query" } } } ?: error("page did not open")
        val d = toolDispatcher(agent.screen)
        d.runAction(Part.ToolCall("o", "phone_observe", "{}"))
        var c = d.runAction(Part.ToolCall("t", "phone_tap", """{"x":500,"y":500,"target":"query"}""")).content
        // Toast 来得比结果晚时随下一次结果给
        if (c.toasts() == null) c = d.runAction(Part.ToolCall("o2", "phone_observe", "{}")).content
        else assertEquals("small_change", c["effect"]!!.jsonObject["kind"]!!.jsonPrimitive.content)
        assertEquals(listOf("no matching result"), c.toasts())
    }

    private fun JsonObject.toasts() = (this["toast"] as? JsonArray)?.map { it.jsonPrimitive.content }
}
