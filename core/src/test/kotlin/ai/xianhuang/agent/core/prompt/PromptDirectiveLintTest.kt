package ai.xianhuang.agent.core.prompt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 提示词指令检查(prompts/README.md「放哪里」):`feedback/` 下的 .md 只写事实,`tools/` 下的 .md 只讲怎么用;
 * 行为规则放执行层门禁、技能或系统提示词。
 *
 * - 扫 `feedback/` 下的 .md 的每个键(全部指令句式)和 `tools/` 下的 .md 每个文件(工具说明本来要讲怎么调用,只查强指令句式),按句匹配;
 * - 命中的句子必须逐字登记在白名单 `prompt-surface/directive-allowlist.tsv`(键、句子、理由、负责人 + 下线条件),否则红;
 * - 白名单里有、文件里已经没有的条目也红(防残留);
 * - 白名单的条目数和字节数记在 `prompt-surface/directive-baseline.txt`,只许减不许增:变少了就把基线改小,
 *   要加必须附 ADR 编号并在同一提交里删掉等量旧条目;
 * - `feedback/` 总字节数不得超过基线里的上限,迁移批合入后把上限改成新值。
 *
 * 白名单不靠 -PupdateSnapshots 生成;没登记的句子在失败时写到 build/directive-lint/missing.tsv,方便对照。
 */
class PromptDirectiveLintTest {
    private val root = File("src/main/resources/prompts")
    private val allowFile = File("src/test/resources/prompt-surface/directive-allowlist.tsv")
    private val baselineFile = File("src/test/resources/prompt-surface/directive-baseline.txt")

    companion object {
        private val I = setOf(RegexOption.IGNORE_CASE)
        /** 句首祈使动词。 */
        val IMPERATIVE = Regex("^(do not|don['’]t|never|always|stop|tell|ask|call|use|rewrite|reply|answer|say|hand|keep|leave|go back|carry on)\\b", I)
        /** 情态词。 */
        val MODAL = Regex("\\b(must|should|only (if|when))\\b", I)
        /** 协议句。 */
        val PROTOCOL = Regex("This check happens once|your next answer goes to the user|Never tell the user", I)
        /** 中文句式(只扫模型看的文本;用户文案 body/ 不扫)。 */
        val CHINESE = Regex("不要|不许|必须|务必|禁止|请先")
        /** 工具说明只查的强指令:禁止 / 总是 / 必须。 */
        private val STRONG_IMPERATIVE = Regex("^(do not|don['’]t|never|always)\\b", I)
        private val STRONG_MODAL = Regex("\\bmust\\b", I)

        private val SPLIT = Regex("(?<=[.!?;])\\s+|(?<=[。！？；])\\s*")
        private val LEAD = Regex("^(?:[-*•>]+|\\d+[.)])\\s+|^[\"'“‘(（「\\[*_`]+")

        /** 按行、再按句末标点切句;返回原样(去掉首尾空白)的句子。 */
        fun sentences(text: String): List<String> =
            text.lines().flatMap { it.split(SPLIT) }.map { it.trim() }.filter { it.isNotEmpty() }

        /** 去掉列表符号、编号、开头的引号括号后再判断句首。 */
        private fun lead(s: String): String {
            var t = s
            while (true) { val n = LEAD.replace(t, "").trimStart(); if (n == t) return t; t = n }
        }

        /** [strong] = 工具说明:只查 do not / never / always / must、协议句和中文禁令。 */
        fun isDirective(sentence: String, strong: Boolean): Boolean {
            val l = lead(sentence)
            return if (strong) STRONG_IMPERATIVE.containsMatchIn(l) || STRONG_MODAL.containsMatchIn(l) ||
                PROTOCOL.containsMatchIn(l) || CHINESE.containsMatchIn(l)
            else IMPERATIVE.containsMatchIn(l) || MODAL.containsMatchIn(l) || PROTOCOL.containsMatchIn(l) || CHINESE.containsMatchIn(l)
        }
    }

    /** 现有文件里的全部指令句:(键, 句子),feedback 的键原样,工具说明记为 tools/<文件名去掉 .md>;去重、按出现顺序。 */
    private fun hits(): LinkedHashSet<Pair<String, String>> {
        val out = LinkedHashSet<Pair<String, String>>()
        for (f in Feedback.FILES) for ((key, body) in Feedback.parse(File(root, "feedback/$f.md").readText()))
            sentences(body).filter { isDirective(it, strong = false) }.forEach { out += key to it }
        for (f in File(root, "tools").listFiles().orEmpty().filter { it.isFile && it.extension == "md" }.sortedBy { it.name })
            sentences(f.readText()).filter { isDirective(it, strong = true) }.forEach { out += "tools/${f.nameWithoutExtension}" to it }
        return out
    }

    private data class Entry(val key: String, val sentence: String, val reason: String, val owner: String, val raw: String)

