package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.FailureCode
import ai.xianhuang.agent.core.agent.FailureTexts
import ai.xianhuang.agent.core.agent.GuardWhy
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** 失败码按界面语言出字(移植 Mika 3442bc68c 的 TaskFailureCopyTest)。 */
class TaskFailureCopyTest {
    private val folders = listOf(
        "values" to "en", "values-zh" to "zh", "values-b+zh+Hant" to "zh-Hant", "values-ja" to "ja", "values-ko" to "ko",
        "values-es" to "es", "values-pt" to "pt", "values-ru" to "ru", "values-ar" to "ar", "values-in" to "in",
    )

    /** 每种失败码(含有无原话、有无模型名的各个分支)的样本;参数里放可辨认的原话,检查它确实进了文案。 */
    private val samples: List<Pair<FailureCode, List<String>>> = listOf(
        FailureCode.StepLimit(37) to listOf("37"),
        FailureCode.CloseoutNoResult to emptyList(),
        FailureCode.NoNewData(4) to listOf("4"),
        FailureCode.CloseoutBudget to emptyList(),
        FailureCode.UserAbsent to emptyList(),
        FailureCode.HardLimit to emptyList(),
        FailureCode.TaskTokenLimit to emptyList(),
        FailureCode.Settled to emptyList(),
        FailureCode.SegmentFailed to emptyList(),
        FailureCode.CloseoutGuard to emptyList(),
        FailureCode.HostLimit to emptyList(),
        FailureCode.NoAnswer to emptyList(),
        FailureCode.ToolCallAsText to emptyList(),
        FailureCode.Internal("BoomX") to listOf("BoomX"),
        FailureCode.ModelAuth to emptyList(),
        FailureCode.IllegalHeader to emptyList(),
        FailureCode.QuotaExceeded to emptyList(),
        FailureCode.TaskBudget(9001) to listOf("9001"),
        FailureCode.DailyBudget("ProvZ", 7777) to listOf("ProvZ", "7777"),
        FailureCode.ProactiveBudget to emptyList(),
        FailureCode.ServiceSaid("saidW") to listOf("saidW"),
        FailureCode.ModelNotFound("", "") to emptyList(),
        FailureCode.ModelNotFound("modelQ", "") to listOf("modelQ"),
        FailureCode.ModelNotFound("", "saidW") to listOf("saidW"),
        FailureCode.ModelNotFound("modelQ", "saidW") to listOf("modelQ", "saidW"),
        FailureCode.ModelNotAvailable("modelQ") to listOf("modelQ"),
        FailureCode.ModelNotAvailable("") to emptyList(),
        FailureCode.ToolsUnsupported("modelQ") to listOf("modelQ"),
        FailureCode.ContextTooLong to emptyList(),
        FailureCode.ContentRefused to emptyList(),
        FailureCode.ContentBlocked to emptyList(),
        FailureCode.BadResponse("", inStream = true, official = false, gateway = null) to emptyList(),
        FailureCode.BadResponse("saidW", inStream = false, official = false, gateway = null) to listOf("saidW"),
        FailureCode.BadResponse("", inStream = false, official = false, gateway = "gateG") to listOf("gateG"),
        FailureCode.BadResponse("saidW", inStream = false, official = true, gateway = null) to listOf("saidW"),
        FailureCode.BadResponse("", inStream = false, official = true, gateway = null) to emptyList(),
        FailureCode.BadResponse("", inStream = false, official = true, gateway = "gateG") to listOf("gateG"),
        FailureCode.ModelRateLimited to emptyList(),
        FailureCode.Network(offline = true, official = true) to emptyList(),
        FailureCode.Network(offline = true, official = false) to emptyList(),
        FailureCode.Network(offline = false, official = true) to emptyList(),
        FailureCode.Network(offline = false, official = false) to emptyList(),
        FailureCode.ProxyUnreachable to emptyList(),
        FailureCode.ProxyAuthFailed to emptyList(),
        FailureCode.Server(503) to listOf("503"),
        FailureCode.StreamCut to emptyList(),
        FailureCode.ChatGptLimitReached to emptyList(),
        FailureCode.ChatGptNotEligible("") to emptyList(),
        FailureCode.ChatGptNotEligible("saidW") to listOf("saidW"),
        FailureCode.SignInExpired("AcctX") to listOf("AcctX"),
        FailureCode.AccountPlanNotAllowed("AcctX", "") to listOf("AcctX"),
        FailureCode.AccountPlanNotAllowed("AcctX", "saidW") to listOf("AcctX", "saidW"),
        FailureCode.Cancelled to emptyList(),
        FailureCode.Aborted to emptyList(),
        FailureCode.GuardStop("same_spot", GuardWhy.SameSpot, "spotT") to listOf("same_spot", "spotT"),
    ) + GuardWhy.entries.map { FailureCode.GuardStop("codeC", it) to listOf("codeC") }

    @Test fun everyFailureCodeHasTextWithItsArgumentsInEveryLanguage() {
        val previous = UiText.source
        try {
            folders.forEach { (folder, tag) ->
                UiText.source = ResFileTexts(folder, Locale.forLanguageTag(tag))
                samples.forEach { (code, args) ->
                    val text = failureText(code)
                    assertTrue("$folder $code", text.isNotBlank())
                    assertFalse("$folder $code: $text", Regex("""%\d*\$?[sd]""").containsMatchIn(text))
                    // 数字按语言写,和 %d 一样按该语言格式化后再比
                    args.map { a -> a.toLongOrNull()?.let { String.format(Locale.forLanguageTag(tag), "%d", it) } ?: a }
                        .forEach { assertTrue("$folder $code lacks $it: $text", text.contains(it)) }
                }
            }
        } finally {
            UiText.source = previous
        }
    }

    /** 简体中文资源和 core 没装翻译时的中文一字不差:评测、单测看到的就是用户看到的。 */
    @Test fun simplifiedChineseMatchesCoreFallback() {
        val previous = UiText.source
        try {
            UiText.source = ResFileTexts.chinese
            samples.forEach { (code, _) -> assertEquals("$code", FailureTexts.fallback(code), failureText(code)) }
        } finally {
            UiText.source = previous
        }
    }

    /** 装上翻译后,带码的失败按界面语言出字;不带码的(模型自己写的理由、旧记录)原样。 */
    @Test fun codedFailuresFollowTheSelectedLanguage() {
        val previous = UiText.source
        try {
            UiText.source = ResFileTexts.english
            FailureTexts.localized = { failureText(it) }
            val step = FailureTexts.failed(FailureCode.StepLimit(12), FailKind.StepLimit)
            assertEquals("Reached the 12-step limit; the task is not finished.", step.reason)
            assertEquals(FailureCode.StepLimit(12), step.code)
        } finally {
            FailureTexts.localized = null
            UiText.source = previous
        }
    }
}
