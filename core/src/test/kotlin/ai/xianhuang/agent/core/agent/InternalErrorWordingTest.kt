package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelHttp
import ai.xianhuang.agent.core.net.ProxyFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 闲晃自己出错(内部异常、服务暂停、要升级、服务一时不可用)时给用户的说法:说真实原因和该做的事,
 * 不把问题推给手机的系统设置。
 */
class InternalErrorWordingTest {
    private fun noSystemSettings(s: String) {
        assertFalse(s, "系统设置" in s)
        assertFalse(s, "检查权限" in s)
    }

    @Test fun unknownInternalErrorSaysItIsHuangersSideAndSuggestsRetryOrFeedback() {
        val r = StopRules.modelFailed(IllegalStateException("boom")).reason
        assertTrue(r, r.startsWith("晃儿这边出了问题(boom)"))
        assertTrue(r, "重试" in r && "反馈" in r && "不是手机设置的原因" in r)
        noSystemSettings(r)
        assertTrue(StopRules.modelFailed(IllegalStateException()).reason.contains("IllegalStateException"))
    }

    @Test fun retryableErrorsSayRetry() {
        listOf(ModelError.Server(503), ModelError.Network(), ModelError.StreamCut(), ModelError.RateLimited(null),
            ModelError.Proxy(ProxyFailure.Unreachable)).forEach { e ->
            val r = userReason(e)
            assertTrue(r, "重试" in r || "稍后再试" in r)
            noSystemSettings(r)
        }
        assertTrue(userReason(ModelError.Server(502)).contains("已自动重试"))
    }

    @Test fun serverRefusalIsQuotedAsIs() {
        assertEquals("服务维护中，预计 10 点恢复", userReason(ModelError.PolicyRefused("service_paused", "服务维护中，预计 10 点恢复")))
        assertEquals("当前版本过旧，请升级到 0.7.0", userReason(ModelError.PolicyRefused("upgrade_required", "当前版本过旧，请升级到 0.7.0")))
    }

    @Test fun serverRefusalWithoutWordingNamesTheRealCause() {
        val upgrade = userReason(ModelError.PolicyRefused("upgrade_required", ""))
        assertTrue(upgrade, "升级" in upgrade)
        val paused = userReason(ModelError.PolicyRefused("service_paused", ""))
        assertTrue(paused, "暂停" in paused && "稍后再试" in paused)
        val unknown = userReason(ModelError.PolicyRefused("whatever", ""))
        assertTrue(unknown, "whatever" in unknown)
        listOf(upgrade, paused, unknown).forEach(::noSystemSettings)
    }

    @Test fun upgradeRequiredFromGatewayIsAPolicyRefusalNotAuth() {
        val body = """{"error":{"code":"upgrade_required","message":"请升级闲晃"}}"""
        for (status in listOf(403, 426)) {
            val e = ModelHttp.openAiError(status, null, body, "m")
            assertTrue(e.toString(), e is ModelError.PolicyRefused)
            assertEquals("请升级闲晃", userReason(e))
        }
        val paused = ModelHttp.openAiError(503, null, """{"error":{"code":"service_paused","message":"暂停服务"}}""", "m")
        assertEquals("暂停服务", userReason(paused))
    }

    @Test fun modelSettingsPointToXianhuangsOwnSettingsNotTheSystem() {
        val r = userReason(ModelError.Auth())
        assertTrue(r, "闲晃的 设置 › 模型" in r)
        noSystemSettings(r)
    }
}
