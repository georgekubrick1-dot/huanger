package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.ride.RideResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** 0.7.1 待修清单第 9 节:挂单等接单的打车卡放「刷新状态」「取消叫车」,文案 10 种语言齐全。 */
class RideCardActionsTest {
    private val pending = RideResult(status = "等待司机接单", pickup = "三五酒店", dropoff = "新苗幼儿园", price = "约18.5元",
        carType = "快车", orderId = "DD9", pending = true)

    @Test fun buttonsOnlyOnPendingCardsWithAReplyChannel() {
        assertTrue(RideCardActions.shown(pending, canSend = true))
        assertFalse(RideCardActions.shown(pending, canSend = false))
        assertFalse(RideCardActions.shown(pending.copy(pending = false), canSend = true))  // 司机已接单的卡照旧没有按钮
    }

    @Test fun requestNamesTheOrder() {
        assertEquals("DD9", RideCardActions.ref(pending))
        assertEquals("新苗幼儿园", RideCardActions.ref(pending.copy(orderId = null)))
    }

    @Test fun pendingCardSurvivesTheBatchRoundTrip() {
        val back = RideResult.of(RideResult.TYPE, pending.toCard("ride-order-DD9", null).extra)
        assertEquals(pending, back)
        assertEquals("快车", back!!.subLine)
    }

    private fun res(): File = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    @Test fun everyLanguageHasTheRideButtons() {
        val keys = listOf("ride_card_refresh", "ride_card_cancel", "ride_card_order_no", "ride_card_refresh_request", "ride_card_cancel_request")
        val dirs = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-es", "values-pt", "values-ru", "values-ar", "values-in")
        for (d in dirs) {
            val f = File(res(), "$d/strings_tools.xml")
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
            val nodes = doc.getElementsByTagName("string")
            val got = (0 until nodes.length).associate { nodes.item(it).attributes.getNamedItem("name").nodeValue to nodes.item(it).textContent }
            for (k in keys) assertTrue("$d 缺 $k", !got[k].isNullOrBlank())
            for (k in listOf("ride_card_order_no", "ride_card_refresh_request", "ride_card_cancel_request")) assertTrue("$d $k 要带 %1\$s", "%1\$s" in got.getValue(k))
        }
    }
}
