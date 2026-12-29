package ai.xianhuang.agent.core.rules

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 主循环规则登记表的资源检查(docs/dev/rule-standard.md 第四节),跑在 :core:test 里,也就进了 merge-gate:
 * - 代码里 Rules.fires / Rules.hit 用到的键必须在登记表里;
 * - 缺反例的条目数只许减不许增(基线 src/test/resources/loop-rules/pending-baseline.txt);
 * - Rules.hit(只计数不改判定)只许用在安全边界规则上;
 * - 默认档不是 on 的、标了试用(trial)的规则,主代码里必须有对应的 Rules.fires 调用(0.7.3.6 TM-5),否则降档没效果、也数不到。
 */
class LoopRuleRegistryTest {
    private val src = File("src/main/kotlin")
    // AgentLoop 里用私有包装 rule("…") / ruled("…")(等价于 Rules.fires),一并扫
    private val call = Regex("""(?:Rules\.(fires|hit)|\b(rule|ruled))\(\s*"([^"]+)"""")

    private fun calls(): List<Triple<String, String, String>> = src.walkTopDown().filter { it.extension == "kt" && it.name != "Rules.kt" }
        .flatMap { f -> call.findAll(f.readText()).map { Triple(f.path, it.groupValues[1].ifEmpty { "fires" }, it.groupValues[3]) } }.toList()

    @Test fun everyKeyInCodeIsRegistered() {
        val found = calls()
        assertTrue("没扫到任何埋点,检查路径", found.isNotEmpty())
        val unknown = found.filter { it.third !in LoopRuleRegistry.byKey }
        assertTrue("代码里有没登记的规则键:$unknown", unknown.isEmpty())
    }

    @Test fun hitOnlyOnSafetyRules() {
        val bad = calls().filter { it.second == "hit" && LoopRuleRegistry.byKey[it.third]?.safety != true }
        assertTrue("Rules.hit 只计数不改判定,只许用在安全边界规则上;其余用 Rules.fires:$bad", bad.isEmpty())
    }

    @Test fun everyLowerableRuleIsWiredInCode() {
        val wired = calls().filter { it.second == "fires" }.map { it.third }.toSet()
        val need = LoopRuleRegistry.byKey.values.filter { !it.safety && (it.tier != Tier.On || it.trial) }
        assertTrue("没有要守的规则,检查登记表", need.isNotEmpty())
        val missing = need.map { it.key }.filter { it !in wired }
        assertTrue("登记表里默认 shadow / off 或标了试用的规则,主代码里没接 Rules.fires(降档无效、也不计数):$missing", missing.isEmpty())
    }

    @Test fun pendingOnlyShrinks() {
        val base = File("src/test/resources/loop-rules/pending-baseline.txt").readLines().first { it.isNotBlank() && !it.startsWith("#") }.trim().toInt()
        val now = LoopRuleRegistry.pending.size
        assertTrue("缺反例的条目从 $base 增加到 $now:新规则必须带反例", now <= base)
    }

    @Test fun registryIsWellFormed() {
        val all = LoopRuleRegistry.all
        assertEquals("r2 普查 106 条扣减 0.7.3.6 删掉的 M7-01 与 M8-01 后余 104 条", 104, all.size)
        assertEquals("规则键重复", all.size, all.map { it.key }.toSet().size)
        assertEquals("r2 编号重复", all.size, all.map { it.r2 }.toSet().size)
        for (r in all) {
            assertTrue(r.key, LoopRuleControls.KEY.matches(r.key) && r.key.length <= 64)
            assertTrue(r.key, r.origin.isNotBlank() && r.removeWhen.isNotBlank() && r.owner.isNotBlank() && r.switch.isNotBlank())
        }
        // 安全边界规则一律固定 on;非安全边界允许在 F3/E 覆盖且缺反例时降为 shadow
        for (r in all) {
            if (r.safety) assertEquals("安全边界规则不可降档: ${r.key}", Tier.On, r.tier)
            else assertTrue("非安全规则只允许 On 或 Shadow: ${r.key}", r.tier == Tier.On || r.tier == Tier.Shadow)
            if (r.tier == Tier.Shadow) {
                assertFalse("安全规则不可为 Shadow: ${r.key}", r.safety)
                assertEquals("仅缺反例的 F3/E 覆盖冗余规则可降为 Shadow: ${r.key}", null, r.counter)
                assertTrue("仅 F3/E 覆盖规则可降为 Shadow: ${r.key}", r.removeWhen.startsWith("F3("))
            }
            if (r.trial) {
                assertFalse("安全规则不可标试用: ${r.key}", r.safety)
                assertEquals("试用规则默认档 on(行为不变): ${r.key}", Tier.On, r.tier)
                assertEquals("仅缺反例的 F3/E 覆盖冗余规则可标试用: ${r.key}", null, r.counter)
                assertTrue("仅 F3/E 覆盖规则可标试用: ${r.key}", r.removeWhen.startsWith("F3("))
            }
        }
    }

    @Test fun f3ESupersededCounterlessNonSafetyRulesAreTrialsDefaultingOn() {
        val demoted = LoopRuleRegistry.shadowDemoted
        // 0.7.3.6 评估后:7 条转正(打车 3 条 + M8-07 + M6-13 + M6-08 + M8-06)、2 条删代码(M7-01 + M8-01),余 8 条留作 trial 看线上上报
        assertEquals(8, demoted.size)
        assertEquals(demoted.map { it.key }.toSet(), LoopRuleRegistry.trialKeys)
        assertFalse("prompt.tool_instructions" in LoopRuleRegistry.trialKeys)
        assertTrue("安全边界键不可能是试用规则", LoopRuleRegistry.safetyKeys.none { it in LoopRuleRegistry.trialKeys })
        assertTrue(demoted.all { !it.safety && it.counter == null && it.trial && it.tier == Tier.On })
        // 默认 on:行为和接线前一样
        assertTrue(demoted.all { Rules.tier(it.key) == Tier.On })
        // 按键降档后生效:shadow 不判、计 shadow
        Rules.overrides = { demoted.associate { it.key to Tier.Shadow } }
        try {
            val t = RuleTally()
            RuleTally.using(t) { demoted.forEach { assertFalse(Rules.fires(it.key, true)) } }
            assertTrue(demoted.all { t.shadows(it.key) == 1 && t.hits(it.key) == 0 })
        } finally { Rules.overrides = { emptyMap() } }
        // 安全边界规则全部保持 On
        assertTrue(LoopRuleRegistry.all.filter { it.safety }.all { it.tier == Tier.On && Rules.tier(it.key) == Tier.On })
        // 带反例的活跃规则(如 M2-28 reply.agenda_claim)保持 On
        assertEquals(Tier.On, LoopRuleRegistry.byKey["reply.agenda_claim"]?.tier)
    }

    @Test fun safetyKeysExportMatches() {
        val keys = LoopRuleRegistry.safetyKeys
        assertEquals(keys.sorted(), keys)
        assertTrue("付款、删除、发送、下单类必须在安全清单里",
            listOf("purchase.budget", "purchase.ban", "irrev.swipe_delete", "irrev.enter_send", "pay.ask").all { it in keys })
        assertFalse("loop.abandon_words" in keys)
    }
}

class RulesTierTest {
    @After fun reset() { Rules.overrides = { emptyMap() } }

