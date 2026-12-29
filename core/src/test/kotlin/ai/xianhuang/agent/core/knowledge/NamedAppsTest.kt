package ai.xianhuang.agent.core.knowledge

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.ContextBuilder
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.tool.FakeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// 0.6.11 回归第 13 条:点名的 App 没装,动手前就说、问换不换,不自己换
class NamedAppsTest {
    private fun app(name: String, display: String, pkg: String, desc: String, vararg aliases: String) =
        KnowledgeEntry(name, display, Surface.Android, listOf(pkg), emptyList(), aliases.toList() + display, null, desc, "正文$display")

    private val store = KnowledgeStore(listOf(
        app("baidu-map", "百度地图", "com.baidu.BaiduMap", "地图导航、公交地铁、打车、周边搜索", "百度导航"),
        app("amap", "高德地图", "com.autonavi.minimap", "地图、搜地点、路线规划、导航、打车", "高德"),
        app("caocao", "曹操出行", "cn.caocaokeji.user", "网约车:专车、快车、预约用车、包车"),
        app("google-maps", "Google 地图", "com.google.android.apps.maps", "境外地图导航、地点评价、营业时间", "谷歌地图"),
        app("wechat", "微信", "com.tencent.mm", "聊天、朋友圈、支付"),
    ))
    private val installed = listOf("com.autonavi.minimap" to "高德地图", "com.tencent.mm" to "微信", "com.sdu.didi.psnger" to "滴滴出行")

    @Test fun namedButMissingIsReportedWithAlternatives() {
        val m = NamedApps.missing("用百度地图打车去中山公园", store, installed).single()
        assertEquals("baidu-map", m.entry.name)
        assertEquals(listOf("高德地图"), m.alternatives)
    }

    // 按用途挑:只装了 Google 地图时「用百度打车」不能给出 Google 地图(它是地图,不会叫车)
    @Test fun alternativesMustDoWhatTheTaskAsks() {
        val onlyGoogle = listOf("com.google.android.apps.maps" to "Google 地图", "com.tencent.mm" to "微信")
        val m = NamedApps.missing("用百度地图打车去中山公园", store, onlyGoogle).single()
        assertEquals(emptyList<String>(), m.alternatives)
        // 能叫车的(描述写「网约车」的曹操出行、写「打车」的高德)才给
        val withRide = onlyGoogle + ("cn.caocaokeji.user" to "曹操出行") + ("com.autonavi.minimap" to "高德地图")
        assertEquals(listOf("曹操出行", "高德地图"), NamedApps.missing("用百度地图打车去中山公园", store, withRide).single().alternatives)
        // 原话没点用途:同类就行
        assertEquals(listOf("Google 地图", "曹操出行", "高德地图"), NamedApps.missing("打开百度地图", store, withRide).single().alternatives)
    }

    @Test fun installedOrUnnamedOrUnknownListIsNotReported() {
        assertTrue(NamedApps.missing("用高德打车去中山公园", store, installed).isEmpty())
        assertTrue(NamedApps.missing("打车去中山公园", store, installed).isEmpty())
        // 读不到已装列表时不判,免得误报
        assertTrue(NamedApps.missing("用百度地图打车去中山公园", store, emptyList()).isEmpty())
        // 包名不同、显示名一样的分身/其它渠道版算装了
        assertTrue(NamedApps.missing("用百度地图打车", store, installed + ("com.baidu.BaiduMap.clone" to "百度地图")).isEmpty())
    }

