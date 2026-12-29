package ai.xianhuang.agent.core.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

private fun entry(
    name: String, display: String = name, pkgs: List<String> = emptyList(), domains: List<String> = emptyList(),
    aliases: List<String> = emptyList(), body: String? = "正文$name", surface: Surface = Surface.Android,
) = KnowledgeEntry(name, display, surface, pkgs, domains, aliases, null, "", body)

class KnowledgeStoreTest {
    private val bundled by lazy { KnowledgeStore.loadBundled() }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun byPackageFindsWechat() {
        val e = KnowledgeStore(bundled).byPackage("com.tencent.mm")
        assertNotNull(e); assertEquals("微信", e!!.display)
        assertTrue(e.body!!.contains("联系人"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun userNotesAppendedAndLabelled() {
        val store = KnowledgeStore(bundled, mapOf("wechat" to "我的补充", "zhihu.com" to "网页补充"))
        val body = store.byPackage("com.tencent.mm")!!.body!!
        assertTrue(body.startsWith("## 是什么"))
        assertTrue(body.endsWith("${KnowledgeStore.NOTES_HEADER}\n我的补充"))
        assertTrue(store.byDomain("www.zhihu.com")!!.body!!.endsWith("网页补充"))
        // 没有正文的条目也能只带用户补充
        val bare = KnowledgeStore(listOf(entry("a", pkgs = listOf("p.a"), body = null)), mapOf("a" to "x"))
        assertEquals("${KnowledgeStore.NOTES_HEADER}\nx", bare.byPackage("p.a")!!.body)
    }

    @Test fun trialComesOnlyFromLearnedDraft() {
        val bundledA = listOf(entry("a", pkgs = listOf("p.a")))
        assertTrue(!KnowledgeStore(bundledA).byPackage("p.a")!!.trial)
        val trial = KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- 草稿", trial = true))).byPackage("p.a")!!
        assertTrue(trial.trial)
        assertTrue(trial.body!!.contains("- 草稿") && trial.body!!.contains("on trial"))
        val verified = KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- 已核实的补充", trial = false))).byPackage("p.a")!!
        assertTrue(!verified.trial && verified.body!!.contains("- 已核实的补充"))
        // 自学补充的起草要看的是内置正文本身,不带补充
        assertEquals(KnowledgeStore(bundledA).byPackage("p.a")!!.body, KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- x", true))).builtIn("a"))
    }

    @Test fun loadNotesReadsAppsAndSites() {
        val dir = Files.createTempDirectory("personal").toFile()
        java.io.File(dir, "apps/wechat").mkdirs(); java.io.File(dir, "apps/wechat/NOTES.md").writeText("  群聊先看置顶 \n")
        java.io.File(dir, "sites/zhihu.com").mkdirs(); java.io.File(dir, "sites/zhihu.com/NOTES.md").writeText("登录用扫码")
        java.io.File(dir, "apps/empty").mkdirs(); java.io.File(dir, "apps/empty/NOTES.md").writeText(" ")
        java.io.File(dir, "apps/none").mkdirs()
        assertEquals(mapOf("wechat" to "群聊先看置顶", "zhihu.com" to "登录用扫码"), KnowledgeStore.loadNotes(dir))
        assertTrue(KnowledgeStore.loadNotes(java.io.File(dir, "missing")).isEmpty())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun matchTaskByAlias() {
        val hit = KnowledgeStore(bundled).matchTask("帮我在 weixin 上给小王发消息")
        assertEquals("wechat", hit.first().name)
    }

    @Test fun matchTaskUsesWordBoundariesForAscii() {
        assertTrue(KnowledgeStore(listOf(entry("mm", aliases = listOf("mm")))).matchTask("run command now").isEmpty())
    }

    @Test fun matchTaskByDomainAndBodyFirst() {
        val store = KnowledgeStore(listOf(
            entry("stub", "某站", domains = listOf("example.com"), body = null, surface = Surface.Web),
            entry("full", "某站", domains = listOf("example.com"), surface = Surface.Web),
        ))
        assertEquals(listOf("full", "stub"), store.matchTask("打开 https://www.example.com/a", 5).map { it.name })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun packageForDisplayName() {
        val store = KnowledgeStore(bundled)
        assertEquals("com.xingin.xhs", store.packageFor("小红书"))
        assertEquals("com.tencent.mm", store.packageFor("微信"))
        assertNull(store.packageFor("不存在的应用"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun appWithoutHandwrittenProfileUsesSkillBody() {
        val e = KnowledgeStore(bundled).byPackage("com.taobao.idlefish")
        assertNotNull(e); assertTrue(e!!.body!!.contains("二手"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun handwrittenProfileBodyComesFirst() {
        val body = KnowledgeStore(bundled).byPackage("com.tencent.mm")!!.body!!
        assertTrue(body.startsWith("## 是什么"))
        assertTrue(body.contains("## 界面"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun appAndSiteAreCrossLinked() {
        val store = KnowledgeStore(bundled)
        val app = store.byPackage("com.zhihu.android")!!
        val site = store.byDomain("www.zhihu.com")!!
        assertEquals(Surface.Android, app.surface); assertEquals(listOf("zhihu.com"), app.related)
        assertEquals(Surface.Web, site.surface); assertEquals(listOf("zhihu"), site.related)
        assertEquals("zhihu", site.service)
        // 任务开头同一服务只给一份
        assertEquals(1, store.matchTask("用知乎看今天的热榜", 5).count { it.service == "zhihu" })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun profileMergesStubAliases() {
        val e = KnowledgeStore(bundled).byPackage("com.xingin.xhs")!!
        assertNotNull(e.body); assertTrue("xhs" in e.aliases); assertEquals("android", e.surface.name.lowercase())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun genericAndNumericAliasesDoNotOverMatch() {
        val store = KnowledgeStore(bundled)
        assertTrue(store.matchTask("帮我设置一个闹钟", 5).none { it.name == "android-settings" })
        assertTrue(store.matchTask("付58元", 5).none { it.name == "58.com" })
        assertEquals("xiaohongshu", store.matchTask("打开小红书").first().name)
        assertTrue(store.matchTask("打开设置,报告安卓版本号", 5).any { it.name == "android-settings" })
    }

    @Test fun brandWordFollowedByAnotherAppNameDoesNotPickTheBrandsShopDoc() {
        val store = KnowledgeStore(bundled + listOf(
            entry("mi.com", "小米商城", domains = listOf("mi.com"), aliases = listOf("小米商城", "小米官网", "小米"), surface = Surface.Web),
            entry("market", "应用商店", pkgs = listOf("com.example.market"), aliases = listOf("应用商店")),
        ))
        val goal = "打开小米应用商店,搜索「哔哩哔哩」,告诉我评分"
        // 品牌词后面接着另一个 App 的名字(应用商店),说的是那个 App,不是品牌的商城
        assertTrue(store.matchTask(goal, 5).none { it.name == "mi.com" })
        assertTrue(store.matchTask(goal, 5, installed = listOf("com.example.market" to "应用商店")).none { it.name == "mi.com" })
        // 直接点名商城照常命中
        assertTrue(store.matchTask("小米商城上手环多少钱", 5).any { it.name == "mi.com" })
        assertTrue(store.matchTask("小米手机多少钱", 5).any { it.name == "mi.com" })
    }

    @Test fun installedLabelsAlsoCountAsAnotherAppName() {
        val store = KnowledgeStore(listOf(entry("brand", "某牌商城", aliases = listOf("某牌"), surface = Surface.Web)))
        assertTrue(store.matchTask("打开某牌乐园看看", 5).isNotEmpty())
        assertTrue(store.matchTask("打开某牌乐园看看", 5, installed = listOf("com.brand.fun" to "乐园")).isEmpty())
    }

    @Test fun installedAppsDocsComeFirst() {
        val store = KnowledgeStore(listOf(
            entry("a", "甲", pkgs = listOf("p.a"), aliases = listOf("购物助手甲")),
            entry("b", "乙乙", pkgs = listOf("p.b"), aliases = listOf("乙乙")),
        ))
        val text = "用乙乙比一下购物助手甲上的价格"
        assertEquals("a", store.matchTask(text, 1).single().name) // 命中词更长
        assertEquals("b", store.matchTask(text, 1, installed = listOf("p.b" to "乙乙")).single().name)
    }

    @Test fun notInstalledAppsDocsAreDroppedWhenInstalledListKnown() {
        // 0.7.2.5 补缺口荣耀 hhealth:荣耀上问「运动健康」拿到了小米运动健康的知识
        val store = KnowledgeStore(listOf(
            entry("mi-health", "小米运动健康", pkgs = listOf("com.mi.health"), aliases = listOf("运动健康")),
            entry("honor-health", "荣耀运动健康", pkgs = listOf("com.hihonor.health"), aliases = listOf("运动健康")),
            entry("site", "某站", aliases = listOf("运动健康"), surface = Surface.Web),
        ))
        val honor = listOf("com.hihonor.health" to "运动健康")
        val names = store.matchTask("打开运动健康看今天步数", 5, installed = honor, installedOnly = true).map { it.name }
        assertTrue("mi-health" !in names)
        assertTrue("honor-health" in names)
        assertTrue("site" in names) // 没有包名的条目照旧
        // 不知道装了什么、或不要求只给已装的(点名没装的 App 要看)时照旧都给
        assertTrue(store.matchTask("打开运动健康看今天步数", 5).any { it.name == "mi-health" })
        assertTrue(store.matchTask("打开运动健康看今天步数", 5, installed = honor).any { it.name == "mi-health" })
    }

    @Test fun linksComeFromTheIndex() {
        val loader = fixtureLoader(mapOf(appMd("demo", listOf("com.example.app"),
            extra = "links: [\"扫一扫 | someapp://scan\", \"活动页 | https://m.example.com/a | com.example.app\"]\n")))
        val e = KnowledgeStore(KnowledgeStore.loadBundled(loader)).byPackage("com.example.app")!!
        assertEquals(listOf(Link("扫一扫", "someapp://scan"), Link("活动页", "https://m.example.com/a", "com.example.app")), e.links)
        assertEquals("正文demo", e.body)
    }

    @Test fun bundledProfilesKeepTheirLinks() {
        // 内置说明书和技能索引合并后,说明书里的链接不丢(没有链接的为空列表)
        bundled.forEach { e -> e.links.forEach { assertNull(ai.xianhuang.agent.core.tool.LinkPolicy.check(null, it.uri, it.packageName)) } }
    }

    /** R5-5(U4):「银行卡」「哪家银行」里的「银行」说的不是银行 App;点名具体银行、「打开银行」照常命中。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bankAloneIsAGenericWord() {
        val store = KnowledgeStore(bundled)
        val zfb = store.matchTask("支付宝里我绑了几张银行卡，分别是哪家银行", 5)
        assertTrue(zfb.map { it.name }.toString(), zfb.any { it.name == "alipay" } && zfb.none { it.name == "china-banks" })
        assertTrue(store.matchTask("在招商银行里查一下信用卡账单", 5).any { it.name == "china-banks" })
        assertTrue(store.matchTask("打开银行看看余额", 5).any { it.name == "china-banks" })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun kl1KnowledgeMatchingFixes() {
        val store = KnowledgeStore(bundled)
        // 1. 「头条」加入泛词表:chrome-6「首页头条新闻」不误命中今日头条,明确「打开头条」照常命中
        assertTrue(store.matchTask("在 Chrome 打开百度看看首页头条新闻第一条是什么", 5).none { it.name == "toutiao" })
        assertTrue(store.matchTask("打开头条看今天的热榜", 5).any { it.name == "toutiao" })
        assertTrue(store.matchTask("在今日头条里看新闻", 5).any { it.name == "toutiao" })

        // 2. 忽略中英/中文间空格:「B 站」开局拿到 bilibili 知识;「QQ 浏览器」不误命中 QQ 聊天
        val bili = store.matchTask("在 B 站搜一下无线耳机评测", 5)
        assertTrue("B 站 should match bilibili", bili.any { it.name == "bilibili" })
        assertEquals("tv.danmaku.bili", store.packageFor("B 站"))
        assertTrue(
            "QQ 浏览器 must not match qq chat",
            store.matchTask("在 QQ 浏览器里搜索武汉天气", 5, installed = listOf("com.tencent.mtt" to "QQ浏览器")).none { it.name == "qq" },
        )

        // 3. 网址里命中的不算:www.12306.cn 不误命中铁路 12306 App
        val chrome2 = store.matchTask("在 Chrome 打开 www.12306.cn 查明天武汉到北京的车次", 5)
        assertTrue("chrome-2 should match chrome", chrome2.any { it.name == "chrome" })
        assertTrue("www.12306.cn must not match railway12306 app", chrome2.none { it.name == "railway12306" })
        assertTrue("直接点名 12306 照常命中", store.matchTask("在 12306 查明天武汉到北京的火车票", 5).any { it.name == "railway12306" })

        // 4. App 知识和站点知识去重:豆瓣只给一份(内置已关联,且未关联的合成条目也跨面去重)
        val doubanHits = store.matchTask("在豆瓣查一下肖申克的救赎评分", 5, installed = listOf("com.douban.frodo" to "豆瓣"))
        assertEquals(1, doubanHits.count { it.display == "豆瓣" })
        assertEquals("douban", doubanHits.first().name)
        val unlinked = KnowledgeStore(listOf(
            entry("douban", "豆瓣", pkgs = listOf("com.douban.frodo"), aliases = listOf("豆瓣"), surface = Surface.Android),
            entry("douban.com", "豆瓣", domains = listOf("douban.com"), aliases = listOf("豆瓣"), surface = Surface.Web),
        ))
        assertEquals(1, unlinked.matchTask("在豆瓣看影评", 5, installed = listOf("com.douban.frodo" to "豆瓣")).size)
    }
}
