package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 校验工具和快照回归(tools/page-rules/)。前一半用为测试编的规则和快照逐项验检查项;后一半拿随包规则和随仓样本库真跑一遍,
 * 所以改规则、加样本后这里不过 = 门禁不过。
 */
class RuleToolsTest {
    private val pkg = "com.example.shop"
    private val root = File("..").canonicalFile

    /** 内存里的快照库:首页两份(vivo、oppo)、搜索页一份、一份弹窗。 */
    private class FakeLib(private val items: List<SnapshotEntry>, private val screens: Map<String, ScreenSnapshot>) : SnapshotLibrary {
        override val name = "fake"
        override fun entries() = items
        override fun screen(e: SnapshotEntry) = screens.getValue(e.id)
        override fun popup(e: SnapshotEntry) = PopupSample(
            FakeNode(null, null, null, "android.widget.FrameLayout", false, intArrayOf(0, 0, 1080, 2400),
                FakeNode("发现新版本", null, null, "android.widget.TextView", false, intArrayOf(100, 900, 980, 1000)),
                FakeNode("以后再说", null, null, "android.widget.TextView", true, intArrayOf(100, 1300, 500, 1400))), 1080)
    }

    private fun screen(id: String, vararg vids: String) = ScreenSnapshot(id, pkg,
        vids.mapIndexed { i, v -> UiElement("@e${i + 1}", "View", v, 50, 50 + i * 100, listOf(0, i * 100, 100, i * 100 + 100), "$pkg:id/$v", true, false, false) },
        1080, 2400, windows = listOf(UiWindowTree(1, "application", 0, null, pkg, true, true,
            vids.mapIndexed { i, v -> UiTreeNode("View", listOf(0, i * 100, 100, i * 100 + 100), "@e${i + 1}", resourceId = "$pkg:id/$v", clickable = true) })))

    private fun entry(id: String, brand: String?, code: Long?, card: String? = null, format: String = "tree", rule: String? = null) =
        SnapshotEntry(id, File(id), format, pkg, brand, versionCode = code, card = card, rule = rule, label = rule?.let { "以后再说" })

    private fun snaps(homeOppoCard: String? = "shop.home") = Snapshots(listOf(FakeLib(
        listOf(entry("home-vivo", "vivo", 150, "shop.home"), entry("home-oppo", "oppo", 160, homeOppoCard), entry("search-vivo", "vivo", 150, "shop.search"),
            entry("home-nobrand", null, null), entry("popup-1", "vivo", 150, format = "popup", rule = "shop.update.later")),
        mapOf("home-vivo" to screen("home-vivo", "tabs", "btn_back"), "home-oppo" to screen("home-oppo", "tabs", "btn_back"),
            "search-vivo" to screen("search-vivo", "search_input"), "home-nobrand" to screen("home-nobrand", "tabs")))))

    private val fullEvidence = ""","versionRange":"100-199","snapshots":["home-vivo","home-oppo"],"excludeSnapshots":["search-vivo"],
        "checks":[{"brand":"vivo","versionCode":150,"snapshot":"home-vivo","date":"2026-11-22"},{"brand":"oppo","versionCode":160,"snapshot":"home-oppo","date":"2026-11-22"}]"""

    private fun card(id: String, vid: String, extra: String = "", label: String = "返回", verified: Boolean = true, type: String = "home") =
        """{"id":"$id","type":"$type","name":"x","verified":$verified,"match":{"all":[{"vid":"$vid"}]},"controls":{"back":{"label":"$label","sel":{"vid":"btn_back"},"risk":"reversible"}}$extra}"""

    private fun rule(id: String, text: String = "以后再说", extra: String = "") = """{"id":"$id","name":"x","scene":"update","match":{"text":"$text","clickable":true}$extra}"""

    private fun flow(id: String, enabled: String, on: String = "shop.home", control: String = "back", extra: String = "") =
        """{"id":"$id","intent":"search","slots":[]$enabled,"steps":[{"on":"$on","do":"tap","control":"$control"}]$extra}"""

    private fun file(rules: String = "", pages: String = card("shop.home", "tabs", fullEvidence), flows: String = "", global: String = "") =
        """{"version":2,"revision":3,"updated":"2026-11-22","global":[$global],"apps":[{"package":"$pkg","rules":[$rules],"pages":[$pages],"flows":[$flows]}]}"""

    private fun check(text: String, baseline: RuleCheckTool.Baseline = RuleCheckTool.Baseline(), s: Snapshots = snaps()) = RuleCheckTool.run(text, s, baseline)
    private fun RuleCheckTool.Report.codes() = errors.map { it.code }.toSet()

