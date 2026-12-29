package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiWindowTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.2 荣耀回归 P1-2(run 20261122-114415-qwtznm):智能授权开着,百度地图在副屏上弹出 com.android.permissioncontroller 的
 * 位置授权框,无障碍树读不到(elements 为空,窗口只剩标题「是否允许“百度地图”获取此设备的位置信息？」,其余是 OCR)。
 * 先问关卡走「认不出落点」那条路,命中里没有档位和 dialog,[SmartGrant.allows] 判不出,照旧弹先问卡。
 * 现在按落点处的 OCR 字认档位:系统授权框 + 「仅使用期间允许 / 本次使用允许」+ 地图类 App 要位置 → 智能授权放行;
 * 别的权限、「始终允许」、只写「允许」、认不出落点、设置页、不是权限控制器的包照旧先问。
 */
class SmartGrantTreeBlindTest {
    private val title = "是否允许“百度地图”获取此设备的位置信息？"
    private val ocr = listOf("位置权限使用说明", "是否允许“百度地图”获取此设备的位置信", "息?", "精确位置", "模糊位置", "仅使用期间允许", "本次使用允许", "禁止")

    private fun dialog(pkg: String? = "com.android.permissioncontroller", windowTitle: String = title) = ScreenSnapshot(
        "p1", pkg, emptyList(), 1200, 2664,
        windows = listOf(UiWindowTree(13367, "application", 0, windowTitle, null, true, true, emptyList())))

    @Test fun whileUsingOnTheBaiduMapLocationDialogIsSmartGranted() {
        val hit = AskFirst.dialogHit(dialog(), ocr, pressed = "仅使用期间允许")
        assertEquals("location", hit.subject)
        assertEquals("百度地图", hit.app)
        assertEquals(AskFirst.GrantScope.WhileUsing, hit.scope)
        assertTrue(hit.dialog)
        assertTrue(SmartGrant.allows(hit))
        assertTrue(SmartGrant.allows(AskFirst.dialogHit(dialog(), ocr, pressed = "本次使用允许")))
    }

    // run 20261122-132811-9ir1iy:荣耀上 OCR 把「仅使用期间允许」读成「仅使用期问允许」,不能因此落成「始终」档
    @Test fun ocrMisreadOfWhileUsingStillCountsAsWhileUsing() {
        val misread = listOf(title, "仅使用期问允许", "本次使用允许", "禁止")
        val hit = AskFirst.dialogHit(dialog(), misread, pressed = "仅使用期问允许")
        assertEquals(AskFirst.GrantScope.WhileUsing, hit.scope)
        assertTrue(SmartGrant.allows(hit))
        assertEquals(AskFirst.GrantScope.Always, AskFirst.scopeOf("始终允许", null))
        assertFalse(SmartGrant.allows(AskFirst.dialogHit(dialog(), misread, pressed = "始终允许")))
    }

    @Test fun anythingElseStillAsksFirst() {
        // 认不出落点 / 落点是拒绝 / 只写「允许」/ 写着「始终允许」
        assertFalse(SmartGrant.allows(AskFirst.dialogHit(dialog(), ocr)))
        assertFalse(SmartGrant.allows(AskFirst.dialogHit(dialog(), ocr, pressed = "禁止")))
        assertFalse(SmartGrant.allows(AskFirst.dialogHit(dialog(), ocr, pressed = "允许")))
        assertFalse(SmartGrant.allows(AskFirst.dialogHit(dialog(), ocr, pressed = "始终允许")))
        // 别的权限(相机)、别的 App(场景不需要位置)
        val camera = "是否允许“百度地图”使用相机拍摄照片和录制视频？"
        assertFalse(SmartGrant.allows(AskFirst.dialogHit(dialog(windowTitle = camera), listOf(camera, "仅使用期间允许"), pressed = "仅使用期间允许")))
        val notes = "是否允许“备忘录”获取此设备的位置信息？"
        assertFalse(SmartGrant.allows(AskFirst.dialogHit(dialog(windowTitle = notes), listOf(notes, "仅使用期间允许"), pressed = "仅使用期间允许")))
        // 不是权限控制器的包(App 自己画的仿系统框)
        val fake = AskFirst.dialogHit(dialog(pkg = "com.baidu.BaiduMap"), ocr, pressed = "仅使用期间允许")
        assertFalse(fake.dialog)
        assertFalse(SmartGrant.allows(fake))
        // 权限控制器里的设置页(没有授权问句)
        val settings = AskFirst.dialogHit(dialog(windowTitle = "位置信息权限"), listOf("位置信息权限", "仅使用期间允许", "每次询问", "不允许"), pressed = "仅使用期间允许")
        assertFalse(SmartGrant.allows(settings))
    }
}