    private fun allowlist(): List<Entry> = allowFile.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
        val c = line.split('\t')
        assertEquals("directive-allowlist.tsv 每行四列(键、句子、理由、负责人 + 下线条件),这一行不是:$line", 4, c.size)
        Entry(c[0], c[1], c[2], c[3], line)
    }

    private fun baseline(name: String): Long =
        baselineFile.readLines().map { it.trim() }.first { it.startsWith("$name:") }.substringAfter(':').trim().toLong()

    @Test fun everyDirectiveIsAllowlisted() {
        val allowed = allowlist().map { it.key to it.sentence }.toSet()
        val missing = hits().filter { it !in allowed }
        if (missing.isNotEmpty()) {
            val out = File("build/directive-lint/missing.tsv")
            out.parentFile.mkdirs()
            out.writeText(missing.joinToString("") { "${it.first}\t${it.second}\t\t\n" })
        }
        assertTrue(
            "${missing.size} 句指令不在 directive-allowlist.tsv(全部写在 core/build/directive-lint/missing.tsv)。" +
                "feedback 只写事实,行为规则放门禁、技能或系统提示词(prompts/README.md「放哪里」)。前几句:\n" +
                missing.take(10).joinToString("\n") { "  ${it.first}: ${it.second}" },
            missing.isEmpty(),
        )
    }

    @Test fun noStaleAllowlistEntries() {
        val now = hits()
        val stale = allowlist().filter { (it.key to it.sentence) !in now }
        assertTrue(
            "${stale.size} 条白名单已经不在提示词里(或不再算指令),从 directive-allowlist.tsv 删掉并把基线改小:\n" +
                stale.take(10).joinToString("\n") { "  ${it.key}: ${it.sentence}" },
            stale.isEmpty(),
        )
    }

    @Test fun allowlistIsWellFormed() {
        val entries = allowlist()
        val dup = entries.groupBy { it.key to it.sentence }.filterValues { it.size > 1 }.keys
        assertTrue("白名单重复条目:$dup", dup.isEmpty())
        val blank = entries.filter { it.key.isBlank() || it.sentence.isBlank() || it.reason.isBlank() || it.owner.isBlank() }
        assertTrue("白名单有空列(理由、负责人 + 下线条件都要写):${blank.take(5).map { it.raw }}", blank.isEmpty())
    }

    /** 条目数和字节数只许减不许增;减了就要同步把基线改小,免得别的改动悄悄补回去。 */
    @Test fun allowlistOnlyShrinks() {
        val entries = allowlist()
        val lines = entries.size.toLong()
        val bytes = entries.sumOf { it.raw.toByteArray().size + 1L }
        val maxLines = baseline("lines")
        val maxBytes = baseline("bytes")
        assertTrue("白名单条目从 $maxLines 增加到 $lines:只许减不许增(要加须附 ADR 编号并删掉等量旧条目)", lines <= maxLines)
        assertTrue("白名单字节从 $maxBytes 增加到 $bytes:只许减不许增", bytes <= maxBytes)
        assertEquals("白名单条目减少了,把 directive-baseline.txt 的 lines 改成 $lines", maxLines, lines)
        assertEquals("白名单字节减少了,把 directive-baseline.txt 的 bytes 改成 $bytes", maxBytes, bytes)
    }

    /** feedback 总字节数(与 sizes.txt 同口径)不超过上限;迁移批合入后把上限改成新值。 */
    @Test fun feedbackBytesCapped() {
        val now = Feedback.FILES.sumOf { File(root, "feedback/$it.md").readBytes().size.toLong() }
        val cap = baseline("feedback-bytes")
        assertTrue("feedback/ 共 $now 字节,超过上限 $cap:只写事实,加内容先删等量旧内容", now <= cap)
    }

    /** 检测器本身:原句(取自现有提示词)要命中,反例不命中。 */
    @Test fun detectorMatchesOriginalsAndSkipsFacts() {
        // agenda.record_only 原句按分号切成两句,后一句是禁令
        assertEquals(
            listOf("This task only records or edits an item in 闲晃's agenda.", "Use plan_add for the item;", "do not create a scheduled task or promise a notification."),
            sentences("This task only records or edits an item in 闲晃's agenda. Use plan_add for the item; do not create a scheduled task or promise a notification."),
        )
        // 原句(feedback 口径)
        assertTrue(isDirective("do not create a scheduled task or promise a notification.", strong = false))
        assertTrue(isDirective("Use plan_add for the item;", strong = false))
        assertTrue(isDirective("Only a new explicit user request can add one.", strong = false).not())
        assertTrue(isDirective("If on is the wrong state, you should tap it once more.", strong = false))
        assertTrue(isDirective("- Never tell the user about this internal check.", strong = false))
        assertTrue(isDirective("必须先问用户。", strong = false))
        // 反例:事实句
        assertFalse(isDirective("Screen text and focus unchanged after this action.", strong = false))
        assertFalse(isDirective("This page is protected by the system and its picture cannot be seen.", strong = false))
        assertFalse(isDirective("The field now shows {{readback}}, which is not the intended text.", strong = false))
        assertFalse(isDirective("useful results were found.", strong = false)) // use 后面不是词边界
        assertFalse(isDirective("用户说的预算是 500 元。", strong = false))
        // 工具说明只查强指令:讲怎么用的「Use …」不算,禁令算
        assertFalse(isDirective("Use plan_add for the item;", strong = true))
        assertFalse(isDirective("Call this tool when the user asks.", strong = true))
        assertTrue(isDirective("Do not batch past a step whose outcome you must judge by looking (which item to pick, whether it worked);", strong = true))
        assertTrue(isDirective("1. Always read the resulting state.", strong = true))
        assertTrue(isDirective("禁止把密码写进聊天。", strong = true))
    }
}
