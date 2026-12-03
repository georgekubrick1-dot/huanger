package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.rn.RnPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 业务详情页迁到 RN(T8):BizPage → RN 登记名与属性;路线静态图经桥转 data URI。 */
class RnDetailPagesTest {
    @Test fun detailPagesMapToRnNamesAndProps() {
        assertEquals(RnDetailPages.Target("XhShopDetail", mapOf("id" to "s1")), RnDetailPages.of(BizPage.Shop("s1")))
        assertEquals(RnDetailPages.Target("XhSpotDetail", mapOf("type" to "Hotel", "id" to "h1")), RnDetailPages.of(BizPage.Spot(SpotType.Hotel, "h1")))
        assertEquals(RnDetailPages.Target("XhSpots", mapOf("type" to "Scenic")), RnDetailPages.of(BizPage.Spots(SpotType.Scenic)))
        assertEquals(mapOf("city" to "wuhan"), RnDetailPages.of(BizPage.Curations(null))?.props)
        assertEquals(mapOf("city" to "beijing"), RnDetailPages.of(BizPage.Curations("beijing"))?.props)
        assertEquals(RnDetailPages.Target("XhCuration", mapOf("listId" to "c1", "title" to null)), RnDetailPages.of(BizPage.Curation("c1", null)))
        assertEquals(RnDetailPages.Target("XhRouteDetail", mapOf("id" to "r1")), RnDetailPages.of(BizPage.Route("r1")))
        assertEquals("XhRoutePublish", RnDetailPages.of(BizPage.RoutePublish("r1"))?.name)
        assertEquals("XhRouteApplications", RnDetailPages.of(BizPage.RouteApplications("r1"))?.name)
        assertEquals("XhRouteMembers", RnDetailPages.of(BizPage.RouteMembers("r1"))?.name)
        assertNull(RnDetailPages.of(BizPage.Membership))
        assertNull(RnDetailPages.of(BizPage.Tab(BizTab.Me)))
    }

    /** 通知、深链、对话卡片都是先编码成一行字再 decode 成 BizPage,所以 decode 出来的也要能换成 RN 页。 */
    @Test fun deepLinksDecodeToMigratedPages() {
        for (line in listOf("route|r1", "rpublish|r1", "rapps|r1", "rmembers|r1", "shop|s1", "spot|Scenic|p1", "spots|Hotel", "curation|c1|武汉早餐", "curations|")) {
            val page = BizPage.decode(line)
            assertTrue(line, page != null && RnDetailPages.of(page) != null)
        }
        assertEquals(mapOf("listId" to "c1", "title" to "武汉早餐"), RnDetailPages.of(BizPage.decode("curation|c1|武汉早餐")!!)?.props)
    }

    @Test fun imageDataUri() {
        val png = byteArrayOf(1, 2, 3)
        assertEquals("data:image/png;base64,AQID", RnPaths.imageDataUri("image/png", png))
        assertEquals("data:image/png;base64,AQID", RnPaths.imageDataUri(null, png))
        assertEquals("data:image/jpeg;base64,AQID", RnPaths.imageDataUri("IMAGE/JPEG", png))
        assertEquals("", RnPaths.imageDataUri("text/html", png))
        assertEquals("", RnPaths.imageDataUri("image/png", ByteArray(0)))
        assertEquals("", RnPaths.imageDataUri("image/png", ByteArray(RnPaths.IMAGE_MAX_BYTES + 1)))
    }
}
