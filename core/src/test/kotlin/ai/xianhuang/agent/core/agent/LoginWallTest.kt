package ai.xianhuang.agent.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginWallTest {
    private fun j(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    @Test fun recognisesStructuredSignals() {
        assertTrue(LoginWall.hit(j("""{"ok":true,"verdict":"needs_sign_in"}""")))
        assertTrue(LoginWall.hit(j("""{"ok":true,"url":"https://passport.weibo.com/visitor?entry=x"}""")))
        assertTrue(LoginWall.hit(j("""{"ok":true,"url":"https://m.example.com/login?from=a"}""")))
        assertTrue(LoginWall.hit(j("""{"ok":true,"needsHuman":true,"takeoverReason":"login"}""")))
    }

    @Test fun ordinaryPagesAreNotWalls() {
        assertFalse(LoginWall.hit(j("""{"ok":true,"url":"https://m.weibo.cn/p/106003type=25"}""")))
        assertFalse(LoginWall.hit(j("""{"ok":true,"verdict":"ok","url":"https://www.example.com/blog/how-to-login-faster"}""")))
        assertFalse(LoginWall.hit(j("""{"ok":true,"needsHuman":true,"takeoverReason":"captcha"}""")))
    }
}
