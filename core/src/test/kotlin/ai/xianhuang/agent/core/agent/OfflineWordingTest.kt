package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.ModelError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException

/**
 * 0.7.2.2 公共机 vv-122604:没插卡、关了 Wi-Fi,model_request_failed network ×4,App 显示
 * 「连接模型服务失败,重试后仍然不通。请检查网络和 Base URL。」——没说手机没联网,还对官方模型用户提 Base URL。
 */
class OfflineWordingTest {
    private fun reason(e: ModelError) = StopRules.modelFailed(e).reason

    @Test fun officialModelOfflineSaysPhoneIsOfflineAndCanContinue() {
        val r = reason(ModelError.Network(UnknownHostException("Unable to resolve host"), official = true))
        assertTrue(r, r.contains("没联网"))
        assertTrue(r, r.contains("联网后"))
        assertTrue(r, r.contains("接着做"))
        assertFalse(r, r.contains("Base URL"))
    }

    @Test fun officialModelOtherNetworkFailureNeverMentionsBaseUrl() {
        val r = reason(ModelError.Network(java.net.SocketTimeoutException("timeout"), official = true))
        assertFalse(r, r.contains("Base URL"))
        assertTrue(r, r.contains("接着做"))
    }

    @Test fun customModelStillPointsToBaseUrl() {
        val off = reason(ModelError.Network(java.net.ConnectException("refused")))
        assertTrue(off, off.contains("没联网"))
        assertTrue(off, off.contains("Base URL"))
        val other = reason(ModelError.Network())
        assertTrue(other, other.contains("Base URL"))
        assertFalse(other, other.contains("没联网"))
    }

    @Test fun asOfficialKeepsCause() {
        val e = ModelError.Network(UnknownHostException("x")).asOfficial()
        assertTrue(e.official && e.offline)
    }
}
