package ai.xianhuang.agent.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SiteLooksTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_000L

    private fun store() = SiteLooks(tmp.root, clock = { now })

    @Test
    fun fallbackNameDropsWwwSubdomainsAndSuffix() {
        assertEquals("example", SiteNames.fallback("www.example.com"))
        assertEquals("example", SiteNames.fallback("shop.example.com"))
        assertEquals("example", SiteNames.fallback("mail.example.com.cn"))
        assertEquals("localhost", SiteNames.fallback("localhost"))
        assertEquals("192.168.1.1", SiteNames.fallback("192.168.1.1"))
    }

    @Test
    fun initialIsFirstCharacterUppercased() {
        assertEquals("E", SiteNames.initial("example"))
        assertEquals("购", SiteNames.initial("购物"))
        assertEquals("?", SiteNames.initial(" "))
    }

    @Test
    fun tileColorIsStablePerHostAndFromThePalette() {
        val a = SiteTiles.color("shop.example.com")
        assertEquals(a, SiteTiles.color("shop.example.com"))
        assertEquals(SiteTiles.color("example.com"), SiteTiles.color("www.example.com"))
        assertTrue(a in SiteTiles.PALETTE)
        // 不同的主机名大体分散到不同颜色上
        val colors = (1..40).map { SiteTiles.color("site$it.example.com") }.toSet()
        assertTrue(colors.size >= 6)
    }

    @Test
    fun pickPrefersDeclaredNameThenTitlePart() {
        assertEquals("购物" to SiteNames.RANK_DECLARED, SiteNames.pick("购物", "随便什么 - 别的", false))
        assertEquals("购物" to SiteNames.RANK_HOME_TITLE, SiteNames.pick(null, "购物 - 好东西都在这里", true))
        assertEquals("购物" to SiteNames.RANK_DECLARED, SiteNames.pick("购物", "登录 - 购物", false))
        assertEquals("12306-铁路" to SiteNames.RANK_HOME_TITLE, SiteNames.pick(null, "12306-铁路", true))
        assertNull(SiteNames.pick(null, "  ", true))
        assertEquals(SiteNames.MAX_LEN, SiteNames.pick("一二三四五六七八九十一二三四五", null, true)!!.first.length)
    }

    @Test
    fun otherPagesTitlesDoNotNameTheSite() {
        // 登录、文章这类页面的标题哪一段是网站名说不准:不起名
        assertNull(SiteNames.pick(null, "示例 - 统一登录", false))
        assertNull(SiteNames.pick(" ", "清新薄荷牙膏 | 购物", false))
        // 同一个标题在首页上取第一段
        assertEquals("示例" to SiteNames.RANK_HOME_TITLE, SiteNames.pick(null, "示例 - 统一登录", true))
    }

    @Test
    fun namesFromOtherPagesTitlesSavedEarlierAreDropped() {
        tmp.root.resolve("browser_sites.json").writeText(
            """{"example.com":{"name":"统一登录","rank":1,"iconAt":5},"shop.example.com":{"name":"购物","rank":2}}""",
        )
        val s = store()
        assertEquals(SiteLook(null, 0, 5), s.entries.value["example.com"])
        assertEquals("example", s.face("m.example.com").name)
        assertEquals("购物", s.face("shop.example.com").name)
        // 首页的名字补上来
        s.named("example.com", "示例", SiteNames.RANK_HOME_TITLE)
        assertEquals("示例", s.face("m.example.com").name)
    }

    @Test
    fun titleNameDropsSloganAndNotesAndTakesShortestPart() {
        assertEquals("知乎", SiteNames.fromTitle("知乎 - 有问题，就会有答案"))
        assertEquals("豆瓣", SiteNames.fromTitle("豆瓣(手机版)"))
        assertEquals("京东", SiteNames.fromTitle("京东（JD.COM） - 正品低价、品质保障 | 首页"))
        assertEquals("购物", SiteNames.fromTitle("首页 - 购物"))
        assertEquals("淘宝", SiteNames.fromTitle("淘宝"))
        assertEquals("12306-铁路", SiteNames.fromTitle("12306-铁路"))
        assertNull(SiteNames.fromTitle("首页"))
        assertNull(SiteNames.fromTitle(null))
        assertEquals("知乎" to SiteNames.RANK_HOME_TITLE, SiteNames.pick(null, "知乎 - 有问题，就会有答案", true))
    }

    @Test
    fun knownNamesCoverCommonSitesButNotTheirOtherProducts() {
        assertEquals("京东", SiteNames.known("m.jd.com"))
        assertEquals("京东", SiteNames.known("www.jd.com"))
        assertEquals("淘宝", SiteNames.known("main.m.taobao.com".removePrefix("main.")))
        assertEquals("百度", SiteNames.known("www.baidu.com"))
        assertEquals("哔哩哔哩", SiteNames.known("m.bilibili.com"))
        assertEquals("微博", SiteNames.known("m.weibo.cn"))
        assertEquals("百度网盘", SiteNames.known("pan.baidu.com"))
        assertNull(SiteNames.known("news.baidu.com"))
        assertNull(SiteNames.known("example.com"))
    }

    @Test
    fun knownNameBeatsHomeTitleButNotDeclaredName() {
        val s = store()
        // 京东首页标题是广告语
        s.named("m.jd.com", "又好又便宜", SiteNames.RANK_HOME_TITLE)
        assertEquals("京东", s.face("m.jd.com").name)
        assertEquals("京东", s.face("jd.com").name)
        assertEquals("京", s.face("m.jd.com").initial)
        // 页面或清单声明的名字照用
        s.named("baidu.com", "百度一下", SiteNames.RANK_DECLARED)
        assertEquals("百度一下", s.face("www.baidu.com").name)
        s.named("baidu.com", "百度", SiteNames.RANK_MANIFEST)
        assertEquals("百度", s.face("www.baidu.com").name)
        // 不认得的网站照旧用首页标题
        s.named("example.com", "示例", SiteNames.RANK_HOME_TITLE)
        assertEquals("示例", s.face("example.com").name)
        assertEquals(SiteNames.RANK_MANIFEST, store().entries.value["baidu.com"]?.rank)
    }

    @Test
    fun manifestNamePrefersShortName() {
        assertEquals("京东", SiteNames.fromManifest("""{"short_name":"京东","name":"京东商城 - 正品低价"}"""))
        assertEquals("知乎", SiteNames.fromManifest("""{"name":"知乎"}"""))
        assertEquals("一二三四五六七八九十一二", SiteNames.fromManifest("""{"short_name":"一二三四五六七八九十一二三四","name":"一二三四五六七八九十一二三四五六"}"""))
        assertEquals("Example", SiteNames.fromManifest("""{"short_name":"一二三四五六七八九十一二三四","name":"Example"}"""))
        assertNull(SiteNames.fromManifest("""{"icons":[]}"""))
        assertNull(SiteNames.fromManifest("""{"short_name":"首页"}"""))
        assertNull(SiteNames.fromManifest("{bad"))
    }

    @Test
    fun parseAllReadsManifestLink() {
        val raw = kotlinx.serialization.json.JsonPrimitive("""{"site":"","title":"又好又便宜","manifest":"https://m.jd.com/m.json"}""").toString()
        assertEquals(SiteNames.PageNames(null, "又好又便宜", "https://m.jd.com/m.json"), SiteNames.parseAll(raw))
    }

    @Test
    fun homePageIsRootPath() {
        assertTrue(SiteNames.isHomePage("https://example.com"))
        assertTrue(SiteNames.isHomePage("https://example.com/?from=x"))
        assertEquals(false, SiteNames.isHomePage("https://example.com/a"))
    }

    @Test
    fun parseReadsTheScriptResult() {
        assertEquals("购物" to "首页", SiteNames.parse("\"{\\\"site\\\":\\\"购物\\\",\\\"title\\\":\\\"首页\\\"}\""))
        assertEquals(null to "首页", SiteNames.parse("\"{\\\"site\\\":\\\"\\\",\\\"title\\\":\\\"首页\\\"}\""))
        assertNull(SiteNames.parse("null"))
        assertNull(SiteNames.parse(null))
    }

    @Test
    fun namesKeepTheMostReliableAndReachTheRegistrableDomain() {
        val s = store()
        s.named("shop.example.com", "购物频道", SiteNames.RANK_HOME_TITLE)
        assertEquals("购物频道", s.face("shop.example.com").name)
        assertEquals("购物频道", s.face("m.example.com").name)
        s.named("example.com", "购物", SiteNames.RANK_DECLARED)
        // 别的子域名的首页标题不抢可注册域名上更可靠的名字
        s.named("m.example.com", "移动版", SiteNames.RANK_HOME_TITLE)
        assertEquals("购物", s.face("example.com").name)
        assertEquals("移动版", s.face("m.example.com").name)
        // 主机名本身:不比原来差就换
        s.named("shop.example.com", "购物商城", SiteNames.RANK_DECLARED)
        s.named("shop.example.com", "首页标题", SiteNames.RANK_HOME_TITLE)
        assertEquals("购物商城", s.face("shop.example.com").name)
        // 存下来了
        assertEquals(s.entries.value, store().entries.value)
    }

    @Test
    fun faceFallsBackWhenNothingKnown() {
        val f = store().face("news.example.org")
        assertEquals("example", f.name)
        assertEquals("E", f.initial)
        assertEquals(SiteTiles.color("news.example.org"), f.color)
        assertNull(f.icon)
    }

    private fun SiteLooks.write(host: String, px: Int) {
        iconFile(host).apply { parentFile?.mkdirs(); writeText("x") }
        iconSaved(host, px)
    }

    @Test
    fun iconsGoToHostAndToRegistrableOnlyWhenMissing() {
        val s = store()
        assertEquals(listOf("m.example.com", "example.com"), s.iconTargets("m.example.com", 32))
        s.write("m.example.com", 32)
        s.write("example.com", 32)
        assertEquals(listOf("shop.example.com"), s.iconTargets("shop.example.com", 32))
        // 刚存过的不重存,过了一阵再存
        assertEquals(emptyList<String>(), s.iconTargets("example.com", 32))
        assertEquals(emptyList<String>(), s.iconTargets("m.example.com", 32))
        // 没有自己的图标的子域名用可注册域名的
        val f = s.face("shop.example.com")
        assertEquals(s.iconFile("example.com"), f.icon)
        assertEquals(1_000L, f.iconAtMs)
        now = 1_000L + SiteLooks.ICON_REFRESH_MS
        assertEquals(listOf("m.example.com"), s.iconTargets("m.example.com", 32))
        s.write("shop.example.com", 32)
        assertEquals(s.iconFile("shop.example.com"), s.face("shop.example.com").icon)
        assertNotEquals(f.iconAtMs, s.face("shop.example.com").iconAtMs)
    }

    @Test
    fun clearerIconReplacesBlurryOneButNotTheOtherWayRound() {
        val s = store()
        s.write("example.com", 32)
        // 更清楚的马上换,不等刷新期
        assertEquals(listOf("example.com"), s.iconTargets("example.com", 180))
        s.write("example.com", 180)
        assertEquals(180, s.entries.value["example.com"]?.iconPx)
        // 模糊的不换掉清楚的,过了刷新期也不换
        assertEquals(emptyList<String>(), s.iconTargets("example.com", 32))
        now += SiteLooks.ICON_REFRESH_MS
        assertEquals(emptyList<String>(), s.iconTargets("example.com", 32))
        assertEquals(listOf("example.com"), s.iconTargets("example.com", 180))
        // 子域名上更清楚的换掉它自己的,不动可注册域名上更清楚的那张
        s.write("m.example.com", 32)
        now += 1
        assertEquals(listOf("m.example.com"), s.iconTargets("m.example.com", 64))
        // 边长存下来了
        assertEquals(180, store().entries.value["example.com"]?.iconPx)
    }

    @Test
    fun missingIconFileCountsAsNoIcon() {
        val s = store()
        s.write("example.com", 180)
        assertEquals(false, s.wantsBetterIcon("example.com"))
        s.iconFile("example.com").delete()
        assertEquals(listOf("example.com"), s.iconTargets("example.com", 16))
        assertTrue(s.wantsBetterIcon("example.com"))
    }

    @Test
    fun wantsBetterIconUntilAClearOneIsSaved() {
        val s = store()
        assertTrue(s.wantsBetterIcon("www.example.com"))
        s.write("example.com", 32)
        assertTrue(s.wantsBetterIcon("example.com"))
        s.write("example.com", SiteIconSources.GOOD_PX)
        assertEquals(false, s.wantsBetterIcon("example.com"))
        now += SiteLooks.ICON_REFRESH_MS
        assertTrue(s.wantsBetterIcon("example.com"))
    }

    @Test
    fun clearRemovesIconFiles() {
        val s = store()
        s.write("example.com", 64)
        s.clear()
        assertEquals(false, s.iconFile("example.com").exists())
        assertNull(s.face("example.com").icon)
    }

    @Test
    fun corruptFileStartsEmpty() {
        tmp.root.resolve("browser_sites.json").writeText("{not json")
        assertEquals(emptyMap<String, SiteLook>(), store().entries.value)
    }
}
