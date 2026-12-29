package ai.xianhuang.agent.ui.biz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareLinksTest {
    @Test fun shopAndRouteLinks() {
        assertEquals("https://xianhuang.fun/open/shop/B0FFG1", ShareLinks.url(BizPage.Shop("B0FFG1")))
        assertEquals("https://xianhuang.fun/open/route/ckx9a_1-b", ShareLinks.url(BizPage.Route("ckx9a_1-b")))
    }

    @Test fun scenicLinks() {
        assertEquals("https://xianhuang.fun/open/scenic/scenic-0001", ShareLinks.url(BizPage.Spot(SpotType.Scenic, "scenic-0001")))
        // 酒店不分享
        assertNull(ShareLinks.url(BizPage.Spot(SpotType.Hotel, "hotel-0001")))
        assertEquals(BizPage.Spot(SpotType.Scenic, "B0FFG1"), ShareLinks.parse("https", "xianhuang.fun", "/open/scenic/B0FFG1"))
        assertEquals(BizPage.Spot(SpotType.Scenic, "B0FFG1"), ShareLinks.parse("xianhuang", "open", "/scenic/B0FFG1"))
        assertNull(ShareLinks.parse("https", "xianhuang.fun", "/open/hotel/B0FFG1"))
        assertEquals(
            "闲晃景区「黄鹤楼」\n武昌区蛇山西山坡特1号\nhttps://xianhuang.fun/open/scenic/s1",
            ShareLinks.spotMessage(SpotItem(type = SpotType.Scenic, id = "s1", name = "黄鹤楼", address = "武昌区蛇山西山坡特1号")),
        )
        assertNull(ShareLinks.spotMessage(SpotItem(type = SpotType.Hotel, id = "h1", name = "某酒店")))
    }

    /** 主站 /s/ 是景区预约 H5,旧前缀一律不认,免得把景区预约页的地址当成分享链接。 */
    @Test fun legacySPrefixIsNotOurs() {
        assertNull(ShareLinks.parse("https", "xianhuang.fun", "/s/shop/1"))
        assertNull(ShareLinks.parse("https", "xianhuang.fun", "/s/route/1"))
        assertNull(ShareLinks.parse("https", "xianhuang.fun", "/s/"))
    }

    @Test fun onlyShopScenicAndRouteCanBeShared() {
        assertNull(ShareLinks.url(BizPage.Conversation("c1")))
        assertNull(ShareLinks.url(BizPage.User("u1")))
        assertNull(ShareLinks.url(BizPage.Inbox))
        // 带斜杠、空格的 id 拼不出能还原的链接
        assertNull(ShareLinks.url(BizPage.Shop("a/b")))
        assertNull(ShareLinks.url(BizPage.Shop("")))
    }

    @Test fun parsesHttpsAndScheme() {
        assertEquals(BizPage.Shop("B0FFG1"), ShareLinks.parse("https", "xianhuang.fun", "/open/shop/B0FFG1"))
        assertEquals(BizPage.Route("r1"), ShareLinks.parse("HTTPS", "WWW.xianhuang.fun", "/open/route/r1/"))
        assertEquals(BizPage.Shop("B0FFG1"), ShareLinks.parse("xianhuang", "open", "/shop/B0FFG1"))
        assertEquals(BizPage.Route("r1"), ShareLinks.parse("xianhuang", "open", "/route/r1"))
    }

    @Test fun roundTrip() {
        for (p in listOf(BizPage.Shop("amap:B0FFG1"), BizPage.Spot(SpotType.Scenic, "scenic-0001"), BizPage.Route("cm3x0q1ab0001"))) {
            val u = java.net.URI(ShareLinks.url(p)!!)
            assertEquals(p, ShareLinks.parse(u.scheme, u.host, u.path))
        }
    }

    @Test fun rejectsEverythingElse() {
        // 别的域名、别的协议、不在 /open/ 下
        assertNull(ShareLinks.parse("https", "evil.com", "/open/shop/1"))
        assertNull(ShareLinks.parse("https", "api.example.com", "/open/shop/1"))
        assertNull(ShareLinks.parse("http", "xianhuang.fun", "/open/shop/1"))
        assertNull(ShareLinks.parse("https", "xianhuang.fun", "/shop/1"))
        assertNull(ShareLinks.parse("xianhuang", "other", "/shop/1"))
        // 不认的类型(私聊、消息盒子)
        assertNull(ShareLinks.parse("https", "xianhuang.fun", "/open/conv/c1"))
        assertNull(ShareLinks.parse("xianhuang", "open", "/inbox"))
        // 段数不对、id 不合法
        assertNull(ShareLinks.parse("https", "xianhuang.fun", "/open/shop"))
        assertNull(ShareLinks.parse("https", "xianhuang.fun", "/open/shop/1/edit"))
        assertNull(ShareLinks.parse("https", "xianhuang.fun", "/open/shop/.."))
        assertNull(ShareLinks.parse("https", "xianhuang.fun", "/open/shop/a b"))
        assertNull(ShareLinks.parse("https", "xianhuang.fun", "/open/shop/" + "x".repeat(65)))
        assertNull(ShareLinks.parse(null, "xianhuang.fun", "/open/shop/1"))
    }

    @Test fun messageEndsWithLink() {
        assertEquals(
            "闲晃店铺「老通城」\n武汉市江汉区\nhttps://xianhuang.fun/open/shop/s1",
            ShareLinks.message("闲晃店铺「老通城」", listOf("武汉市江汉区", null, ""), BizPage.Shop("s1")),
        )
        assertNull(ShareLinks.message("x", emptyList(), BizPage.Inbox))
    }

    @Test fun shopAndRouteMessages() {
        assertEquals(
            "闲晃店铺「老通城」\n中山大道1号\nhttps://xianhuang.fun/open/shop/s1",
            ShareLinks.shopMessage(ShopItem(id = "s1", name = "老通城", address = "中山大道1号")),
        )
        val route = RouteItem(
            id = "r1", title = "江滩半日", status = "PUBLISHED", departureAt = "2026-11-22T01:30:00Z",
            nodes = listOf(RouteNodeItem("江汉关"), RouteNodeItem("黎黄陂路")),
        )
        assertEquals(
            "闲晃路线「江滩半日」\n出发：11月22日 09:30\n共2站：江汉关 → 黎黄陂路\nhttps://xianhuang.fun/open/route/r1",
            ShareLinks.routeMessage(route),
        )
        // 草稿不分享
        assertNull(ShareLinks.routeMessage(route.copy(status = "DRAFT")))
    }
}