    @Test fun onBehavesExactlyAsBefore() {
        val t = RuleTally()
        RuleTally.using(t) {
            for (verdict in listOf(true, false)) assertEquals(verdict, Rules.fires("loop.abandon_words", verdict))
        }
        assertEquals(1, t.hits("loop.abandon_words"))
        assertEquals(0, t.shadows("loop.abandon_words"))
    }

    @Test fun shadowDoesNotFireButRecords() {
        Rules.overrides = { mapOf("loop.abandon_words" to Tier.Shadow) }
        val t = RuleTally()
        RuleTally.using(t) {
            assertFalse(Rules.fires("loop.abandon_words", true))
            assertFalse(Rules.fires("loop.abandon_words", false))
        }
        assertEquals(0, t.hits("loop.abandon_words"))
        assertEquals(1, t.shadows("loop.abandon_words"))
    }

    @Test fun offNeitherFiresNorRecords() {
        Rules.overrides = { mapOf("reminder.time_question" to Tier.Off) }
        val t = RuleTally()
        RuleTally.using(t) { assertFalse(Rules.fires("reminder.time_question", true)) }
        assertTrue(t.isEmpty())
    }

    @Test fun safetyRulesIgnoreDemotion() {
        Rules.overrides = { mapOf("purchase.ban" to Tier.Off, "irrev.swipe_delete" to Tier.Shadow) }
        assertEquals(Tier.On, Rules.tier("purchase.ban"))
        assertTrue(Rules.fires("irrev.swipe_delete", true))
    }

    @Test fun noTallyAndBrokenOverridesAreHarmless() {
        Rules.overrides = { error("boom") }
        assertTrue(Rules.fires("loop.abandon_words", true))
        assertTrue(Rules.fires("not.registered", true))
    }

    @Test fun abandonWordsDecisionUnchangedWhenOn() {
        // 原句和反例都走一遍:档位 on 时埋点前后判定一致
        for (s in listOf("不用了", "取消", "取消那个订单", "别买贵的", "继续"))
            assertEquals(s, AbandonWordsProbe.raw(s), Rules.fires("loop.abandon_words", AbandonWordsProbe.raw(s)))
        Rules.overrides = { mapOf("loop.abandon_words" to Tier.Shadow) }
        assertFalse(Rules.fires("loop.abandon_words", AbandonWordsProbe.raw("不用了")))
    }

    @Test fun controlsParseAndResolve() {
        val c = LoopRuleControls.parse("""{"report":true,"rules":[
            {"key":"loop.abandon_words","tier":"shadow"},
            {"key":"loop.abandon_words","tier":"on","brand":"vivo","versionRange":"137-"},
            {"key":"purchase.ban","tier":"off"},
            {"key":"Bad Key","tier":"off"},
            {"key":"reminder.time_question","tier":"maybe"},
            {"key":"unknown.key","tier":"off"}]}""")!!
        assertTrue(c.report)
        assertEquals(4, c.rows.size)
        assertEquals(mapOf("loop.abandon_words" to Tier.Shadow), c.resolve("oppo", 137))
        assertEquals(mapOf("loop.abandon_words" to Tier.On), c.resolve("vivo", 137))
        assertEquals(mapOf("loop.abandon_words" to Tier.Shadow), c.resolve("vivo", 136))
        assertEquals(c, LoopRuleControls.parse(c.toJson()))
        assertFalse(LoopRuleControls.parse("""{"report":"true"}""")!!.report)
    }

    @Test fun tallyEncodesOnlyKeysAndCounts() {
        val t = RuleTally()
        t.hit("loop.abandon_words"); t.hit("loop.abandon_words"); t.shadow("reply.submit_truth"); t.retryAfterAbandon = 1
        val d = LoopRuleStats.decode(t.encode())!!
        assertEquals(1, d.retry)
        assertEquals(setOf(Triple("loop.abandon_words", 2, 0), Triple("reply.submit_truth", 0, 1)), d.items.toSet())
    }
}

/** 直接调原判定(不经埋点),给对照用。 */
private object AbandonWordsProbe { fun raw(s: String) = ai.xianhuang.agent.core.agent.AbandonWords.abandons(s) }
