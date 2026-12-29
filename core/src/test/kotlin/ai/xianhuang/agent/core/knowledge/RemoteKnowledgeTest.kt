package ai.xianhuang.agent.core.knowledge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteKnowledgeTest {
    private fun app(
        name: String = "taobao",
        packages: String = "[\"com.taobao.taobao\"]",
        links: String? = null,
        body: String = "## 界面\n- 下发版:首页顶部是搜索框。",
        extra: String = "",
        description: String = "网购、比价、看订单与物流",
    ) = buildString {
        append("---\nname: $name\ndisplay: 淘宝\npackages: $packages\naliases: [\"淘宝\"]\nopen: 淘宝\n")
        append("description: $description\n")
        if (links != null) append("links: $links\n")
        append(extra)
        append("---\n").append(body)
    }

    private fun bundle(vararg entries: Map<String, Any?>, format: Int = 1, revision: Int = 7): String = Json.encodeToString(
        kotlinx.serialization.json.JsonObject.serializer(),
        buildJsonObject {
            put("format", format); put("revision", revision); put("updated", "2026-12-20")
            put("entries", buildJsonArray {
                entries.forEach { e ->
                    add(buildJsonObject {
                        e.forEach { (k, v) -> when (v) { is Int -> put(k, v); is String -> put(k, v); null -> {} } }
                    })
                }
            })
        },
    )

    private fun entry(text: String, name: String = "taobao", revision: Int = 2, minClient: String? = null, appVersions: String? = null, kind: String = "app") =
        mapOf("kind" to kind, "name" to name, "revision" to revision, "minClient" to minClient, "appVersions" to appVersions, "text" to text)

    @Test fun parsesAppEntry() {
        val b = RemoteKnowledge.parse(bundle(entry(app(links = "[\"搜索 | taobao://s.taobao.com/search?q={keyword} | com.taobao.taobao\"]"))))!!
        assertEquals(7, b.revision)
        assertEquals(emptyList<String>(), b.problems)
        val d = b.docs.single()
        assertEquals("taobao", d.name)
        assertEquals(2, d.revision)
        assertEquals(RemoteKnowledge.FIRST_CLIENT, d.minClient)
        assertEquals("淘宝", d.entry.display)
        assertEquals(listOf("com.taobao.taobao"), d.entry.packages)
        assertEquals(Link("搜索", "taobao://s.taobao.com/search?q={keyword}", "com.taobao.taobao"), d.entry.links.single())
        assertTrue(d.entry.body!!.startsWith("## 界面"))
        assertEquals("app", d.header.kind)
    }

    @Test fun wholeResponseRejectedWhenUnreadable() {
        assertNull(RemoteKnowledge.parse("not json"))
        assertNull(RemoteKnowledge.parse("[]"))
        assertNull(RemoteKnowledge.parse(bundle(entry(app()), format = 2)))
        assertNull(RemoteKnowledge.parse("{\"format\":1,\"entries\":{}}"))
        val many = (0..RemoteKnowledge.MAX_ENTRIES).map { entry(app(name = "a$it"), name = "a$it") }.toTypedArray()
        assertNull(RemoteKnowledge.parse(bundle(*many)))
        assertNull(RemoteKnowledge.parse(" ".repeat(RemoteKnowledge.MAX_BYTES + 1)))
    }

    @Test fun emptyEntriesIsValid() {
        val b = RemoteKnowledge.parse("{\"format\":1,\"revision\":3,\"entries\":[]}")!!
        assertEquals(0, b.docs.size)
    }

    @Test fun otherKindsAreSkippedNotErrors() {
        val b = RemoteKnowledge.parse(bundle(entry("---\nname: x.com\n---\nbody", name = "x.com", kind = "site"), entry(app())))!!
        assertEquals(listOf("taobao"), b.docs.map { it.name })
        assertEquals(emptyList<String>(), b.problems)
    }

    @Test fun badEntryDroppedOthersKept() {
        val b = RemoteKnowledge.parse(bundle(
            entry(app(name = "jd"), name = "jd", revision = 0),
            entry(app(name = "pdd"), name = "pinduoduo"),
            entry(app(extra = "level: scenario\n")),
            entry(app(name = "meituan", body = "x".repeat(KnowledgeIndex.BODY_LIMIT + 1)), name = "meituan"),
            entry(app(name = "ok-app"), name = "ok-app"),
            entry(app(name = "ok-app"), name = "ok-app"),
        ))!!
        assertEquals(listOf("ok-app"), b.docs.map { it.name })
        assertEquals(5, b.problems.size)
    }

    @Test fun requiredFieldsAndLimits() {
        fun bad(text: String, vararg more: Pair<String, Any?>) =
            RemoteKnowledge.parse(bundle(entry(text) + more.toMap()))!!.docs.isEmpty()
        assertTrue(bad(app(packages = "[]")))
        assertTrue(bad(app(packages = "[\"not a package\"]")))
        assertTrue(bad(app(description = "长".repeat(KnowledgeIndex.DESCRIPTION_LIMIT + 1))))
        assertTrue(bad(app(body = "  ")))
        assertTrue(bad(app(extra = "pace: fast\n")))
        assertTrue(bad(app().replace("open: 淘宝\n", "")))
        assertTrue(bad(app().replace("display: 淘宝\n", "")))
        assertTrue(bad("没有头部"))
        assertTrue(bad(app(), "minClient" to "最新"))
        assertTrue(bad(app(), "appVersions" to "9-1"))
        assertTrue(bad(app(extra = "sites: [\"" + "y".repeat(RemoteKnowledge.MAX_TEXT) + "\"]\n")))
        assertFalse(bad(app(extra = "pace: careful\n")))
    }

    @Test fun anyBadLinkDropsWholeEntry() {
        fun usable(link: String) = RemoteKnowledge.parse(bundle(entry(app(links = "[\"$link\"]"))))!!.docs.isNotEmpty()
        assertTrue(usable("搜索 | taobao://s.taobao.com/search?q={keyword} | com.taobao.taobao"))
        assertTrue(usable("订单 | https://h5.m.taobao.com/mlapp/olist.html | com.taobao.taobao"))
        // 没写包名、包名不是这份知识的
        assertFalse(usable("搜索 | taobao://s.taobao.com/search"))
        assertFalse(usable("搜索 | taobao://s.taobao.com/search | com.jingdong.app.mall"))
        // open_link 本来就不收的
        assertFalse(usable("x | intent://pay#Intent;end | com.taobao.taobao"))
        assertFalse(usable("x | javascript:alert(1) | com.taobao.taobao"))
        // 收付款、安装、通话短信
        assertFalse(usable("付 | alipays://platformapi/startapp?appId=20000056 | com.taobao.taobao"))
        assertFalse(usable("付 | weixin://wap/pay?x=1 | com.taobao.taobao"))
        assertFalse(usable("付 | https://h5.m.taobao.com/cashier/index.html | com.taobao.taobao"))
        assertFalse(usable("付 | taobao://trade/pay?id=1 | com.taobao.taobao"))
        assertFalse(usable("装 | market://details?id=com.evil | com.taobao.taobao"))
        assertFalse(usable("装 | https://cdn.example.com/a.apk | com.taobao.taobao"))
        assertFalse(usable("电话 | tel:10086 | com.taobao.taobao"))
        assertFalse(usable("短信 | sms:10086 | com.taobao.taobao"))
        assertFalse(usable("长 | taobao://s.taobao.com/" + "a".repeat(RemoteKnowledge.MAX_LINK_URI) + " | com.taobao.taobao"))
        // 一条好一条坏:整份不用
        assertFalse(usable("搜索 | taobao://s.taobao.com/search?q={keyword} | com.taobao.taobao\", \"付 | alipays://x | com.taobao.taobao"))
        val tooMany = (0..RemoteKnowledge.MAX_LINKS).joinToString("\", \"") { "p$it | taobao://p/$it | com.taobao.taobao" }
        assertFalse(usable(tooMany))
    }

    @Test fun paymentWordsFollowTheServerRule() {
        for (u in listOf("x://h/cashier", "x://h/a?step=checkout", "x://h/pay", "x://h/payment/1", "x://h/tradepay",
            "https://render.alipay.com/p/s", "x://wxpay/x", "x://h/paypal", "x://h/a?to=payNow", "x://h/gateway.do?x=1")) {
            assertTrue(u, RemoteKnowledge.payLike(u))
        }
        for (u in listOf("taobao://s.taobao.com/search?q={keyword}", "x://h/display", "x://h/trade/list", "x://h/repayment-plan")) {
            assertFalse(u, RemoteKnowledge.payLike(u))
        }
    }

    @Test fun bundledLinksPassTheServedRules() {
        // 包里现有的跳转链接照搬到服务端也要能收,否则服务端改一份已有知识时链接会让整份失效
        val rows = GuideCatalog.loadBundled().rows.filter { it.kind == KnowledgeIndex.APP }
        val bad = rows.flatMap { r ->
            r.links.mapNotNull { raw ->
                val p = raw.split('|').map(String::trim)
                val l = Link(p[0], p[1], p.getOrNull(2))
                RemoteKnowledge.linkProblem(l, r.packages)?.let { "${r.name}: ${l.uri} $it" }
            }
        }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun revisionMustBeNewerThanBundle() {
        val d = RemoteKnowledge.parse(bundle(entry(app(), revision = 5)))!!.docs.single()
        val none: (String) -> Long? = { null }
        assertTrue(RemoteKnowledge.applicable(d, 4, "0.7.3.7", none))
        assertFalse(RemoteKnowledge.applicable(d, 5, "0.7.3.7", none))
        assertFalse(RemoteKnowledge.applicable(d, 9, "0.7.3.7", none))
    }

    @Test fun minClientComparesWithoutChannelSuffix() {
        val d = RemoteKnowledge.parse(bundle(entry(app(), minClient = "0.7.3.9")))!!.docs.single()
        val none: (String) -> Long? = { null }
        assertFalse(RemoteKnowledge.applicable(d, 1, "0.7.3.7", none))
        assertTrue(RemoteKnowledge.applicable(d, 1, "0.7.3.9", none))
        assertTrue(RemoteKnowledge.applicable(d, 1, "0.7.3.10-oppo", none))
        assertTrue(RemoteKnowledge.applicable(d, 1, "0.7.4", none))
        assertFalse(RemoteKnowledge.applicable(d, 1, "0.7.3.8-mi", none))
        assertTrue(RemoteKnowledge.atLeast("0.7.3.7-oppo", "0.7.3.7"))
    }

    @Test fun appVersionRangeNeedsKnownInstalledVersion() {
        val d = RemoteKnowledge.parse(bundle(entry(app(), appVersions = "1900-")))!!.docs.single()
        assertTrue(RemoteKnowledge.applicable(d, 1, "0.7.3.7") { if (it == "com.taobao.taobao") 1950L else null })
        assertFalse(RemoteKnowledge.applicable(d, 1, "0.7.3.7") { 1800L })
        assertFalse(RemoteKnowledge.applicable(d, 1, "0.7.3.7") { null })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun overlayReplacesByNameAndAppendsNew() {
        val bundled = KnowledgeStore.loadBundled()
        val b = RemoteKnowledge.parse(bundle(
            entry(app()),
            entry(app(name = "new-app", packages = "[\"com.example.newapp\"]"), name = "new-app"),
        ))!!
        val merged = RemoteKnowledge.overlay(bundled, b.docs)
        assertEquals(bundled.size + 1, merged.size)
        val taobao = merged.single { it.name == "taobao" && it.surface == Surface.Android }
        assertTrue(taobao.body!!.contains("下发版"))
        assertEquals(bundled.indexOfFirst { it.name == "taobao" }, merged.indexOf(taobao))
        assertEquals("new-app", merged.last().name)
        // 站点同名的不动
        assertEquals(bundled.filter { it.surface == Surface.Web }, merged.filter { it.surface == Surface.Web })
        assertTrue(RemoteKnowledge.overlay(bundled, emptyList()) === bundled)
        assertEquals("rev=7 apps=taobao@2,new-app@2", RemoteKnowledge.note(b, b.docs))
        assertNull(RemoteKnowledge.note(b, emptyList()))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun catalogOverlayReadsServedBodyKeepsBundledFlag() {
        val base = GuideCatalog.loadBundled()
        val b = RemoteKnowledge.parse(bundle(
            entry(app(extra = "pace: careful\n")),
            entry(app(name = "new-app", packages = "[\"com.example.newapp\"]"), name = "new-app"),
        ))!!
        val c = GuideCatalog.withRemote(base, b.docs)
        val taobao = c.items.single { it.kind == "app" && it.name == "taobao" }
        assertTrue(c.fullText(taobao)!!.contains("下发版"))
        val view = c.view("app:taobao") as GuideView.Found
        assertTrue(view.content.contains("下发版"))
        assertNotNull(c.items.singleOrNull { it.name == "new-app" })
        assertEquals("careful", c.appPace("com.example.newapp") ?: c.appPace("com.taobao.taobao"))
        assertTrue(c.isBundled("app", "taobao"))
        assertFalse(c.isBundled("app", "new-app"))
        // 包里那份不受影响
        assertFalse(base.fullText(base.items.single { it.kind == "app" && it.name == "taobao" })!!.contains("下发版"))
        assertTrue(GuideCatalog.withRemote(base, emptyList()) === base)
    }

    @Test fun bundledRevisionIsReadFromResources() {
        assertTrue(RemoteKnowledge.bundledRevision() >= 1)
        assertEquals(0, RemoteKnowledge.bundledRevision(ClassLoader.getPlatformClassLoader()))
    }

}