    @Test fun completeEvidencePasses() {
        val r = check(file())
        assertTrue(r.errors.toString(), r.errors.isEmpty())
        assertEquals(1, r.stats["evidenceComplete"])
    }

    @Test fun reportsDuplicateIdsAndBadSelectors() {
        assertTrue("dup-id" in check(file(pages = card("shop.home", "tabs", fullEvidence) + "," + card("shop.home", "search_input", fullEvidence))).codes())
        val bad = check("""{"version":2,"revision":3,"apps":[{"package":"$pkg","rules":[{"id":"shop.ad.close","name":"x","scene":"ad","matches":"[vid=\"a\""}]}]}""")
        assertTrue(bad.errors.toString(), bad.codes().any { it == "selector" || it == "parse" })
        assertEquals(setOf("parse"), check("{not json").codes())
    }

    /** 用户 2026-11-23 20:28 定:不分品牌,一个品牌、一条带版本号的核对就够;库里有更新版本的快照时警告 stale-version。 */
    @Test fun oneBrandOneVersionIsEnoughButNewerVersionWarns() {
        val one = ""","versionRange":"100-199","snapshots":["home-vivo"],"excludeSnapshots":["search-vivo"],"checks":[{"brand":"vivo","versionCode":150,"snapshot":"home-vivo","date":"2026-11-22"}]"""
        val r = check(file(pages = card("shop.home", "tabs", one)))
        assertTrue(r.errors.toString(), r.errors.isEmpty())
        // 库里 oppo 那份是 160,比核对过的 150 新
        assertTrue(r.warnings.toString(), r.warnings.any { it.code == "stale-version" && it.where == "shop.home" })
        // 核到最新版就不警告
        val top = ""","versionRange":"100-199","snapshots":["home-oppo"],"excludeSnapshots":["search-vivo"],"checks":[{"brand":"oppo","versionCode":160,"snapshot":"home-oppo","date":"2026-11-22"}]"""
        assertTrue(check(file(pages = card("shop.home", "tabs", top))).warnings.none { it.code == "stale-version" })
        // Baseline 旧的 singleBrand 写法照样能读(不再用来判)
        val b = RuleCheckTool.Baseline.parse("""{"singleBrand":{"a.b":"samsung","c.d":{"brand":"oppo","why":"x"}}}""")
        assertEquals(mapOf("a.b" to "samsung", "c.d" to "oppo"), b.singleBrand)
    }

    @Test fun missingEvidenceIsAnErrorUnlessPending() {
        val r = check(file(pages = card("shop.home", "tabs"), rules = rule("shop.update.later")))
        assertEquals(setOf("evidence-missing"), r.codes())
        assertEquals(setOf("shop.home", "shop.update.later"), r.missing.keys)
        assertTrue(r.missing.getValue("shop.home").containsAll(listOf("缺版本范围", "缺快照", "缺反例快照")))
        // 登记在待补清单里的降为警告
        val pending = check(file(pages = card("shop.home", "tabs"), rules = rule("shop.update.later")), RuleCheckTool.Baseline(pending = setOf("shop.home", "shop.update.later")))
        assertTrue(pending.errors.toString(), pending.errors.isEmpty())
        assertEquals(2, pending.warnings.size)
        // 待补清单里的编号不存在:报错(清单只许减)
        assertEquals(setOf("evidence-missing"), check(file(), RuleCheckTool.Baseline(pending = setOf("no.such"))).codes())
        // 未核对的卡片、关着的流不要求证据
        assertTrue(check(file(pages = card("shop.home", "tabs", verified = false), flows = flow("shop.f", ""","enabled":false"""))).errors.isEmpty())
    }

    @Test fun noVersionCodeIsNotEnough() {
        val noCode = ""","versionRange":"100-199","snapshots":["home-oppo"],"excludeSnapshots":["search-vivo"],
            "checks":[{"brand":"oppo","snapshot":"home-oppo","date":"2026-11-22"}]"""
        assertEquals(listOf("核对记录里没有带版本号的"), check(file(pages = card("shop.home", "tabs", noCode))).missing.getValue("shop.home"))
    }

