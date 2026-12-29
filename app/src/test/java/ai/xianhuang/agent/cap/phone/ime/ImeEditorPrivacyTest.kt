package ai.xianhuang.agent.cap.phone.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 无障碍服务带着输入法标志,系统会把用户每个输入框的会话(startInput、编辑器信息)交给晃儿的服务。
 * 这里在源码上拦住:晃儿不接这些回调、不把编辑器信息写进日志、存储或上报;只在代打的那一下拿包名和类型来比对。
 */
class ImeEditorPrivacyTest {

    private fun src(path: String): String = File("src/main/java/ai/xianhuang/agent/$path").also {
        assertTrue("missing ${it.absolutePath}", it.exists())
    }.readText()

    private val imeFiles = listOf("cap/phone/ime/ImeChannel.kt", "cap/phone/ime/HuangerTypingIme.kt")
    private val a11yFiles = listOf("a11y/HuangerAccessibilityService.kt", "cap/phone/a11y/ScreenAccessibility.kt")

    /** 和编辑器内容、身份有关的名字;日志里出现就算泄露。 */
    private val editorWords = Regex("EditorInfo|editorInfo|attribute|packageName|inputType|fieldId|fieldName|hintText|Surrounding|surrounding|InitialText|\\btext\\b")

    @Test fun accessibilityServiceDoesNotHookInputSessions() {
        // 不覆写 onCreateInputMethod:系统给的 InputMethod 回调(startInput 等)晃儿一概不接
        for (f in a11yFiles) assertFalse("$f hooks the a11y input method", src(f).contains("onCreateInputMethod"))
    }

    @Test fun noEditorInfoInLogs() {
        for (f in imeFiles + a11yFiles) {
            src(f).lines().filter { it.contains("Log.") }.forEach { line ->
                assertFalse("$f logs editor info: ${line.trim()}", editorWords.containsMatchIn(line))
            }
        }
    }

    @Test fun editorInfoOnlyReadForTheComparison() {
        // currentInputEditorInfo 只用来取包名(比对目标 App)和类型(密码框不写)
        val uses = src("cap/phone/ime/ImeChannel.kt").lines().filter { it.contains("currentInputEditorInfo") }
        assertTrue(uses.isNotEmpty())
        uses.forEach { assertTrue("unexpected use: ${it.trim()}", it.contains("override val packageName") || it.contains("override val password")) }
        // 「晃儿代打」的 startInput 回调不看编辑器,只决定要不要切回原输入法
        val onStart = src("cap/phone/ime/HuangerTypingIme.kt").substringAfter("override fun onStartInput").substringBefore("\n    }")
        assertEquals(1, Regex("\\battribute\\b").findAll(onStart.substringAfter(")")).count())
    }

    @Test fun storesOnlyTheOriginalKeyboardId() {
        val channel = src("cap/phone/ime/ImeChannel.kt")
        val keys = Regex("put(String|Boolean|Int|Long)\\((\\w+)").findAll(channel).map { it.groupValues[2] }.toSet()
        assertEquals(setOf("KEY_ORIGINAL", "KEY_GUIDED"), keys)
    }

    @Test fun nothingReportedFromTheChannel() {
        for (f in imeFiles) {
            val s = src(f)
            for (word in listOf("Telemetry", "RunRecord", "events.jsonl", "upload", "record(")) assertFalse("$f reports via $word", s.contains(word))
        }
    }
}
