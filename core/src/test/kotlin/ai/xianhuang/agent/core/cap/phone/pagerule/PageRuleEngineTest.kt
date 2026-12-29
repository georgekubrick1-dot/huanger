package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageRuleEngineTest {
    private var now = 10_000L
    private fun rules(json: String) = PageRuleSet.parse(json)!!

    private fun set(vararg rules: String) = rules(
        """{"version":1,"revision":3,"apps":[{"package":"com.demo.app","rules":[${rules.joinToString(",")}]}]}""",
    )

    private fun engine(s: PageRuleSet, enabled: (PageRule) -> Boolean = { it.enabled }, limits: PageRuleEngine.Limits = PageRuleEngine.Limits()) =
        PageRuleEngine({ s }, enabled, { now }, limits).also { it.onPage("com.demo.app", "com.demo.app.MainActivity") }

    private val updateDialog = group(
        node("发现新版本"),
        node("修复了一些问题"),
        group(node("立即更新", click = true), node("以后再说", click = true)),
    )

    @Test fun parsesAndClicksSelf() {
        val s = set("""{"id":"demo.update.later","scene":"update","match":{"text":"以后再说"},"parent":{"match":{"text":{"contains":"新版本"}},"depth":0}}""")
        // parent depth 0 被收成 1;「以后再说」的父节点里没有「新版本」字样的节点本身 → 用 near 才对。这里只验证解析出问题会记下而不是崩
        assertEquals(1, s.rules.size)
        val s2 = set("""{"id":"demo.update.later","scene":"update","match":{"text":"以后再说"},"near":[{"match":{"text":{"contains":"新版本"}},"depth":2}]}""")
        val out = engine(s2).scan(updateDialog, 1080)
        assertTrue(out.toString(), out is PageRuleEngine.Outcome.Click)
        assertEquals("以后再说", (out as PageRuleEngine.Outcome.Click).hit.label)
    }

    @Test fun nearConstraintMustHold() {
        val s = set("""{"id":"demo.update.later","match":{"text":"以后再说"},"near":[{"match":{"text":{"contains":"红包"}},"depth":2}]}""")
        assertEquals(PageRuleEngine.Outcome.NoMatch, engine(s).scan(updateDialog, 1080))
    }

    @Test fun serverRuleCannotClickDeniedTarget() {
        // 规则写成点「立即更新」:命中了也不点
        val s = set("""{"id":"demo.bad","match":{"text":"立即更新"}}""")
        val out = engine(s).scan(updateDialog, 1080)
        assertTrue(out.toString(), out is PageRuleEngine.Outcome.Refused)
        // 通过兄弟节点绕过去(匹配「以后再说」但点「立即更新」)也不行
        val s2 = set("""{"id":"demo.bad2","match":{"text":"以后再说"},"click":{"near":{"text":{"contains":"更新"}},"depth":1}}""")
        assertTrue(engine(s2).scan(updateDialog, 1080) is PageRuleEngine.Outcome.Refused)
        // 点祖先:祖先里有「立即更新」,不点
        val s3 = set("""{"id":"demo.bad3","match":{"text":"以后再说"},"click":{"ancestor":1}}""")
        assertTrue(engine(s3).scan(updateDialog, 1080) is PageRuleEngine.Outcome.Refused)
    }

    @Test fun clickNearSiblingCloseIcon() {
        val promo = group(
            group(node("恭喜获得"), node("5元无门槛红包"), node("开心收下", click = true)),
            node(vid = "com.demo.app:id/iv_close", cls = "android.widget.ImageView", click = true, bounds = intArrayOf(900, 200, 980, 280)),
        )
        val s = set("""{"id":"demo.promo.close","scene":"promo","match":{"text":{"regex":"\\d+元.*红包"}},"click":{"near":{"vid":"iv_close"},"depth":2}}""")
        val out = engine(s).scan(promo, 1080)
        assertTrue(out.toString(), out is PageRuleEngine.Outcome.Click)
        assertEquals("iv_close", (out as PageRuleEngine.Outcome.Click).hit.label)
    }

    @Test fun actionMaximumAndCooldownAndPageReset() {
        val s = set("""{"id":"demo.update.later","match":{"text":"以后再说"},"actionCd":2000,"actionMaximum":2}""")
        val e = engine(s)
        val first = e.scan(updateDialog, 1080) as PageRuleEngine.Outcome.Click
        e.clicked(first.hit.rule)
        now += 500
        assertEquals("冷却中", PageRuleEngine.Outcome.NoRules, e.scan(updateDialog, 1080))
        now += 2_000
        val second = e.scan(updateDialog, 1080) as PageRuleEngine.Outcome.Click
        e.clicked(second.hit.rule)
        now += 5_000
        assertEquals("同一页面最多两次", PageRuleEngine.Outcome.NoRules, e.scan(updateDialog, 1080))
        e.onPage("com.demo.app", "com.demo.app.OtherActivity")
        now += 1_000
        assertTrue("换页后重来", e.scan(updateDialog, 1080) is PageRuleEngine.Outcome.Click)
    }

    @Test fun throttlesScansAndGivesUpOnBigTrees() {
        val s = set("""{"id":"demo.update.later","match":{"text":"以后再说"}}""")
        val e = engine(s)
        e.scan(group(), 1080)
        now += 50
        assertEquals(PageRuleEngine.Outcome.Throttled, e.scan(updateDialog, 1080))
        val big = group(*Array(500) { node("item$it") })
        val small = engine(s, limits = PageRuleEngine.Limits(maxNodes = 100))
        val out = small.scan(big, 1080)
        assertTrue(out.toString(), out is PageRuleEngine.Outcome.GaveUp)
    }

    @Test fun timeBudgetGivesUp() {
        val s = set("""{"id":"demo.update.later","match":{"text":"以后再说"}}""")
        // 每取一次子节点钟往前走 10ms:预算 40ms 很快用完
        val slow = object : RuleNode {
            override val text: String? = null; override val desc: String? = null; override val vid: String? = null
            override val className: String? = null; override val clickable = false; override val bounds: IntArray? = null
            override fun parent(): RuleNode? = null
            override fun childCount() = 1_000
            override fun child(index: Int): RuleNode { now += 10; return node("x") }
        }
        val out = engine(s, limits = PageRuleEngine.Limits(maxNodes = 10_000)).scan(slow, 1080)
        assertTrue(out.toString(), out is PageRuleEngine.Outcome.GaveUp && out.reason == "timeout")
    }

    @Test fun matchTimeWindowAndActivityIds() {
        val s = set("""{"id":"demo.update.later","match":{"text":"以后再说"},"matchTime":3000,"activityIds":[".MainActivity"]}""")
        val e = engine(s)
        now += 4_000
        assertEquals(PageRuleEngine.Outcome.NoRules, e.scan(updateDialog, 1080))
        val other = PageRuleEngine({ s }, { it.enabled }, { now }).also { it.onPage("com.demo.app", "com.demo.app.SplashActivity") }
        assertEquals(PageRuleEngine.Outcome.NoRules, other.scan(updateDialog, 1080))
    }

    @Test fun switchesTurnRulesOff() {
        val s = set("""{"id":"demo.update.later","match":{"text":"以后再说"},"enabled":false}""")
        assertEquals(PageRuleEngine.Outcome.NoRules, engine(s).scan(updateDialog, 1080))
        val on = set("""{"id":"demo.update.later","match":{"text":"以后再说"}}""")
        assertEquals(PageRuleEngine.Outcome.NoRules, engine(on, enabled = { false }).scan(updateDialog, 1080))
    }

    @Test fun otherPackagesUntouched() {
        val s = set("""{"id":"demo.update.later","match":{"text":"以后再说"}}""")
        val e = PageRuleEngine({ s }, { true }, { now }).also { it.onPage("com.other", null) }
        assertEquals(PageRuleEngine.Outcome.NoRules, e.scan(updateDialog, 1080))
    }

    @Test fun parseDropsBadRulesKeepsGood() {
        val s = rules(
            """{"version":1,"revision":2,"apps":[{"package":"com.demo.app","rules":[
              {"id":"ok.rule","match":{"text":"跳过"}},
              {"id":"BAD ID","match":{"text":"跳过"}},
              {"id":"no.match"},
              {"id":"bad.regex","match":{"text":{"regex":"(("}}},
              {"id":"ok.rule","match":{"text":"关闭"}}
            ]},{"package":"not a package","rules":[]}]}""",
        )
        assertEquals(listOf("ok.rule"), s.rules.map { it.id })
        assertEquals(5, s.problems.size)
    }

    @Test fun rejectsNewerFormatAndPicksHigherRevision() {
        assertNull(PageRuleSet.parse("""{"version":3,"revision":5,"apps":[]}"""))
        assertEquals(2, PageRuleSet.parse("""{"version":2,"revision":5,"apps":[]}""")!!.version)
        assertNull(PageRuleSet.parse("""{"version":1,"revision":0,"apps":[]}"""))
        assertNull(PageRuleSet.parse("not json"))
        val bundled = rules("""{"version":1,"revision":3,"apps":[]}""")
        assertEquals(3, PageRuleSet.newer(bundled, """{"version":1,"revision":2,"apps":[]}""").revision)
        assertEquals(4, PageRuleSet.newer(bundled, """{"version":1,"revision":4,"apps":[]}""").revision)
        assertEquals(3, PageRuleSet.newer(bundled, "garbage").revision)
        assertNotNull(bundled)
    }
}
