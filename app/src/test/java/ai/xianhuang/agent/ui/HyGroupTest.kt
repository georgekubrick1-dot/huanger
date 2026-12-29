package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HyGroupTest {
    private fun plan(vararg installed: String) = HyGroup.plan { it in installed }

    @Test fun linkIsEnterpriseWechatGroup() {
        assertTrue(HyGroup.URL.startsWith("https://work.weixin.qq.com/gm/"))
    }

    @Test fun attemptCarriesViewIntentWithPackage() {
        val a = plan(HyGroup.WECHAT).first()
        assertEquals(HyGroup.Kind.WechatLink, a.kind)
        assertEquals("android.intent.action.VIEW", a.action)
        assertEquals("android.intent.category.BROWSABLE", a.category)
        assertEquals(HyGroup.URL, a.uri)
        assertEquals("com.tencent.mm", a.pkg)
        assertEquals(0x10000000, a.flags)
    }

    @Test fun wechatOnlyFallsBackToWechatHomeThenBrowser() {
        assertEquals(
            listOf(HyGroup.Kind.WechatLink, HyGroup.Kind.WechatApp, HyGroup.Kind.Browser),
            plan(HyGroup.WECHAT).map { it.kind },
        )
        // 不用 weixin://dl/scan(第三方拉起落到「当前页面无法访问」),打开微信首页
        val app = plan(HyGroup.WECHAT)[1]
        assertNull(app.uri)
        assertEquals("com.tencent.mm", app.pkg)
    }

    @Test fun weworkTriedBeforeWechatHomeWhenInstalled() {
        assertEquals(
            listOf(HyGroup.Kind.WechatLink, HyGroup.Kind.WeworkLink, HyGroup.Kind.WechatApp, HyGroup.Kind.Browser),
            plan(HyGroup.WECHAT, HyGroup.WEWORK).map { it.kind },
        )
        assertEquals(listOf(HyGroup.Kind.WeworkLink, HyGroup.Kind.Browser), plan(HyGroup.WEWORK).map { it.kind })
    }

    @Test fun nothingInstalledGoesToBrowserWithoutPackage() {
        val p = plan()
        assertEquals(1, p.size)
        assertEquals(HyGroup.Kind.Browser, p[0].kind)
        assertEquals(HyGroup.URL, p[0].uri)
        assertNull(p[0].pkg)
    }

    @Test fun openStopsAtFirstSuccess() {
        val tried = mutableListOf<HyGroup.Kind>()
        // 微信打不开 https 链接(没注册 work.weixin.qq.com),微信首页能拉起
        val opened = HyGroup.open(plan(HyGroup.WECHAT)) { tried += it.kind; it.kind == HyGroup.Kind.WechatApp }
        assertEquals(HyGroup.Kind.WechatApp, opened?.kind)
        assertEquals(listOf(HyGroup.Kind.WechatLink, HyGroup.Kind.WechatApp), tried)
    }

    @Test fun allFailReturnsNull() {
        assertNull(HyGroup.open(plan(HyGroup.WECHAT)) { false })
    }

    @Test fun hints() {
        val p = plan(HyGroup.WECHAT, HyGroup.WEWORK).associateBy { it.kind }
        assertEquals(HyGroup.Hint.None, HyGroup.hint(p[HyGroup.Kind.WechatLink]))
        assertEquals(HyGroup.Hint.None, HyGroup.hint(p[HyGroup.Kind.WeworkLink]))
        assertEquals(HyGroup.Hint.PickFromAlbum, HyGroup.hint(p[HyGroup.Kind.WechatApp]))
        assertEquals(HyGroup.Hint.ScreenshotToScan, HyGroup.hint(p[HyGroup.Kind.Browser]))
        assertEquals(HyGroup.Hint.ScreenshotToScan, HyGroup.hint(null))
    }
}
