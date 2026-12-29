package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0724 §7-9:风控只认屏上真有的验证页,模型自己写的「验证码」不算。 */
class VerifyPageTest {
    private fun el(name: String, editable: Boolean = false, placeholder: String? = null, secret: Boolean = false) =
        UiElement("@e${name.hashCode()}", if (editable) "EditText" else "TextView", name, 0, 0, listOf(0, 0, 10, 10), null,
            clickable = false, editable = editable, scrollable = false, secret = secret, placeholder = placeholder)
    private fun snap(vararg e: UiElement) = ScreenSnapshot("s", "com.xunmeng.pinduoduo", e.toList(), 720, 1612)

    @Test fun emptyOrdersPageIsNotAVerifyPage() {
        // vivo-pdd-3-s3r2a3-044338 最后一屏:订单空、提示切换账号,没有任何验证页
        val s = snap(el("我的订单"), el("全部"), el("待付款"), el("没找到订单？试试切换账号"), el("【神舟】micro数据 先用后付 立减5元 券后 ¥ 2.99"))
        assertNull(VerifyPage.captcha(s))
        assertNull(VerifyPage.blocker(s))
        assertNull(VerifyPage.captcha(null))
    }

    @Test fun realVerifyPagesAreSeen() {
        assertEquals("captcha:安全验证", VerifyPage.captcha(snap(el("安全验证"), el("请拖动下方滑块完成拼图"))))
        assertTrue(VerifyPage.captcha(snap(el("向右滑动完成验证")))!!.startsWith("captcha:"))
        assertEquals("code_field:请输入短信验证码", VerifyPage.captcha(snap(el("", editable = true, placeholder = "请输入短信验证码"))))
        // 文字里提到「验证码」但不是输入框(如说明文字)不算验证页
        assertNull(VerifyPage.captcha(snap(el("验证码将发送到 138****0000"))))
    }

    @Test fun loginWallIsBlockerButNotCaptcha() {
        val s = snap(el("手机号登录"), el("", editable = true, secret = true))
        assertNull(VerifyPage.captcha(s))
        assertEquals("login:password_field", VerifyPage.blocker(s))
    }

    @Test fun samsungHealthChartA11ySlideHintIsNotCaptcha() {
        // R1-01(GD-6 回归): 三星健康步数图表的无障碍说明含「向右滑动」，绝不能误判为人机验证
        val shealth = ScreenSnapshot(
            "s_sh", "com.sec.android.app.shealth",
            listOf(
                el("步数"),
                el("图表, 自 12月5日 至 12月11日。用两根手指向左或向右滑动以获得更多信息"),
                el("总计 42,180 步"),
            ),
            1080, 2340,
        )
        assertNull(VerifyPage.captchaChallenge(shealth))
        assertNull(VerifyPage.captcha(shealth))
        // 普通页面仅有「向右滑动查看下一页」且无验证语境也不判验证码
        assertNull(VerifyPage.captchaChallenge(snap(el("向右滑动查看下一页"))))
        // 真滑块页（同屏含验证/拼图语境）仍正常识别
        assertEquals("向右滑动", VerifyPage.captchaChallenge(snap(el("拼图缺口"), el("向右滑动"))))
        assertEquals("向右拖动", VerifyPage.captchaChallenge(snap(el("滑块"), el("向右拖动"))))
    }

    @Test fun broadSafetyWordIsNoLongerSlideContext() {
        // 0.7.3.7 第十节:屏上只是带「安全」二字(账户安全、安全中心入口)不算验证语境,「向右滑动」照旧不当滑块
        assertNull(VerifyPage.captchaChallenge(snap(el("账户与安全"), el("向右滑动"))))
        assertNull(VerifyPage.captchaChallenge(snap(el("安全中心"), el("向右滑动查看更多"))))
        // 收窄后的「安全验证」「安全检查」仍算(必拦不退)
        assertEquals("向右滑动", VerifyPage.captchaChallenge(snap(el("请完成安全检查"), el("向右滑动"))))
        assertEquals("captcha:安全验证", VerifyPage.captcha(snap(el("安全验证"), el("向右滑动"))))
    }
}
