package ai.xianhuang.agent.core.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 允许晃儿智能授权(0.7.2.2):场景表只放行最小必要的权限;明写始终、设置页、认不出的 App 一律不放。 */
class SmartGrantTest {
    private fun hit(app: String?, perm: String, scope: AskFirst.GrantScope? = AskFirst.GrantScope.WhileUsing, dialog: Boolean = true, always: Boolean = false) =
        AskFirst.Hit(AskFirst.Kind.Permission, "permission:$perm", perm, app = app, scope = scope, dialog = dialog, explicitAlways = always)

    @Test fun scenesGetLocationOnly() {
        for (app in listOf("高德地图", "百度地图", "滴滴出行", "花小猪打车", "美团", "饿了么", "美团外卖", "肯德基", "哈啰", "墨迹天气", "com.autonavi.minimap", "com.sankuai.meituan")) {
            assertTrue(app, SmartGrant.allows(hit(app, "location")))
            for (other in listOf("camera", "microphone", "contacts", "photos", "phone", "sms", "calendar", "notifications", "any"))
                assertFalse("$app $other", SmartGrant.allows(hit(app, other)))
        }
        assertEquals(setOf("location"), SmartGrant.permissionsFor("高德地图"))
    }

    @Test fun otherAppsAndUnknownAreNotCovered() {
        for (app in listOf("微信", "支付宝", "淘宝", "抖音", "招商银行", null, "")) assertFalse("$app", SmartGrant.allows(hit(app, "location")))
    }

    @Test fun onlyMinimalScopeOnRuntimeDialog() {
        assertTrue(SmartGrant.allows(hit("高德地图", "location", AskFirst.GrantScope.Once)))
        assertTrue(SmartGrant.allows(hit("高德地图", "location", AskFirst.GrantScope.Always, always = false)))
        assertFalse(SmartGrant.allows(hit("高德地图", "location", AskFirst.GrantScope.Always, always = true)))
        assertFalse(SmartGrant.allows(hit("高德地图", "location", null)))
        assertFalse(SmartGrant.allows(hit("高德地图", "location", dialog = false)))
        // 别的先问类别一律不归它管
        for (k in AskFirst.Kind.entries.filter { it != AskFirst.Kind.Permission })
            assertFalse(k.name, SmartGrant.allows(hit("高德地图", "location").copy(kind = k)))
    }

    @Test fun explicitAlwaysIsReadFromTheButton() {
        assertTrue(AskFirst.explicitAlways("始终允许", null))
        assertTrue(AskFirst.explicitAlways("Allow all the time", null))
        assertTrue(AskFirst.explicitAlways(null, "com.android.permissioncontroller:id/permission_allow_always_button"))
        assertFalse(AskFirst.explicitAlways("允许", null))
        assertFalse(AskFirst.explicitAlways("仅在使用中允许", null))
        assertFalse(AskFirst.explicitAlways("不允许", null))
    }
}