    @Test fun snapshotReferencesAndChecksMustAgreeWithTheLibrary() {
        fun codes(ev: String) = check(file(pages = card("shop.home", "tabs", ev)), RuleCheckTool.Baseline(pending = setOf("shop.home"))).errors.map { it.code to it.message }
        assertTrue(codes(""","snapshots":["no-such"]""").any { it.first == "snapshot-missing" })
        // 品牌和快照元数据不一致
        assertTrue(codes(""","snapshots":["home-vivo"],"checks":[{"brand":"oppo","snapshot":"home-vivo","date":"2026-11-22"}]""").any { it.first == "check-mismatch" })
        // 版本号和快照元数据不一致(不许填猜的)
        assertTrue(codes(""","snapshots":["home-vivo"],"checks":[{"brand":"vivo","versionCode":151,"snapshot":"home-vivo","date":"2026-11-22"}]""").any { it.first == "check-mismatch" })
        // 没有品牌的快照不能拿来写核对记录
        assertTrue(codes(""","snapshots":["home-nobrand"],"checks":[{"brand":"vivo","snapshot":"home-nobrand","date":"2026-11-22"}]""").any { "没有品牌" in it.second })
        // 核对过的版本不在范围里
        assertTrue(codes(""","versionRange":"200-","snapshots":["home-vivo"],"checks":[{"brand":"vivo","versionCode":150,"snapshot":"home-vivo","date":"2026-11-22"}]""").any { "不在 versionRange" in it.second })
        // 同一份快照又是正例又是反例
        assertTrue(codes(""","snapshots":["home-vivo"],"excludeSnapshots":["home-vivo"]""").any { "同时写在" in it.second })
        // 农场快照这次没给农场库:只警告
        val farm = check(file(pages = card("shop.home", "tabs", ""","snapshots":["farm:com.example.shop/1.5/vivo/sdk34/0123456789ab"]""")), RuleCheckTool.Baseline(pending = setOf("shop.home")))
        assertTrue(farm.errors.toString(), farm.errors.isEmpty())
        assertTrue(farm.warnings.any { it.code == "snapshot-unchecked" })
    }

    @Test fun neverWordsAreRejected() {
        val r = check(file(rules = rule("shop.pay.now", "立即支付")), RuleCheckTool.Baseline(pending = setOf("shop.pay.now")))
        assertTrue(r.errors.toString(), "never-word" in r.codes())
        val c = check(file(pages = card("shop.home", "tabs", fullEvidence, label = "提交订单")))
        assertTrue(c.errors.toString(), "never-word" in c.codes())
        // 登记成已知的存量问题降为警告;登记了却不存在的要删
        val known = check(file(pages = card("shop.home", "tabs", fullEvidence, label = "删除订单")), RuleCheckTool.Baseline(known = mapOf("never-word:shop.home.back" to "存量")))
        assertTrue(known.errors.toString(), known.errors.isEmpty())
        assertEquals(setOf("known-stale"), check(file(), RuleCheckTool.Baseline(known = mapOf("never-word:shop.home.back" to "存量"))).codes())
    }

    @Test fun newFlowsMustBeOffAndReferToRealCards() {
        // 没写 enabled 就是开:新流不许
        assertTrue("flow-default-on" in check(file(flows = flow("shop.f", ""))).codes())
        assertTrue("flow-default-on" in check(file(flows = flow("shop.f", ""","enabled":true"""))).codes())
        assertTrue(check(file(flows = flow("shop.f", ""","enabled":false"""))).errors.isEmpty())
        // 登记过评测依据的才许开,而且要有证据
        val on = check(file(flows = flow("shop.f", "")), RuleCheckTool.Baseline(flowsOn = mapOf("shop.f" to "reports/x")))
        assertEquals(setOf("evidence-missing"), on.codes())
        assertTrue("flow-default-on" in check(file(), RuleCheckTool.Baseline(flowsOn = mapOf("gone.flow" to "x"))).codes())
        assertTrue("flow-ref" in check(file(flows = flow("shop.f", ""","enabled":false""", on = "shop.nope"))).codes())
        assertTrue("flow-ref" in check(file(flows = flow("shop.f", ""","enabled":false""", control = "nope"))).codes())
    }

