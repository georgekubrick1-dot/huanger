package ai.xianhuang.agent.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 活动横幅:解析后端 `{banner}`、链接分流、起止时间(后端 docs/event-banner.md)。 */
class EventBannerStoreTest {
    private val full = """
        {"banner":{"id":"b1","placement":"DRAWER","imageUrl":"https://oss.example.com/event-banner/drawer/a.webp?Expires=1","width":1088,"height":320,
        "title":"闲晃 · AI Phone Use 大赛","linkUrl":"https://example.com/contest","startsAt":null,"endsAt":"2026-12-31T16:00:00.000Z","version":3,"extra":1}}
    """.trimIndent()

    @Test fun parsesConfiguredBanner() {
        val b = EventBannerStore.parse(full)
        assertNotNull(b)
        b!!
        assertEquals("b1", b.id)
        assertEquals(1088, b.width)
        assertEquals(320, b.height)
        assertEquals("闲晃 · AI Phone Use 大赛", b.title)
        assertEquals("https://example.com/contest", b.linkUrl)
        assertNull(b.startsAt)
        assertEquals(java.time.Instant.parse("2026-12-31T16:00:00Z").toEpochMilli(), b.endsAt)
        assertEquals(3, b.version)
    }

    @Test fun unconfiguredOrBrokenMeansHidden() {
        assertNull(EventBannerStore.parse("""{"banner":null}"""))
        assertNull(EventBannerStore.parse("""{}"""))
        assertNull(EventBannerStore.parse(""))
        assertNull(EventBannerStore.parse("<html>502</html>"))
        assertNull(EventBannerStore.parse("""{"banner":{"imageUrl":"","width":1088,"height":320}}"""))
        assertNull(EventBannerStore.parse("""{"banner":{"imageUrl":"https://a/b.png","width":0,"height":320}}"""))
        assertNull(EventBannerStore.parse("""{"banner":{"imageUrl":"javascript:x","width":1088,"height":320}}"""))
    }

    @Test fun linkRouting() {
        assertEquals(EventBannerTarget.Web("https://example.com/x?a=1"), EventBannerStore.target("https://example.com/x?a=1"))
        assertEquals(EventBannerTarget.Page("membership"), EventBannerStore.target("xianhuang://page/membership"))
        assertEquals(EventBannerTarget.Page("route|r_1"), EventBannerStore.target("xianhuang://page/route|r_1"))
        assertEquals(EventBannerTarget.None, EventBannerStore.target(null))
        assertEquals(EventBannerTarget.None, EventBannerStore.target(""))
        assertEquals(EventBannerTarget.None, EventBannerStore.target("http://example.com"))
        assertEquals(EventBannerTarget.None, EventBannerStore.target("javascript:alert(1)"))
        assertEquals(EventBannerTarget.None, EventBannerStore.target("intent://x#Intent;end"))
        assertEquals(EventBannerTarget.None, EventBannerStore.target("xianhuang://page/"))
        assertEquals(EventBannerTarget.None, EventBannerStore.target("xianhuang://page/a b"))
        assertEquals(EventBannerTarget.None, EventBannerStore.target("https://"))
    }

    @Test fun liveWindow() {
        val b = EventBanner("b", "https://a/b.png", 1088, 320, "t", null, startsAt = 1_000, endsAt = 2_000, version = 1)
        assertFalse(b.liveAt(999))
        assertTrue(b.liveAt(1_000))
        assertTrue(b.liveAt(1_999))
        assertFalse(b.liveAt(2_000))
        assertTrue(b.copy(startsAt = null, endsAt = null).liveAt(0))
    }
}
