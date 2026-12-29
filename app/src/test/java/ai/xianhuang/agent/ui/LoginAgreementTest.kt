package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.ResFileTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** 0.6.14 OPPO A3x:登录页没勾协议点登录,页面上什么提示都没有。0.7.3.5 起「获取验证码」也要先勾协议。 */
class LoginAgreementTest {
    @Test fun notAgreedBlocksWithTip() {
        assertEquals(R.string.login_agree_first, LoginAgreement.blockTip(agreed = false))
        assertNull(LoginAgreement.blockTip(agreed = true))
    }

    /** 勾了协议点发码 / 登录:请求发出之前先记下已同意隐私政策(之后请求才带设备信息);没勾不记。 */
    @Test fun tickedActionRecordsConsentBeforeProceeding() {
        var recorded = 0
        assertEquals(R.string.login_agree_first, LoginAgreement.proceed(agreed = false) { recorded++ })
        assertEquals(0, recorded)
        assertNull(LoginAgreement.proceed(agreed = true) { recorded++ })
        assertEquals(1, recorded)
    }

    private val screen = java.io.File("src/main/java/ai/xianhuang/agent/ui/LoginScreen.kt").readText()

    /** 从 [start] 起的那一段代码,到这一层的右花括号为止。 */
    private fun block(start: String): String {
        val i = screen.indexOf(start)
        assertTrue("找不到 $start", i >= 0)
        var depth = 0
        for (j in screen.indexOf('{', i) until screen.length) {
            when (screen[j]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return screen.substring(i, j + 1)
            }
        }
        error("$start 没有收尾")
    }

    /**
     * 0.7.3.5 真机回归 R5(红米):没勾协议也能点「获取验证码」,手机号这时已经发到服务端。
     * 「获取验证码」和登录一样先过协议这一关:没勾时只提示,不发请求、不开始倒计时、不改任何状态。
     */
    @Test fun sendCodeIsBlockedUntilAgreed() {
        val send = block("val sendCode: () -> Unit = send@{")
        val gate = send.indexOf("if (!agreedOrNudge()) return@send")
        assertTrue(send, gate >= 0)
        for (effect in listOf("sending = true", "countdown = 60", "codeFocus.requestFocus()", "account.sendCode(phone)")) {
            val at = send.indexOf(effect)
            assertTrue("$effect 不在发码这一段里", at >= 0)
            assertTrue("$effect 排在协议检查前面", at > gate)
        }
        // 按钮点的就是这一段,没有绕开它直接发码的地方
        assertTrue(screen.contains("Modifier.clickable(enabled = canSend, onClick = sendCode)"))
        assertEquals(1, Regex("""account\.sendCode\(""").findAll(screen).count())
        // 能不能点仍只看手机号和倒计时:没勾时点得动,点了有提示(不是按钮发灰、没反应)
        assertTrue(screen.contains("val canSend = phoneOk && countdown == 0 && !busy && !sending"))
    }

    /** 提示用的是登录那一句,协议那一行照样抖:走的是同一个 agreedOrNudge。 */
    @Test fun sendCodeNudgesWithTheSameTipAsLogin() {
        val nudge = block("fun agreedOrNudge(): Boolean {")
        assertTrue(nudge, nudge.contains("LoginAgreement.proceed(agreed) { ai.xianhuang.agent.account.PrivacyGate.recordLoginAgreement(context) } ?: return true"))
        assertTrue(nudge, nudge.contains("agreeNudge += 1"))
        assertTrue(nudge, nudge.contains("toast(context.getString(tip))"))
    }

    /** 登录页上每一处把手机号、授权交给服务端的调用,前面都先过协议这一关(发码、验证码登录、一键登录、微信登录)。 */
    @Test fun everyServerCallOnTheLoginPageIsBehindTheAgreement() {
        val calls = Regex("""account\.(sendCode|login|loginOneKey|loginWechat)\(""").findAll(screen).toList()
        assertEquals(listOf("sendCode", "login", "loginOneKey", "loginWechat"), calls.map { it.groupValues[1] })
        val gates = Regex("""if \(!agreedOrNudge\(\)\) return@""").findAll(screen).map { it.range.first }.toList()
        assertEquals(calls.size, gates.size)
        // 一一对应:第 n 处检查在第 n 处调用前面、在上一处调用后面
        calls.forEachIndexed { n, call ->
            assertTrue(call.value, gates[n] < call.range.first)
            if (n > 0) assertTrue(call.value, gates[n] > calls[n - 1].range.first)
        }
    }

    /**
     * 登录页一打开(还没勾协议)只问服务端开没开微信登录、查装没装微信,不初始化微信 SDK;
     * SDK 在点「微信登录」、过了协议这一关之后才注册。
     */
    @Test fun wechatSdkIsNotTouchedBeforeAgreement() {
        assertTrue(screen.contains("LaunchedEffect(Unit) { if (!ai.xianhuang.agent.BuildConfig.STORE) wechat = ai.xianhuang.agent.account.WechatLogin.available(context) }"))
        val login = java.io.File("src/main/java/ai/xianhuang/agent/account/WechatLogin.kt").readText()
        val start = login.indexOf("suspend fun available(context: Context)")
        val available = login.substring(start, login.indexOf("\n    }\n", start))
        for (sdk in listOf("WXAPIFactory", "registerApp", "isWXAppInstalled")) assertTrue("available 里不该有 $sdk", sdk !in available)
        assertTrue(available.contains("WechatPay.installed(context)"))
        assertTrue(login.contains("val a = registered(context) ?: return null"))
        assertEquals("微信 SDK 只在 registered 里创建", 1, Regex("""WXAPIFactory\.createWXAPI\(""").findAll(login).count())
        val tap = screen.indexOf("WechatLogin.authorize(context)")
        assertTrue(tap > 0 && screen.lastIndexOf("if (!agreedOrNudge()) return@OnboardPill", tap) in 0 until tap)
    }

    /** 抖动从 0 出发、回到 0,时间递增,左右都抖到,幅度不超过 12dp。 */
    @Test fun shakeGoesBothWaysAndSettles() {
        val k = LoginAgreement.shakeKeyframes()
        assertEquals(0 to 0f, k.first())
        assertEquals(LoginAgreement.SHAKE_MS to 0f, k.last())
        assertTrue(k.zipWithNext().all { (a, b) -> a.first < b.first })
        assertTrue(k.any { it.second < 0f } && k.any { it.second > 0f })
        assertTrue(k.all { kotlin.math.abs(it.second) <= 12f })
    }

    /** 十种界面语言都有这句,互不相同(没把英文原样抄过去)。 */
    @Test fun tipInEveryLanguage() {
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt", "values-ru", "values-in")
        val shown = folders.map { f -> ResFileTexts(f, Locale.ROOT).strings["login_agree_first"] ?: error("$f 缺 login_agree_first") }
        assertEquals(folders.size, shown.toSet().size)
        assertEquals("请先阅读并同意用户协议和隐私政策", ResFileTexts.chinese.string(R.string.login_agree_first, emptyArray()))
    }
}
