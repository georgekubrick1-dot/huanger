package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.nio.file.Files

class PageRuleHitLogTest {
    @Test fun recordsOnlyRulePackageLabelAndTime() {
        val f = Files.createTempDirectory("hits").resolve("hits.jsonl").toFile()
        val log = PageRuleHitLog(f, maxLines = 10)
        log.append(PageRuleHitLog.Hit("taobao.update.later", "com.taobao.taobao", "以后再说", 1L))
        val line = f.readLines().single()
        assertEquals("""{"rule":"taobao.update.later","pkg":"com.taobao.taobao","label":"以后再说","at":1}""", line)
        assertEquals("以后再说", log.recent().single().label)
    }

    @Test fun trimsOldLines() {
        val f = Files.createTempDirectory("hits").resolve("hits.jsonl").toFile()
        val log = PageRuleHitLog(f, maxLines = 10)
        repeat(250) { log.append(PageRuleHitLog.Hit("r.id.x", "p.k", "关闭", it.toLong())) }
        assertFalse(f.readLines().size > 160)
        assertEquals(249L, log.recent(1).single().atMs)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledRulesParseWithoutProblems() {
        val s = PageRuleSet.bundled()
        assertEquals(emptyList<String>(), s.problems)
        assert(s.rules.isNotEmpty())
        // 内置的每条规则,在它自己的目标说法上都要过得了禁点名单(按规则写死的字面目标抽查)
        for (r in s.rules) {
            val eq = r.match.text as? TextMatch.Eq ?: continue
            if (r.click == ClickTarget.Self) assert(PageRuleGuard.check(eq.value) is PageRuleGuard.Verdict.Allow) { r.id }
        }
    }
}
