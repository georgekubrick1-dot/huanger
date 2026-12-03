package ai.xianhuang.agent.account

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.OneKeyLogin.Outcome
import ai.xianhuang.agent.account.OneKeyLogin.Reason
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import ai.xianhuang.agent.i18n.tr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 一键登录:能不能拉起授权页的判定、SDK 结果码怎么落到结果、每种原因的提示。 */
class OneKeyLoginTest {
    private fun gate(secret: Boolean = true, on: Boolean = true, sim: Boolean? = true, data: Boolean? = true, env: Boolean = true) =
        OneKeyLogin.gate(secret, on, sim, data) { env }

    @Test
    fun allReadyOpensAuthPage() = assertNull(gate())

    @Test
    fun noSecretOrBackendOffIsClosed() {
        assertEquals(Reason.Closed, gate(secret = false))
        assertEquals(Reason.Closed, gate(on = false))
        // 没开放时先说没开放,不去说卡和数据
        assertEquals(Reason.Closed, gate(on = false, sim = false, data = false, env = false))
    }

    @Test
    fun sdkDecidesAndLocalReadingsOnlyPickTheTip() {
        // SDK 说能用就拉起,本机读到没卡/没数据也不拦(读错的 ROM 不能把能用的挡掉)
        assertNull(gate(sim = false, data = false))
        assertEquals(Reason.NoSim, gate(env = false, sim = false))
        assertEquals(Reason.NoSim, gate(env = false, sim = false, data = false))
        assertEquals(Reason.NoMobileData, gate(env = false, data = false))
        assertEquals(Reason.Failed, gate(env = false))
        assertEquals(Reason.Failed, gate(env = false, sim = null, data = null))
    }

    @Test
    fun closedSkipsSdk() {
        var called = false
        assertEquals(Reason.Closed, OneKeyLogin.gate(true, false, true, true) { called = true; true })
        assertFalse("没开放就不调 SDK", called)
    }

    @Test
    fun sdkResultCodes() {
        assertEquals(Outcome.Token("tk"), OneKeyLogin.outcomeOf("600000", "tk"))
        assertEquals(Outcome.Fail(Reason.Failed), OneKeyLogin.outcomeOf("600000", ""))
        // 授权页拉起、点了协议等中间状态继续等
        assertNull(OneKeyLogin.outcomeOf("600001", null))
        assertNull(OneKeyLogin.outcomeOf("700002", null))
        assertEquals(Outcome.Fail(Reason.Cancelled), OneKeyLogin.outcomeOf("700000", null))
        assertEquals(Outcome.Fail(Reason.Cancelled), OneKeyLogin.outcomeOf("700001", null))
        assertEquals(Outcome.Fail(Reason.NoSim), OneKeyLogin.outcomeOf("600007", null))
        assertEquals(Outcome.Fail(Reason.NoMobileData), OneKeyLogin.outcomeOf("600008", null))
        // 包名签名和密钥对不上(600017)、超时、未知码都按失败
        assertEquals(Outcome.Fail(Reason.Failed), OneKeyLogin.outcomeOf("600017", null))
        assertEquals(Outcome.Fail(Reason.Failed), OneKeyLogin.outcomeOf(null, null))
    }

    @Test
    fun eachReasonHasItsOwnTip() {
        UiText.source = ResFileTexts.chinese
        assertEquals("一键登录暂未开放，请用验证码登录", OneKeyLogin.tip(Reason.Closed))
        assertEquals("没有检测到手机卡，请用验证码登录", OneKeyLogin.tip(Reason.NoSim))
        assertEquals(Reason.entries.size, Reason.entries.map(OneKeyLogin::tipRes).toSet().size)
        assertEquals(tr(R.string.onekey_cancelled), OneKeyLogin.tip(Reason.Cancelled))
    }

    @Test
    fun serverRejectionIsShownAsWritten() {
        // 0.7.0.0 F2:后端 400「一键登录凭证无效，请改用验证码登录」要原样给用户看
        val bad = HuangerError(400, "一键登录凭证无效，请改用验证码登录", "invalid_onekey_token")
        assertEquals("一键登录凭证无效，请改用验证码登录", OneKeyLogin.serverNote(bad))
        assertFalse(OneKeyLogin.isDetour(bad))
        // 不是服务端的错(断网等)没有现成说明,界面用「没登成」的通用提示
        assertNull(OneKeyLogin.serverNote(java.io.IOException("timeout")))
        assertNull(OneKeyLogin.serverNote(HuangerError(500, " ")))
    }

    @Test
    fun inviteAndKickConfirmAreNotFailures() {
        val invite = HuangerError(403, "需要邀请码", "invite_required", ticket = "t")
        val kick = HuangerError(409, "在线已满", "kick_confirm", ticket = "t", kick = KickPreview(3, listOf(KickPreview.Device("Pixel", 1L))))
        assertTrue(OneKeyLogin.isDetour(invite))
        assertTrue(OneKeyLogin.isDetour(kick))
        assertNull(OneKeyLogin.serverNote(invite))
        assertNull(OneKeyLogin.serverNote(kick))
    }
}