    @Test fun globalRulesCannotCarryVersionRange() {
        val r = check(file(global = rule("g.update.later", extra = ""","versionRange":"1-9"""")), RuleCheckTool.Baseline(pending = setOf("g.update.later")))
        assertTrue(r.errors.toString(), "version-range" in r.codes())
    }

    // ---- 快照回归 ----

    private fun regress(text: String, s: Snapshots = snaps()) = SnapshotRegress.run(requireNotNull(PageRuleSet.parse(text)), s)

    @Test fun regressionCountsPerCardBrandVersion() {
        val o = regress(file(pages = card("shop.home", "tabs", fullEvidence) + "," + card("shop.search", "search_input", type = "search"), rules = rule("shop.update.later")))
        assertTrue(o.wrong.toString(), o.wrong.isEmpty()); assertTrue(o.missed.isEmpty())
        assertEquals(listOf("card|shop.home|oppo|160", "card|shop.home|vivo|150", "card|shop.search|vivo|150", "rule|shop.update.later|vivo|150"), o.cells.map { it.key })
        assertTrue(o.cells.all { it.hit == 1 && it.total == 1 })
        val md = SnapshotRegress.matrixMd(o, requireNotNull(PageRuleSet.parse(file())))
        assertTrue(md, "| `shop.home` | oppo | 160 | 1 / 1 | 100% |" in md)
    }

    @Test fun misrecognitionIsListed() {
        // 标成搜索页的快照被认成了首页卡
        val wrongLabel = regress(file(pages = card("shop.home", "tabs", fullEvidence)), snaps(homeOppoCard = "shop.search"))
        assertTrue(wrongLabel.wrong.any { it.snapshot == "home-oppo" && it.actual == "shop.home" })
        // 反例快照被认出来
        val ex = regress(file(pages = card("shop.home", "tabs", ""","excludeSnapshots":["home-vivo"]""")))
        assertTrue(ex.wrong.any { it.snapshot == "home-vivo" && "反例" in it.why })
        // 标成「不属于任何卡片」的被认出来
        assertTrue(regress(file(), snaps(homeOppoCard = "none")).wrong.any { it.snapshot == "home-oppo" })
        // 选择器改坏了认不出:算没认出,认出率下降
        val search = "," + card("shop.search", "search_input", type = "search")
        val before = regress(file(pages = card("shop.home", "tabs", fullEvidence) + search, rules = rule("shop.update.later")))
        assertTrue(before.missed.toString(), before.missed.isEmpty())
        val after = regress(file(pages = card("shop.home", "tabs_v2", fullEvidence) + search, rules = rule("shop.update.later")))
        assertEquals(2, after.missed.size)
        val base = SnapshotRegress.parseBaseline(SnapshotRegress.matrixJson(before, 3))
        assertEquals(2, after.regressions(base).size)
        assertTrue(before.regressions(base).isEmpty())
        // 上一次有的格子这次没了(删样本、改标注)也算下降
        assertTrue(regress(file(pages = card("shop.home", "tabs") + search, rules = rule("shop.update.later")), snaps(homeOppoCard = null)).regressions(base).any { "这次没有" in it })
        // 标注的卡片在规则里不存在:算没认出
        assertTrue(regress(file()).missed.any { it.snapshot == "search-vivo" && it.why == "卡片不存在" })
    }

    // ---- 随包规则 + 随仓样本库 ----

    private val bundledRules get() = File(root, "core/src/main/resources/page-rules/page-rules.json").readText()
    private fun bundledSnaps(): Snapshots {
        val labels = File(root, "tools/page-rules/labels.json")
        val a = Args(arrayOf("--labels", labels.path))
        return Snapshots.open(a) { p -> File(p).let { if (it.isAbsolute) it else File(root, p) } }
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledRulesPassTheCheck() {
        val baseline = RuleCheckTool.Baseline.parse(File(root, "tools/page-rules/baseline.json").readText())
        val r = RuleCheckTool.run(bundledRules, bundledSnaps(), baseline)
        assertTrue(r.errors.joinToString("\n"), r.errors.isEmpty())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledSnapshotsRegressClean() {
        val set = requireNotNull(PageRuleSet.parse(bundledRules))
        val o = SnapshotRegress.run(set, bundledSnaps())
        assertTrue(o.skipped.toString(), o.skipped.isEmpty())
        assertTrue(o.wrong.joinToString("\n"), o.wrong.isEmpty())
        val down = o.regressions(SnapshotRegress.parseBaseline(File(root, "tools/page-rules/regress-baseline.json").readText()))
        assertTrue(down.joinToString("\n"), down.isEmpty())
        assertFalse(o.cells.isEmpty())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun manifestIsInSyncWithTheSampleFiles() {
        val dir = File(root, SnapshotLibrary.BUNDLED)
        val listed = SnapshotLibrary.open(dir).entries()
        val onDisk = dir.walkTopDown().filter { it.isFile && it.name != SnapshotLibrary.MANIFEST && !it.name.endsWith(".events.jsonl") }
            .map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()
        assertEquals("加了样本要重跑 tools/page-rules/gen_manifest.py", onDisk, listed.map { it.file.relativeTo(dir).invariantSeparatorsPath }.toSet())
        // 不知道的品牌、版本留空,不许猜:清单里的品牌只能是真机上见过的写法
        assertTrue(listed.mapNotNull { it.brand }.all { it in RuleCheckTool.KNOWN_BRANDS })
    }
}
