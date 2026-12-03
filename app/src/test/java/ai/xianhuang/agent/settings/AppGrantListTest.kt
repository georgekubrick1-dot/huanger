package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.action.AskFirst
import android.content.pm.PackageInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.2.2 应用授权列表:按 App 列已授权(系统)、晃儿授权的(记录)、以后允许智能授权的;都空的 App 不列。 */
class AppGrantListTest {
    private fun g(app: String, perm: String, at: Long, by: String = "smart") = AskFirstStore.SystemGrant(app, perm, AskFirst.GrantScope.WhileUsing, by, at)

    @Test fun grantedKindsReadsOnlyGrantedRuntimePermissions() {
        val req = arrayOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.CAMERA", "android.permission.INTERNET", "android.permission.READ_MEDIA_IMAGES")
        val flags = intArrayOf(PackageInfo.REQUESTED_PERMISSION_GRANTED, 0, PackageInfo.REQUESTED_PERMISSION_GRANTED, PackageInfo.REQUESTED_PERMISSION_GRANTED)
        assertEquals(setOf("location", "photos"), AppGrantList.grantedKinds(req, flags))
        assertEquals(emptySet<String>(), AppGrantList.grantedKinds(null, null))
    }

    @Test fun buildsThreeKindsPerApp() {
        val apps = listOf(
            AppGrantList.App("com.autonavi.minimap", "高德地图", setOf("location", "microphone")),
            AppGrantList.App("com.tencent.mm", "微信", setOf("camera")),
            AppGrantList.App("com.example.calc", "计算器", emptySet()),
        )
        val records = listOf(g("高德地图", "location", 2), g("高德地图", "location", 1, "once"), g("滴滴出行", "location", 3))
        val rows = AppGrantList.build(apps, records) { SmartGrantFor(it) }
        // 晃儿动过的在前,只有系统授权的在后
        assertEquals(setOf("高德地图", "滴滴出行"), rows.take(2).map { it.label }.toSet())
        assertEquals("微信", rows[2].label)
        val amap = rows.first { it.label == "高德地图" }
        val didi = rows.first { it.label == "滴滴出行" }
        assertEquals(listOf("location", "microphone"), amap.granted)
        assertEquals(1, amap.byHuanger.size)
        assertEquals("smart", amap.byHuanger.single().by)
        assertEquals(listOf("location"), amap.smart)
        // 晃儿点过、对不上本机 App 的单列(没有包名、没有系统授权)
        assertNull(didi.packageName)
        assertTrue(didi.granted.isEmpty())
        assertEquals(listOf("location"), didi.smart)
        // 微信:只有系统授权
        assertEquals(listOf("camera"), rows[2].granted)
        assertTrue(rows[2].smart.isEmpty())
    }

    private fun SmartGrantFor(app: String?) = ai.xianhuang.agent.core.action.SmartGrant.permissionsFor(app)
}
