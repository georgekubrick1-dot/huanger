package ai.xianhuang.agent.core.model

import ai.xianhuang.agent.core.agent.userReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.0.1:这一小时步数到上限、设备数到上限的说法:说清楚何时恢复,不再指向 App 里不存在的「设置 › 账号」申请入口。 */
class StepsLimitWordingTest {
    private val oldSteps = """{"error":{"code":"steps_limit","message":"这一小时操作手机的步数到上限了，休息一会儿再继续；需要更多可在「设置 › 账号」里申请"}}"""

    private fun refusal(status: Int, retryAfter: String?, body: String) =
        ModelHttp.openAiError(status, retryAfter, body, "huanger-main") as ModelError.PolicyRefused

    @Test fun oldServerWordingIsRewrittenWithRetryAfterMinutes() {
        val e = refusal(429, "1380", oldSteps)
        assertEquals("steps_limit", e.code)
        assertEquals("这一小时操作手机的步数用完了，约 23 分钟后恢复", e.detail)
        assertEquals("这一小时操作手机的步数用完了，约 23 分钟后恢复", userReason(e))
        // 不足一分钟、取整向上
        assertEquals("这一小时操作手机的步数用完了，1 分钟内恢复", refusal(429, "40", oldSteps).detail)
        assertEquals("这一小时操作手机的步数用完了，约 23 分钟后恢复", refusal(429, "1321", oldSteps).detail)
    }

    @Test fun retryAfterFallsBackToDetailsThenToNoTime() {
        val withDetails = """{"error":{"code":"steps_limit","message":"这一小时操作手机的步数到上限了，休息一会儿再继续；需要更多可在「设置 › 账号」里申请","details":{"retryAfterSec":600}}}"""
        assertEquals("这一小时操作手机的步数用完了，约 10 分钟后恢复", refusal(429, null, withDetails).detail)
        val none = refusal(429, null, oldSteps).detail
        assertEquals("这一小时操作手机的步数用完了，过一会儿会自动恢复", none)
        assertFalse(none.contains("设置 › 账号"))
    }

    @Test fun newServerWordingIsShownAsIs() {
        val body = """{"error":{"code":"steps_limit","message":"这一小时操作手机的步数用完了，约 7 分钟后恢复","details":{"retryAfterSec":400}}}"""
        assertEquals("这一小时操作手机的步数用完了，约 7 分钟后恢复", refusal(429, "400", body).detail)
    }

    @Test fun stepsLimitWithoutServerWordingStillSaysItRecovers() {
        val reason = userReason(ModelError.PolicyRefused("steps_limit", ""))
        assertEquals("这一小时操作手机的步数用完了，过一会儿会自动恢复", reason)
    }

    @Test fun deviceLimitPointsToTheRealEntry() {
        val old = """{"error":{"code":"device_limit","message":"这个账号已经在 3 台设备上用过了。换了手机请在闲晃「设置 › 账号」里申请解绑旧设备"}}"""
        val e = refusal(403, null, old)
        assertFalse(e.detail.contains("设置 › 账号"))
        assertTrue(e.detail.contains("「我的设备」"))
        val fresh = """{"error":{"code":"device_limit","message":"这个账号已经在 3 台设备上用过了。换了手机，请点侧栏顶上的会员卡进入账号页，在「我的设备」里申请解绑旧设备"}}"""
        assertTrue(refusal(403, null, fresh).detail.startsWith("这个账号已经在 3 台设备上用过了"))
        assertFalse(userReason(ModelError.PolicyRefused("device_limit", "")).contains("设置 › 账号"))
    }
}
