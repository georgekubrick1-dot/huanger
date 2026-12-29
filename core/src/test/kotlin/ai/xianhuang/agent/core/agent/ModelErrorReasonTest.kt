package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.ModelError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelErrorReasonTest {
    /** 找不到模型:知道模型名时说清是哪个、去哪改、模型名大概长什么样;不知道时退回一般的说法。 */
    @Test fun modelNotFoundNamesTheModel() {
        assertEquals(
            "模型「gemini」在这个服务商那里不存在。去设置 › 模型,检查模型名(要填完整的模型 ID,比如 Gemini 的模型名类似 gemini-flash-latest)或改用对应的预设。",
            StopRules.modelFailed(ModelError.ModelNotFound("gemini")).reason,
        )
        assertEquals("找不到该模型,请到设置 › 模型检查模型名和 Base URL 是否正确。", StopRules.modelFailed(ModelError.ModelNotFound()).reason)
        assertEquals("找不到模型「gemini」", ModelError.ModelNotFound("gemini").message)
    }

    /** 404 也可能是网关、中转服务在说别的:有原话时照原话说、不断定模型不存在,句末的点不重复;没有原话时和上面一样。 */
    @Test fun modelNotFoundCarriesWhatTheServerSaid() {
        assertEquals(
            "调用模型「group/rpa」时服务端回复：none of group/rpa's models is ready。可能是模型名不对，或者服务那边暂时不可用。" +
                "去设置 › 模型,检查模型名(要填完整的模型 ID,比如 Gemini 的模型名类似 gemini-flash-latest)或改用对应的预设。",
            StopRules.modelFailed(ModelError.ModelNotFound("group/rpa", "none of group/rpa's models is ready")).reason,
        )
        assertEquals(
            "服务端回复：The model `x` does not exist。可能是模型名不对，或者服务那边暂时不可用。请到设置 › 模型检查模型名和 Base URL 是否正确。",
            StopRules.modelFailed(ModelError.ModelNotFound("", "The model `x` does not exist.")).reason,
        )
        val said = StopRules.modelFailed(ModelError.ModelNotFound("m", "gone")).reason
        assertFalse(said.contains("不存在"))
    }

    /** 引在句中的服务端原话,三种带原话的失败都只去掉末尾一个句号;截短的省略号不动。 */
    @Test fun quotedServerTextDropsOneTrailingPeriod() {
        fun reasons(detail: String) = listOf(
            StopRules.modelFailed(ModelError.ModelNotFound("m", detail)).reason,
            StopRules.modelFailed(ModelError.ChatGptNotEligible(detail)).reason,
            StopRules.modelFailed(ModelError.AccountPlanNotAllowed("ChatGPT", detail)).reason,
        )
        reasons("Not allowed.").forEach { assertTrue(it, it.contains("Not allowed。") && !it.contains("Not allowed.")) }
        reasons("不允许。").forEach { assertTrue(it, it.contains("不允许。") && !it.contains("不允许。。")) }
        reasons("Not allowed").forEach { assertTrue(it, it.contains("Not allowed。")) }
        reasons("Too long…").forEach { assertTrue(it, it.contains("Too long…。")) }
        reasons("Wait...").forEach { assertTrue(it, it.contains("Wait...。")) }
    }

    /** 这个账号用不了的模型、不支持工具的模型:说清是哪个、去哪换,或到服务商后台开通。 */
    @Test fun modelNotAvailableNamesTheModel() {
        assertEquals(
            "模型「qwen-max」这个账号没开通或没权限用。去设置 › 模型换一个模型，或到服务商后台开通。",
            StopRules.modelFailed(ModelError.ModelNotAvailable("qwen-max", "not activated")).reason,
        )
        assertEquals(
            "模型「gemma」不支持调用工具,晃儿干活要靠工具。去设置 › 模型换一个会调用工具的模型。",
            StopRules.modelFailed(ModelError.ToolsUnsupported("gemma")).reason,
        )
    }

    /** 断流有自己的说法、不提 Base URL;真的解析不了(格式对不上)才提示检查 Base URL 和接口类型。 */
    @Test fun streamCutIsNotBlamedOnConfiguration() {
        val cut = StopRules.modelFailed(ModelError.StreamCut()).reason
        assertTrue(cut.contains("连接就在上游被断开了"))
        assertTrue(cut.contains("重试后"))
        assertFalse(cut.contains("Base URL"))
        assertFalse(cut.contains("接口类型"))
        assertTrue(StopRules.modelFailed(ModelError.BadResponse("流式响应不是合法 JSON")).reason.contains("请检查 Base URL 和接口类型是否匹配"))
        // 流式途中的坏帧:重试过仍不行,说是中转或服务商一时出错,不叫用户查 Base URL
        val stream = StopRules.modelFailed(ModelError.BadResponse("流式响应不是合法 JSON", inStream = true)).reason
        assertTrue(stream, stream.contains("流式回复途中"))
        assertFalse(stream, stream.contains("Base URL"))
    }

    /** 0.7.0.0 线上:官方网关 400「工具太多」被说成「无法解析…请检查 Base URL」。内置模型优先照服务端 error.message 说且绝不提 Base URL;自配模型优先展示服务端原话并保留 Base URL 提示。 */
    @Test fun officialGateway4xxShowsServerMessageNotBaseUrl() {
        val body = """{"error":{"code":"bad_request","message":"请求参数不正确","requestId":"x","details":[{"path":"tools","message":"Too big: expected array to have <=128 items"}]}}"""
        val official = ai.xianhuang.agent.core.model.ModelHttp.openAiError(400, null, body, "huanger", official = true)
        val reason = StopRules.modelFailed(official).reason
        assertTrue(reason, reason.contains("请求参数不正确"))
        assertTrue(reason, reason.contains("128"))
        assertFalse(reason, reason.contains("Base URL"))
        assertFalse(reason, reason.contains("接口类型"))

        // 自定义模型收到 JSON 4xx:优先展示 error.message,同时保留「请检查 Base URL 和接口类型是否匹配」
        val own = ai.xianhuang.agent.core.model.ModelHttp.openAiError(400, null, body, "gpt", official = false)
        val ownReason = StopRules.modelFailed(own).reason
        assertTrue(ownReason, ownReason.contains("请求参数不正确"))
        assertTrue(ownReason, ownReason.contains("请检查 Base URL 和接口类型是否匹配"))

        // 内置官方模型即使收到非 JSON 4xx(如反向代理 HTML 400/413)或响应解析异常,也绝不误导用户去检查 Base URL
        val raw = ai.xianhuang.agent.core.model.ModelHttp.openAiError(400, null, "<html>400 Bad Request</html>", "huanger", official = true)
        val rawReason = StopRules.modelFailed(raw).reason
        assertFalse(rawReason, rawReason.contains("Base URL"))
        assertFalse(rawReason, rawReason.contains("接口类型"))
        assertTrue(rawReason, rawReason.contains("不是你的设置问题"))

        // 顶层 message 或字符串 error 也能提取原话
        val topMsg = ai.xianhuang.agent.core.model.ModelHttp.openAiError(422, null, """{"message":"参数校验未通过。"}""", "huanger", official = true)
        val topReason = StopRules.modelFailed(topMsg).reason
        assertTrue(topReason, topReason.contains("参数校验未通过。"))
        assertFalse(topReason, topReason.contains("参数校验未通过。。"))
        assertFalse(topReason, topReason.contains("Base URL"))
    }

    /** 界面装了翻译后,core 产出的失败说明按失败码取界面文案;码和参数原样带着(移植 Mika 3442bc68c)。 */
    @Test fun installedTranslationRendersEveryStopRule() {
        try {
            FailureTexts.localized = { "L:$it" }
            assertEquals("L:${FailureCode.StepLimit(5)}", StopRules.stepLimit(5).reason)
            assertEquals(FailureCode.NoAnswer, StopRules.noAnswer().code)
            assertEquals(FailureCode.Server(502), StopRules.modelFailed(ModelError.Server(502)).code)
            assertTrue(StopRules.modelFailed(ModelError.Server(502)).reason.startsWith("L:Server"))
            assertTrue(StopRules.modelFailed(IllegalStateException("x")).code is FailureCode.Internal)
            assertEquals(FailureCode.TaskTokenLimit, StopRules.closeoutFailed(Closeout.TokenLimit, 10).code)
            assertEquals(FailureCode.Network(offline = false, official = true), StopRules.modelFailed(ModelError.Network(official = true)).code)
        } finally {
            FailureTexts.localized = null
        }
    }

    /** 闲晃服务端的原话(按规则拒绝、网关限流说法)不翻译,原样显示。 */
    @Test fun serviceWordingStaysVerbatim() {
        val said = StopRules.modelFailed(ModelError.RateLimited(null, "操作太快了，请稍后再试")).code
        assertEquals(FailureCode.ServiceSaid("操作太快了，请稍后再试"), said)
    }
}
