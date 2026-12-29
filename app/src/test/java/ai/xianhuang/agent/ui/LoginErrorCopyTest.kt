package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.account.KickPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 「继续登录」被服务端拦下后登录页上要有明确提示(0.7.0.3)。 */
class LoginErrorCopyTest {
    @Test fun deviceAccountsLimitShowsServerSentenceOnThePage() {
        val e = HuangerError(403, "这台手机一个月内已经登录过 3 个账号，暂时不能再换账号", "device_accounts_limit")
        assertEquals("这台手机一个月内已经登录过 3 个账号，暂时不能再换账号", LoginErrorCopy.note(e))
        // 服务端没给原话(只有状态码)就用兜底文案,不留空
        assertEquals(LoginErrorCopy.DEVICE_ACCOUNTS_LIMIT_FALLBACK, LoginErrorCopy.note(HuangerError(403, "HTTP 403", "device_accounts_limit")))
        assertEquals(LoginErrorCopy.DEVICE_LIMIT_FALLBACK, LoginErrorCopy.note(HuangerError(403, "HTTP 403", "device_limit")))
    }

    @Test fun ticketExpiredAndGenericErrorsAreExplained() {
        assertEquals(LoginErrorCopy.TICKET_EXPIRED, LoginErrorCopy.note(HuangerError(410, "x", "ticket_expired")))
        assertEquals("网络不太好", LoginErrorCopy.note(RuntimeException("网络不太好")))
        assertEquals(LoginErrorCopy.GENERIC, LoginErrorCopy.note(RuntimeException("")))
    }

    @Test fun inviteAndKickConfirmKeepTheirOwnPages() {
        assertNull(LoginErrorCopy.note(HuangerError(403, "m", "invite_required", "t")))
        val p = KickPreview(1, listOf(KickPreview.Device("vivo X100", 1)))
        assertNull(LoginErrorCopy.note(HuangerError(409, "m", "kick_confirm", "t", kick = p)))
    }

    @Test fun confirmFailureGoesThroughTheSameNoteAsTheOtherLogins() {
        val src = File("src/main/java/ai/xianhuang/agent/ui/LoginScreen.kt").readText()
        assertTrue(src.contains("loginNote = LoginErrorCopy.note(e)"))
        assertTrue(src.contains("""testTag("login-note")"""))
        val confirm = src.substringAfter("account.confirmLogin(").substringBefore("kickBusy = false")
        assertTrue("继续登录失败要走 onLoginError", confirm.contains(".onFailure { e -> kick = null; onLoginError(e) }"))
    }
}