    // 内置知识:常用打车 App 都认得,「用滴滴叫个车」没装滴滴就报,替代只给能叫车的
    private val bundled by lazy { KnowledgeStore(KnowledgeStore.loadBundled()) }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledDidiNamedButMissing() {
        val phone = listOf("com.autonavi.minimap" to "高德地图", "com.google.android.apps.maps" to "Google 地图", "com.tencent.mm" to "微信")
        for (task in listOf("用滴滴叫个车", "用滴滴打车去公司", "打开滴滴出行叫车")) {
            val m = NamedApps.missing(task, bundled, phone).single()
            assertEquals(task, "didi", m.entry.name)
            assertEquals(task, listOf("com.sdu.didi.psnger"), m.entry.packages)
            // 高德写了打车,算;Google 地图、微信不会叫车,不算
            assertEquals(task, listOf("高德地图"), m.alternatives)
        }
        // 装了滴滴就不报
        assertTrue(NamedApps.missing("用滴滴叫个车", bundled, phone + ("com.sdu.didi.psnger" to "滴滴出行")).isEmpty())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledRideAppsAreKnownAndOfferEachOther() {
        val store = bundled
        assertEquals("com.sdu.didi.psnger", store.packageFor("滴滴打车"))
        assertEquals("com.huaxiaozhu.rider", store.packageFor("花小猪"))
        assertEquals("com.t3go.passenger", store.packageFor("T3出行"))
        assertEquals("cn.caocaokeji.user", store.packageFor("曹操出行"))
        assertEquals("com.autonavi.minimap", store.packageFor("高德打车"))
        assertEquals("com.sankuai.meituan", store.packageFor("美团打车"))
        val phone = listOf("com.huaxiaozhu.rider" to "花小猪打车", "com.t3go.passenger" to "T3出行", "com.sankuai.meituan" to "美团",
            "com.google.android.apps.maps" to "Google 地图")
        val m = NamedApps.missing("用滴滴叫个车", store, phone).single()
        assertEquals("didi", m.entry.name)
        assertEquals(listOf("花小猪打车", "T3出行", "美团"), m.alternatives)
        // 点名花小猪 / T3 没装,滴滴、高德能顶上
        val other = listOf("com.sdu.didi.psnger" to "滴滴出行", "com.autonavi.minimap" to "高德地图", "com.tencent.mm" to "微信")
        val hxz = NamedApps.missing("用花小猪打车回家", store, other).single()
        assertEquals("huaxiaozhu", hxz.entry.name)
        assertEquals(listOf("滴滴出行", "高德地图"), hxz.alternatives)
        val t3 = NamedApps.missing("用T3出行叫个车", store, other).single()
        assertEquals("t3go", t3.entry.name)
        assertEquals(listOf("滴滴出行", "高德地图"), t3.alternatives)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun embeddedRideServicesDoNotCountAsInstalledStandaloneApps() {
        val phone = listOf("com.autonavi.minimap" to "高德地图", "com.sankuai.meituan" to "美团")
        assertTrue(NamedApps.missing("用高德打车", bundled, phone).isEmpty())
        assertTrue(NamedApps.missing("用美团打车", bundled, phone).isEmpty())
        for (name in listOf("滴滴", "花小猪", "T3出行", "曹操出行")) {
            val missing = NamedApps.missing("用${name}叫个车", bundled, phone).single()
            assertEquals(listOf("高德地图", "美团"), missing.alternatives)
        }
        assertEquals(null, bundled.byPackage("com.sankuai.meituan.taxi"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun missingDidiNoticeIsInjectedBeforeModelActs() {
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("滴滴出行没装,要换成高德地图吗?"))
        kotlinx.coroutines.runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen()), "B", knowledge = bundled,
                installedApps = { listOf("com.autonavi.minimap" to "高德地图") }).run("用滴滴叫个车")
        }
        val notice = model.requests.first().single { ContextBuilder.sourceOf(it) == "named_app_missing" }
        val body = ContextBuilder.bodyOf(notice).orEmpty()
        assertTrue(body, "滴滴出行" in body && "高德地图" in body && "used after the user picks it" in body && "Do not switch" !in body)
    }

    @Test fun loopTellsModelBeforeItActs() {
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("百度地图没装,要换成高德地图吗?"))
        kotlinx.coroutines.runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen()), "B", knowledge = store, installedApps = { installed }).run("用百度地图打车去中山公园")
        }
        val notices = model.requests.first().filter { ContextBuilder.sourceOf(it) == "named_app_missing" }.map { ContextBuilder.bodyOf(it) }
        val n = notices.single().orEmpty()
        assertTrue(n, "百度地图" in n && "高德地图" in n && "used after the user picks it" in n && "Do not switch" !in n)
        // 装了就不提
        val ok = FakeModel(ai.xianhuang.agent.core.testing.answerReply("好"))
        kotlinx.coroutines.runBlocking {
            AgentLoop(ok, toolDispatcher(FakeScreen()), "B", knowledge = store, installedApps = { installed }).run("用高德打车去中山公园")
        }
        assertTrue(ok.requests.first().none { ContextBuilder.sourceOf(it) == "named_app_missing" })
    }

    // ---------- 0.7.3 C-10: 荣耀运动健康不误报 named_app_missing: mi-health; 点名小米运动健康仍报缺包 ----------

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun honorHealthNeverFiresMiHealthMissingWhileExplicitXiaomiHealthDoes() {
        val honorPhone = listOf(
            "com.hihonor.health" to "运动健康",
            "com.tencent.mm" to "微信",
        )
        // 1. 荣耀手机上问荣耀运动健康 / 运动健康 / 手环(含原话二次出现「运动健康」),绝不误报 mi-health 缺包
        for (task in listOf(
            "在荣耀运动健康里看看我昨晚睡了多久",
            "打开荣耀运动健康，在运动健康里查我今天走了多少步",
            "打开运动健康看看手环记录的心率",
            "看看手环里昨晚的睡眠数据",
        )) {
            assertTrue(task, NamedApps.missing(task, bundled, honorPhone).isEmpty())
        }
        // 即使在合成知识库里未安装条目仍带通用别名「运动健康」,installedOnly 覆盖逻辑也必须抑制误报
        val legacyStore = KnowledgeStore(listOf(
            app("mi-health", "小米运动健康", "com.mi.health", "运动健康、手环手表数据:步数、睡眠、心率", "小米运动", "运动健康", "手环"),
            app("honor-health", "荣耀运动健康", "com.hihonor.health", "荣耀手表手环数据和经期记录", "荣耀健康", "荣耀运动健康"),
        ))
        assertTrue(
            NamedApps.missing("在荣耀运动健康里看看我昨晚睡了多久，打开运动健康看步数", legacyStore, honorPhone).isEmpty(),
        )

        // 2. 反例: 荣耀手机上明确点名「小米运动健康」或「小米运动」且未安装 com.mi.health,必须正常报缺包 mi-health
        for (task in listOf("打开小米运动健康看看今天步数", "用小米运动看昨晚睡眠")) {
            val missing = NamedApps.missing(task, bundled, honorPhone).single()
            assertEquals(task, "mi-health", missing.entry.name)
            assertEquals(task, listOf("com.mi.health"), missing.entry.packages)
        }
    }

    @Test fun kl1QqBrowserDoesNotReportQqMissingAndSpacedBiliMatchesInstalled() {
        val phone = listOf(
            "com.tencent.mtt" to "QQ 浏览器",
            "tv.danmaku.bili" to "哔哩哔哩",
            "com.android.chrome" to "Chrome",
        )
        assertTrue(NamedApps.missing("在 QQ 浏览器搜索今天天气", bundled, phone).isEmpty())
        assertTrue(NamedApps.missing("在 B 站搜一下游戏评测", bundled, phone).isEmpty())
        assertTrue(NamedApps.missing("在 Chrome 打开 www.12306.cn 查车次", bundled, phone).isEmpty())
    }
}
