package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.biz.BizCardRules
import ai.xianhuang.agent.rn.chatRouteProps
import org.junit.Assert.*
import org.junit.Test

class ChatRouteCardTest {
    private val saved = CardItem("route", "r1", " 武昌半日 ", imageUrl = "cover", extra = mapOf(
        "cityName" to "武汉", "date" to "2026-11-15", "status" to "DRAFT", "stopCount" to "3",
        BizCardRules.SOURCE_TOOL to CardRules.ROUTE_SAVE,
    ))

    @Test fun propsCarryRouteIdAndLightweightSeed() {
        val props = chatRouteProps(saved, "t1", 320.0, CardRules.PUBLISH, showPublish = true)
        assertEquals("t1", props["token"])
        assertEquals("r1", props["routeId"])
        assertEquals(320.0, props["width"])
        assertEquals(true, props["showPublish"])
        assertEquals(CardRules.PUBLISH, props["publishLabel"])
        val seed = props["seed"] as Map<*, *>
        assertEquals("武汉", seed["cityName"])
        assertEquals("cover", seed["coverUrl"])
        assertEquals("DRAFT", seed["status"])
        assertEquals(3.0, seed["stopCount"])
    }

    @Test fun oldCardsWithoutStopsSendNull() {
        val seed = chatRouteProps(CardItem("route", "r2", "旧卡"), "t", 300.0, CardRules.PUBLISH, false)["seed"] as Map<*, *>
        assertNull(seed["stopCount"])
        assertNull(seed["cityName"])
    }

    @Test fun publishEventSendsExistingRequest() {
        assertEquals("把路线「武昌半日」发布到闲晃找搭子（路线编号 r1）", CardRules.publishRequest(saved))
        assertNull(CardRules.publishRequest(saved.copy(extra = saved.extra + ("status" to "PUBLISHED"))))
    }
}
