package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiWindowTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 S6(R4-05):系统框、网页、协议页上的「允许 / 同意」按整屏语境认,认出来之后按安全中心的统一设置走
 * (智能授权只管系统框里 App 场景需要的那一项,别的照常先问)。屏幕照真机读屏的结构造(App 名、网址是编的)。
 */
class PermissionRequestContextTest {
    private var n = 0
    private fun e(name: String, b: List<Int>, clickable: Boolean = false, role: String = "android.widget.TextView") =
        UiElement("@e${++n}", role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null, clickable, false, false)
    private fun button(name: String, b: List<Int>) = e(name, b, clickable = true, role = "android.widget.Button")
    private fun shot(pkg: String, title: String?, vararg el: UiElement) = ScreenSnapshot("s${++n}", pkg, el.toList(), 1080, 2400,
        windows = listOf(UiWindowTree(1, "application", 1, title, null, true, true, emptyList())))

    /** 荣耀:系统设置弹出「某某运动健康想要开启蓝牙。」(包是系统设置,窗口不是 system,按钮没有授权框的 id)。 */
    @Test fun appAskingToTurnOnBluetoothIsAPermissionDialog() {
        val s = shot("com.android.settings", "蓝牙配对请求", e("某某运动健康想要开启蓝牙。", listOf(152, 851, 846, 877)),
            button("拒绝", listOf(97, 897, 482, 951)), button("允许", listOf(516, 897, 902, 951)))
        val hit = AskFirst.permission(s, s.elements.last())!!
        assertEquals(AskFirst.Kind.Permission, hit.kind)
        assertEquals("permission:nearby", hit.category)
        assertEquals("某某运动健康", hit.app)
        assertTrue("系统框:智能授权按场景判", hit.dialog)
        assertFalse("运动健康不在智能授权的场景里,照常先问", SmartGrant.allows(hit))
        assertNull("拒绝照常点", AskFirst.permission(s, s.elements[1]))
    }

    /** UC:网页「https://m.example-tq.cn/需要获取您的地理位置」,拒绝 / 允许。 */
    @Test fun aWebPageAskingForLocationIsAsked() {
        val s = shot("com.UCMobile", null, e("获取地理位置信息", listOf(200, 398, 915, 425)),
            e("https://m.example-tq.cn/需要获取您的地理位置", listOf(121, 465, 879, 516)),
            button("拒绝", listOf(135, 536, 486, 586)), button("允许", listOf(514, 536, 865, 586)))
        val hit = AskFirst.permission(s, s.elements.last())!!
        assertEquals("permission:location", hit.category)
        assertEquals("m.example-tq.cn", hit.app)
        assertFalse("网站不是系统授权框,智能授权不放行", hit.dialog || SmartGrant.allows(hit))
        assertNull(AskFirst.permission(s, s.elements[2]))
    }

    /** 不多问(不影响办成效率):App 自己的引导框、没有请求句的确认框,照旧不按授权问。 */
    @Test fun ownPrimersAndPlainDialogsAreUnchanged() {
        val primer = shot("com.example.food", null, e("为了推荐附近门店，需要获取您的位置", listOf(100, 400, 900, 460)),
            button("拒绝", listOf(100, 500, 480, 560)), button("允许", listOf(520, 500, 900, 560)))
        assertNull(AskFirst.permission(primer, primer.elements.last()))
        val plain = shot("com.android.settings", null, e("确定要恢复默认设置吗？", listOf(100, 400, 900, 460)),
            button("拒绝", listOf(100, 500, 480, 560)), button("允许", listOf(520, 500, 900, 560)))
        assertNull(AskFirst.permission(plain, plain.elements.last()))
        assertNull("只有允许、没有拒绝的不是请求框", AskFirst.request(shot("com.android.settings", null,
            e("某某想要开启蓝牙", listOf(100, 400, 900, 460)), button("允许", listOf(520, 500, 900, 560)))))
    }

    /** 高德「悦享模式用户服务协议」上的「同意并继续悦享之旅」按同意协议先问;「暂不同意」、没有协议字样的屏照常点。 */
    @Test fun agreeAndContinueWithASuffixIsAgreeingToTerms() {
        val s = shot("com.autonavi.minimap", "高德地图", e("悦享模式用户服务协议", listOf(0, 528, 803, 563)),
            e("您在使用前，请仔细阅读相关用户协议，当您点击同意，即表示您已经理解并同意该条款。", listOf(56, 604, 944, 671)),
            e("同意并继续悦享之旅", listOf(56, 777, 944, 827), clickable = true), e("暂不同意", listOf(56, 842, 944, 877), clickable = true))
        val hit = LoginAsk.hit(s.elements[2], s, emptyList())
        assertNotNull(hit)
        assertEquals(AskFirst.Kind.Login, hit!!.kind)
        assertNull(LoginAsk.hit(s.elements[3], s, emptyList()))
        val noTerms = shot("com.autonavi.minimap", null, e("同意并继续悦享之旅", listOf(56, 777, 944, 827), clickable = true))
        assertNull(LoginAsk.hit(noTerms.elements[0], noTerms, emptyList()))
    }
}
