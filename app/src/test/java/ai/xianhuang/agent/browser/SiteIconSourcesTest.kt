package ai.xianhuang.agent.browser

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SiteIconSourcesTest {
    private fun wrap(json: String) = kotlinx.serialization.json.JsonPrimitive(json).toString()

    @Test
    fun parseLinksSplitsIconsAndManifestAndSkipsSvg() {
        val raw = wrap(
            """[{"rel":"icon","href":"https://a.com/f.ico","sizes":"","type":""},
            {"rel":"apple-touch-icon","href":"https://a.com/t.png","sizes":"180x180","type":""},
            {"rel":"icon","href":"https://a.com/m.svg","sizes":"any","type":"image/svg+xml"},
            {"rel":"shortcut icon","href":"https://a.com/s.png","sizes":"16x16 32x32","type":""},
            {"rel":"manifest","href":"https://a.com/app.webmanifest","sizes":"","type":""}]""",
        )
        val (icons, manifest) = SiteIconSources.parseLinks(raw)!!
        assertEquals("https://a.com/app.webmanifest", manifest)
        assertEquals(
            listOf(
                IconCandidate("https://a.com/f.ico", 0, IconKind.Icon),
                IconCandidate("https://a.com/t.png", 180, IconKind.AppleTouch),
                IconCandidate("https://a.com/s.png", 32, IconKind.Icon),
            ),
            icons,
        )
        assertNull(SiteIconSources.parseLinks("null"))
        assertNull(SiteIconSources.parseLinks(null))
    }

    @Test
    fun parseManifestResolvesSrcAndPutsMaskableLast() {
        val json = """{"icons":[{"src":"m512.png","sizes":"512x512","purpose":"maskable"},
            {"src":"/i/192.png","sizes":"192x192"},{"src":"x.svg","sizes":"any"},{"src":"","sizes":"48x48"}]}"""
        assertEquals(
            listOf(
                IconCandidate("https://a.com/i/192.png", 192, IconKind.Manifest),
                IconCandidate("https://a.com/static/m512.png", 512, IconKind.Manifest),
            ),
            SiteIconSources.parseManifest(json, "https://a.com/static/app.json"),
        )
        assertEquals(emptyList<IconCandidate>(), SiteIconSources.parseManifest("{bad", "https://a.com/x"))
    }

    @Test
    fun sizesTakeTheLargestSquareSide() {
        assertEquals(32, SiteIconSources.sizePx("16x16 32x32"))
        assertEquals(64, SiteIconSources.sizePx("64X128"))
        assertEquals(0, SiteIconSources.sizePx("any"))
        assertEquals(0, SiteIconSources.sizePx(""))
    }

    @Test
    fun rankPrefersJustBigEnoughThenUnknownThenGuessThenSmaller() {
        val page = "https://www.a.com/"
        val ranked = SiteIconSources.rank(
            listOf(
                IconCandidate("https://a.com/16.png", 16, IconKind.Icon),
                IconCandidate("https://a.com/64.png", 64, IconKind.Icon),
                IconCandidate("https://a.com/512.png", 512, IconKind.Manifest),
                IconCandidate("https://a.com/128.png", 128, IconKind.Icon),
                IconCandidate("https://a.com/fav.ico", 0, IconKind.Icon),
                IconCandidate("https://a.com/m.png", 0, IconKind.Manifest),
                IconCandidate("http://a.com/192.png", 192, IconKind.Icon),
                IconCandidate("https://192.168.1.1/192.png", 192, IconKind.Icon),
            ),
            page,
        ).map { it.url }
        assertEquals(
            listOf(
                "https://a.com/128.png", "https://a.com/512.png", "https://a.com/m.png",
                "https://www.a.com/apple-touch-icon.png", "https://a.com/64.png",
            ),
            ranked,
        )
        // 页面自己声明了桌面图标时不猜
        val withTouch = SiteIconSources.rank(listOf(IconCandidate("https://a.com/t.png", 0, IconKind.AppleTouch)), page)
        assertEquals(listOf("https://a.com/t.png"), withTouch.map { it.url })
    }

    @Test
    fun allowedBlocksDowngradeAndLanFromPublicPages() {
        assertTrue(SiteIconSources.allowed("https://cdn.a.com/x.png", "https://a.com/"))
        assertTrue(SiteIconSources.allowed("http://a.com/x.png", "http://a.com/"))
        assertFalse(SiteIconSources.allowed("http://a.com/x.png", "https://a.com/"))
        assertFalse(SiteIconSources.allowed("https://192.168.1.1/x.png", "https://a.com/"))
        assertFalse(SiteIconSources.allowed("http://localhost/x.png", "http://a.com/"))
        assertTrue(SiteIconSources.allowed("http://192.168.1.1/x.png", "http://192.168.1.1/"))
        assertFalse(SiteIconSources.allowed("data:image/png;base64,AA", "https://a.com/"))
        assertFalse(SiteIconSources.allowed("file:///sdcard/x.png", "https://a.com/"))
    }
}

class SiteIconFetcherTest {
    private val server = MockWebServer()
    private lateinit var fetcher: SiteIconFetcher
    private lateinit var page: String

    @Before fun setUp() {
        server.start()
        fetcher = SiteIconFetcher(SiteIconFetcher.client(OkHttpClient.Builder()).build())
        page = server.url("/").toString()
    }

    @After fun tearDown() = server.shutdown()

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)

    @Test
    fun fetchesImageWithoutCookies() {
        server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png)))
        assertArrayEquals(png, fetcher.icon(server.url("/i.png").toString(), page, "UA/1"))
        val req = server.takeRequest()
        assertNull(req.getHeader("Cookie"))
        assertEquals("UA/1", req.getHeader("User-Agent"))
    }

    @Test
    fun rejectsHtmlErrorsAndTooBig() {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>"))
        assertNull(fetcher.icon(server.url("/a").toString(), page, null))
        server.enqueue(MockResponse().setResponseCode(404).setHeader("Content-Type", "image/png").setBody(Buffer().write(png)))
        assertNull(fetcher.icon(server.url("/b").toString(), page, null))
        server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(ByteArray((SiteIconSources.MAX_ICON_BYTES + 1).toInt()))))
        assertNull(fetcher.icon(server.url("/c").toString(), page, null))
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>"))
        assertNull(fetcher.manifest(server.url("/m").toString(), page, null))
    }

    @Test
    fun followsRedirectsButChecksEveryHop() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/real.png"))
        server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png)))
        assertArrayEquals(png, fetcher.icon(server.url("/i.png").toString(), page, null))
        // 跳到 file: 之类不该去的地址就停
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "file:///etc/hosts"))
        assertNull(fetcher.icon(server.url("/j.png").toString(), page, null))
        // 一直跳就放弃
        repeat(SiteIconFetcher.MAX_REDIRECTS + 1) { server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/loop")) }
        assertNull(fetcher.icon(server.url("/k.png").toString(), page, null))
    }

    @Test
    fun publicPageDoesNotReachLocalServer() {
        server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png)))
        assertNull(fetcher.icon(server.url("/i.png").toString(), "https://a.com/", null))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun readsManifest() {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/manifest+json").setBody("""{"icons":[]}"""))
        assertEquals("""{"icons":[]}""", fetcher.manifest(server.url("/m.json").toString(), page, null))
    }
}
