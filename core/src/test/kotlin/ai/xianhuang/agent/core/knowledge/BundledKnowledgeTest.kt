package ai.xianhuang.agent.core.knowledge

import ai.xianhuang.agent.core.agent.KNOWLEDGE_BODY_LIMIT
import ai.xianhuang.agent.core.agent.TokenEstimate
import ai.xianhuang.agent.core.agent.KNOWLEDGE_TRUNCATED_HINT
import ai.xianhuang.agent.core.agent.clipKnowledge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.xianhuang.agent.core.agent.GuideRecommender
import ai.xianhuang.agent.core.cap.sandbox.FakeSandbox
import ai.xianhuang.agent.core.tool.FakeScreen
import java.io.File
import ai.xianhuang.agent.core.assembly.toolDispatcher

/** 随 App 打包的知识与技能:构建期校验在测试里再跑一遍,并核对运行时读到的内容。 */
class BundledKnowledgeTest {
    private val bundled by lazy { KnowledgeStore.loadBundled() }
    private val catalog by lazy { GuideCatalog.loadBundled() }
    private val resources = File("src/main/resources")

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledTreesPassValidationAndIndexIsCurrent() {
        val r = KnowledgeIndex.build(resources)
        assertTrue(r.errors.joinToString("\n"), r.errors.isEmpty())
        assertEquals(mapOf("app" to 107, "site" to 18, "skill" to 98), r.entries.groupingBy { it.kind }.eachCount())
        // 类路径上的索引就是按当前文件生成的那份
        assertEquals(r.entries, catalog.rows)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun sitePaceFollowsTheSiteKnowledge() {
        assertEquals("careful", catalog.sitePace("www.zhipin.com"))
        assertEquals(null, catalog.sitePace("example.com"))
    }

    // App 的 pace 按包名查 App 知识:限制浏览快慢的那几个内置 App 是 careful,别的没有说法
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun appPaceFollowsTheAppKnowledgeByPackage() {
        val careful = listOf("xiaohongshu", "wechat", "douyin", "kuaishou", "weibo", "boss-zhipin", "xianyu", "taobao")
        val apps = catalog.rows.filter { it.kind == KnowledgeIndex.APP }
        for (name in careful) {
            val row = apps.single { it.name == name }
            row.packages.forEach { assertEquals(name, "careful", catalog.appPace(it)) }
        }
        apps.filter { it.name !in careful }.flatMap { it.packages }.forEach { assertEquals(it, null, catalog.appPace(it)) }
        assertEquals(null, catalog.appPace("com.example.unknown"))
        // carefulApps 给设置里按应用操作节奏列表当初始内容:恰好是这些 App 的全部包名
        val carefulPkgs = careful.mapNotNull { n -> apps.singleOrNull { it.name == n } }.flatMap { it.packages }.sorted()
        assertEquals(carefulPkgs, catalog.carefulApps())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun everyEntryHasABody() {
        assertEquals(125, bundled.size)
        assertTrue(bundled.all { !it.body.isNullOrBlank() && it.body!!.length <= KnowledgeIndex.BODY_LIMIT })
        assertTrue(bundled.map { it.name }.containsAll(listOf("wechat", "xianyu", "android-settings", "zhihu.com", "weixin.sogou.com")))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun onlyDocumentsAndManifestListedScripts() {
        val roots = listOf("knowledge/apps", "knowledge/sites", "skills").map { File(resources, it) }
        val others = roots.flatMap { r -> r.walkTopDown().filter { it.isFile && it.extension !in setOf("md", "json") }.toList() }
        assertTrue(others.toString(), others.all { it.parentFile.name == "scripts" && File(it.parentFile, "manifest.json").isFile })
        // 英文副本不再随 App 打包
        assertTrue(roots.none { r -> r.walkTopDown().any { it.name.endsWith(".en.md") } })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun aliasMapsToItsOwnPackage() {
        val store = KnowledgeStore(bundled)
        assertEquals("com.taobao.idlefish", store.packageFor("闲鱼"))
        assertEquals("com.tencent.mm", store.packageFor("微信"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun rolloutAppsMapToTheirOwnPackages() {
        // eval068 hongguo-drama-top:红果是 com.phoenix.read,找不到时进了一嗨;番茄小说是 com.dragon.read
        val store = KnowledgeStore(bundled)
        assertEquals("com.phoenix.read", store.packageFor("红果免费短剧"))
        assertEquals("com.dragon.read", store.packageFor("番茄小说"))
        assertEquals("com.zui.deskclock", store.packageFor("联想时钟"))
        assertEquals("com.miui.calculator", store.packageFor("小米计算器"))
        val calc = bundled.single { it.name == "mi-calculator" }.body!!
        assertTrue("一个键一个键" in calc)
        val taobao = bundled.single { it.name == "taobao" }.body!!
        assertTrue("先点选一个款式" in taobao)
        val settings = bundled.single { it.name == "android-settings" }.body!!
        assertTrue(settings.length <= 1_500)
    }

    @Test fun longBodyTruncatedWithHint() {
        // 上限按 token:截后连同截断说明不超过上限,且几乎用满
        val clipped = clipKnowledge("字".repeat(KNOWLEDGE_BODY_LIMIT * 2))
        assertTrue(clipped.startsWith("字".repeat(KNOWLEDGE_BODY_LIMIT)))
        assertTrue(clipped.endsWith("\n" + KNOWLEDGE_TRUNCATED_HINT))
        assertTrue("${TokenEstimate.of(clipped)}", TokenEstimate.of(clipped) in KNOWLEDGE_BODY_LIMIT - 5..KNOWLEDGE_BODY_LIMIT)
        assertEquals("短", clipKnowledge("短"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun findSkillsMatchesTaskSkill() {
        val hits = catalog.find("发消息")
        assertTrue(hits.size <= 10)
        assertTrue(hits.any { it.kind == "skill" && it.name == "messaging" })
        assertTrue(catalog.find("微信", kind = "app").all { it.kind == "app" })
        assertTrue("wechat" in catalog.items.single { it.kind == "skill" && it.name == "messaging" }.apps)
        assertTrue("zhihu.com" in catalog.items.single { it.kind == "skill" && it.name == "info-research" }.sites)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun skillViewReturnsAttachment() {
        val v = catalog.view("site:weixin.sogou.com", "references/article-links.md") as GuideView.Found
        assertEquals("references/article-links.md", v.file)
        assertTrue(v.content.isNotBlank() && !v.truncated)
        val app = catalog.view("wechat") as GuideView.Found
        assertEquals("APP.md", app.file)
        assertTrue(app.content.contains("微信"))
        assertTrue(app.content.startsWith(UNAVAILABLE_TOOLS_NOTE + "\n"))
        assertFalse(app.content.contains("\n---\n"))
        val site = catalog.view("site:weixin.sogou.com") as GuideView.Found
        assertTrue("references/article-links.md" in site.info.files)
        assertTrue((catalog.view("weixin.sogou.com", "references/article-links.md") as GuideView.Found).content.isNotBlank())
        assertEquals("SKILL.md", (catalog.view("skill:messaging") as GuideView.Found).file)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun onlyAppSiteAndSkillKindsAnywhere() {
        assertEquals(setOf("app", "site", "skill"), catalog.rows.map { it.kind }.toSet())
        val defs = toolDispatcher(FakeScreen(), skills = catalog, sandbox = FakeSandbox()).definitions().joinToString("\n")
        val index = File(GuideCatalog::class.java.classLoader.getResource(KnowledgeIndex.RESOURCE)!!.toURI()).readText()
        val lines = GuideRecommender.index(catalog, "帮我回消息,顺便查下天气").orEmpty()
        for (text in listOf(defs, index, lines)) for (old in listOf("domain:", "domains/", "domain/", "\"domain\"", "device:", "devices/", "\"base\"")) {
            assertFalse("found $old", text.contains(old))
        }
        assertTrue(lines.contains("- skill:"))
        assertTrue(catalog.scriptFiles().keys.all { it.substringBefore('/') in setOf("apps", "sites", "skills") })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun skillViewUnknownIsError() {
        assertEquals("skill_not_found", (catalog.view("nope-nothing") as GuideView.Failed).error)
        assertEquals("skill_not_found", (catalog.view("site:wechat") as GuideView.Failed).error)
        assertEquals("file_not_found", (catalog.view("app:wechat", "../x.md") as GuideView.Failed).error)
    }

    @Test fun skillsAreNeverInjectedByTaskMatch() {
        val hit = KnowledgeStore(bundled).matchTask("帮我发微信", 10)
        assertTrue(hit.all { e -> catalog.items.any { it.kind in setOf("app", "site") && it.name == e.name } })
    }

    // 1117:淘宝领红包/优惠券大窗的说法在淘宝知识和通用弹窗提示里都有:关掉、不领取
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun taobaoRedPacketPopupIsClosedNotClaimed() {
        val taobao = bundled.single { it.name == "taobao" }.body!!
        assertTrue(taobao, taobao.contains("2元红包") && taobao.contains("关掉") && taobao.contains("不要点「领取」"))
        val popup = ai.xianhuang.agent.core.prompt.Feedback["barrier.popup"]
        assertTrue(popup, popup.contains("红包") && popup.contains("do not tap its claim button"))
    }

    // 1117 实机:子任务拿到了淘宝搜索链接却仍先开 App 再手动搜;比价子任务的说明里点明先用链接直达搜索结果
    @Test fun comparisonChildIsToldToStartFromTheSearchLink() {
        val c = ai.xianhuang.agent.core.prompt.Feedback.format("phone.comparison_context", "package" to "com.taobao.taobao", "question" to "q", "userWords" to "w", "intent" to "compare")
        assertTrue(c, c.contains("search link with {keyword}") && c.contains("phone_open_link"))
    }

    // 0.7.0.1 g2-B3 Note 13R:抖音首页「上滑查看更多视频」新手引导盖着时点搜索没反应,模型反复点了 5 次后转人工
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun douyinSwipeGuideIsDismissedBeforeSearch() {
        val douyin = bundled.single { it.name == "douyin" }.body!!
        assertTrue(douyin, douyin.contains("上滑查看更多视频") && douyin.contains("往上滑一次") && douyin.contains("不要反复点搜索"))
    }
}
