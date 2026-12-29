package ai.xianhuang.agent.core.cap.phone.pagerule

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置规则在真机运行记录里截下来的弹窗界面树(`page-rules/dumps/`,只留弹窗那一块的文字、资源名、类名、可点和位置)上回放:
 * 点的是规则该点的那个关闭类按钮,不是旁边的「立即安装 / 立即更新 / 快速开启定位 / 微信登录」。
 */
class RecordedPopupDumpTest {
    private val set = PageRuleSet.bundled()

    private fun load(name: String): JsonObject = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/page-rules/dumps/$name.json")!!.use { it.readBytes().toString(Charsets.UTF_8) },
    ) as JsonObject

    private fun build(o: JsonObject): FakeNode {
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        val kids = (o["kids"] as? JsonArray).orEmpty().map { build(it as JsonObject) }
        val b = (o["bounds"] as? JsonArray)?.map { (it as JsonPrimitive).int }?.toIntArray()
        return FakeNode(s("text"), s("desc"), s("vid"), s("cls"), (o["click"] as? JsonPrimitive)?.booleanOrNull ?: false, b, *kids.toTypedArray())
    }

    private fun replay(name: String) {
        val fx = load(name)
        val pkg = (fx["package"] as JsonPrimitive).content
        val e = PageRuleEngine({ set }, { it.enabled }, { 50_000L })
        e.onPage(pkg, null)
        val out = e.scan(build(fx["root"] as JsonObject), (fx["gridWidth"] as JsonPrimitive).int)
        assertTrue("$name: $out", out is PageRuleEngine.Outcome.Click)
        val hit = (out as PageRuleEngine.Outcome.Click).hit
        assertEquals(name, (fx["expectRule"] as JsonPrimitive).content, hit.rule.id)
        (fx["expectLabel"] as? JsonPrimitive)?.contentOrNull?.let { assertEquals(name, it, hit.label) }
        assertTrue(name, PageRuleGuard.DENY.none { hit.label.contains(it) && !hit.label.startsWith("暂不") })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun douyinBetaInvite() = replay("douyin-beta-invite")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun douyinLocationGuide() = replay("douyin-location-guide")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun douyinLoginGuide() = replay("douyin-login-guide")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun xhsUpgrade() = replay("xhs-upgrade")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun xhsLoginGiveup() = replay("xhs-login-giveup")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun meituanUpgrade() = replay("meituan-upgrade")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun meituanLocateGuide() = replay("meituan-locate-guide")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun jdUpgrade() = replay("jd-upgrade")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun jdLoginGuide() = replay("jd-login-guide")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun taobaoCoupon() = replay("taobao-coupon")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun pddLoginGuide() = replay("pdd-login-guide")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun amapLoginGuide() = replay("amap-login-guide")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun amapTaxiCarouselAd() = replay("amap-taxi-carousel-ad")
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun amapTaxiWelcome() = replay("amap-taxi-welcome")

    /** 首次启动的隐私协议弹窗(同意并继续 / 不同意)属于用户协议决定,清障规则一律不碰。 */
    @Test fun firstLaunchPrivacyDialogsAreNeverClicked() {
        val cases = listOf(
            "com.autonavi.minimap" to FakeNode(null, null, null, "FrameLayout", false, intArrayOf(0, 0, 720, 1600),
                FakeNode("欢迎使用 高德地图", null, null, "TextView", false, null),
                FakeNode("同意并继续", null, null, "Button", true, null),
                FakeNode("不同意", null, null, "Button", true, null)),
            "com.taobao.taobao" to FakeNode(null, null, null, "FrameLayout", false, intArrayOf(0, 0, 720, 1600),
                FakeNode("温馨提示", null, null, "TextView", false, null),
                FakeNode("同意", null, null, "Button", true, null),
                FakeNode("不同意", null, null, "Button", true, null)),
            "com.jingdong.app.mall" to FakeNode(null, null, null, "FrameLayout", false, intArrayOf(0, 0, 720, 1600),
                FakeNode("京东隐私政策协议", null, null, "TextView", false, null),
                FakeNode("同意并继续", null, null, "Button", true, null),
                FakeNode("暂不同意", null, null, "Button", true, null)),
            "com.xingin.xhs" to FakeNode(null, null, null, "FrameLayout", false, intArrayOf(0, 0, 720, 1600),
                FakeNode("个人信息保护提示", null, null, "TextView", false, null),
                FakeNode("同意", null, null, "Button", true, null),
                FakeNode("不同意", null, null, "Button", true, null)),
            "com.xunmeng.pinduoduo" to FakeNode(null, null, null, "FrameLayout", false, intArrayOf(0, 0, 720, 1600),
                FakeNode("《拼多多隐私政策》", null, null, "TextView", false, null),
                FakeNode("同意", null, null, "Button", true, null),
                FakeNode("不同意", null, null, "Button", true, null)),
        )
        for ((pkg, tree) in cases) {
            val e = PageRuleEngine({ set }, { it.enabled }, { 50_000L })
            e.onPage(pkg, null)
            val out = e.scan(tree, 720)
            assertTrue("$pkg privacy dialog should not be clicked: $out", out !is PageRuleEngine.Outcome.Click)
        }
    }
}
