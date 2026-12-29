package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置规则在第一批 App 的真实弹窗(按真机运行记录里的文字和层级还原)上点对按钮;点「立即安装/立即升级/开心收下」一类永远不会发生。
 */
class BundledPageRulesTest {
    private val set = PageRuleSet.bundled()
    private var now = 50_000L

    private fun scan(pkg: String, root: RuleNode): PageRuleEngine.Outcome =
        PageRuleEngine({ set }, { it.enabled }, { now }).also { it.onPage(pkg, "$pkg.Main") }.scan(root, 1080)

    private fun assertClicks(pkg: String, root: RuleNode, label: String, ruleId: String) {
        val out = scan(pkg, root)
        assertTrue(out.toString(), out is PageRuleEngine.Outcome.Click)
        val hit = (out as PageRuleEngine.Outcome.Click).hit
        assertEquals(label, hit.label)
        assertEquals(ruleId, hit.rule.id)
    }

    private fun dialog(title: String, body: String, accept: String, later: String) = group(
        group(
            node(title),
            node(body),
            group(node(accept, click = true), node(later, click = true)),
        ),
    )

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledRulesParseCleanAndCoverFirstBatch() {
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        assertTrue(set.revision >= 2)
        val rulePkgs = set.rules.map { it.packageName }.toSet()
        for (p in listOf(
            "com.taobao.taobao", "com.xunmeng.pinduoduo", "com.sankuai.meituan", "com.jingdong.app.mall",
            "com.xingin.xhs", "com.ss.android.ugc.aweme", "ctrip.android.view", "com.eg.android.AlipayGphone",
            "com.autonavi.minimap", "me.ele",
        )) {
            assertTrue("missing rules for $p", p in rulePkgs)
        }
        val cardPkgs = set.cards.map { it.packageName }.toSet()
        for (p in listOf(
            "com.taobao.taobao", "com.sankuai.meituan", "ctrip.android.view", "com.xunmeng.pinduoduo",
            "com.ss.android.ugc.aweme", "com.xingin.xhs", "com.tencent.mm", "com.eg.android.AlipayGphone",
            "com.autonavi.minimap", "me.ele",
        )) {
            assertTrue("missing page cards for $p", p in cardPkgs)
        }
        // 微信只识别不点:清障规则为空,所有页面卡片 verified=false
        assertTrue(set.forPackage("com.tencent.mm").isEmpty())
        val wxCards = set.cardsFor("com.tencent.mm")
        assertTrue(wxCards.isNotEmpty() && wxCards.all { !it.verified && "只识别不点" in it.name })
        // 未经样本核对的页面卡片必须标明「未经样本核对」(微信除外,标「只识别不点」)
        for (c in set.cards) {
            if (!c.verified && c.packageName != "com.tencent.mm") {
                assertTrue("${c.id} must note unverified in name: ${c.name}", "未经样本核对" in c.name)
            }
        }
        // 每条规则的场景集合齐全
        assertTrue(set.rules.map { it.scene }.toSet().containsAll(setOf("update", "promo", "notification")))
        // 0.7.3 D-2: 禁用死流(47/54)已从随包 page-rules.json 剥离, 仅保留启用的流
        assertEquals(7, set.flows.size)
        assertTrue("disabled dead flows must not be bundled: ${set.flows.filterNot { it.enabled }.map { it.id }}", set.flows.all { it.enabled })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun douyinBetaInvite() = assertClicks(
        "com.ss.android.ugc.aweme", dialog("新版本内测邀请", "抢先体验新功能", "立即安装", "以后再说"), "以后再说", "dy.update.later",
    )

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun xhsUpgrade() = assertClicks(
        "com.xingin.xhs", dialog("免流量升级", "新版本已在 WLAN 下载完成", "立即安装", "稍后再说"), "稍后再说", "xhs.update.later",
    )

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun meituanUpgrade() = assertClicks(
        "com.sankuai.meituan", dialog("新版本抢先体验", "全新首页", "立即升级", "暂不升级"), "暂不升级", "mt.update.later",
    )

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun jdUpgrade() = assertClicks(
        "com.jingdong.app.mall", dialog("版本更新", "体验更流畅", "立即更新", "暂不使用"), "暂不使用", "jd.update.later",
    )

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun taobaoCouponCloseButton() {
        val popup = group(
            group(node("恭喜获得消费券"), node("满100减20"), node("开心收下", click = true)),
            node(desc = "关闭按钮", cls = "android.widget.ImageView", click = true, bounds = intArrayOf(480, 1500, 600, 1620)),
        )
        assertClicks("com.taobao.taobao", popup, "关闭按钮", "tb.promo.close")
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun notificationGuide() = assertClicks(
        "com.xunmeng.pinduoduo", dialog("打开通知", "第一时间收到物流消息", "去开启", "暂不开启"), "暂不开启", "pdd.notify.later",
    )

    @Test fun neverClicksAcceptEvenWhenOnlyAcceptShown() {
        // 只有「立即升级」没有关闭键:不点
        val only = group(node("新版本"), node("立即升级", click = true))
        assertTrue(scan("com.sankuai.meituan", only) !is PageRuleEngine.Outcome.Click)
        // 红包窗没关闭键:不点「开心收下」
        val promo = group(node("恭喜获得红包"), node("开心收下", click = true))
        assertTrue(scan("com.taobao.taobao", promo) !is PageRuleEngine.Outcome.Click)
    }

    @Test fun otherAppsUntouched() {
        assertEquals(PageRuleEngine.Outcome.NoRules, scan("com.tencent.mm", dialog("新版本", "x", "立即更新", "以后再说")))
    }
}
