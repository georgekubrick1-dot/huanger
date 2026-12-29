package ai.xianhuang.agent.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.14 荣耀 X60 GT RC2-4:「查看所有权限」点了 3 次没效果,一路试到 no_progress。连着两次没效果就提醒交给用户。 */
class PermissionPageTapsTest {
    private fun effect(kind: String): JsonObject = Json.parseToJsonElement("""{"ok":true,"effect":{"kind":"$kind"}}""").jsonObject
    private val pc = "com.android.permissioncontroller"

    @Test fun twoNoEffectTapsOnAPermissionPageNudgeOnce() {
        val t = PermissionPageTaps()
        assertFalse(t.after(pc, effect("no_effect")))
        assertTrue(t.after(pc, effect("no_effect")))
        // 本任务只提醒一次
        assertFalse(t.after(pc, effect("no_effect")))
    }

    @Test fun anEffectiveTapOrAnotherAppResetsTheCount() {
        val t = PermissionPageTaps()
        assertFalse(t.after(pc, effect("no_effect")))
        assertFalse(t.after(pc, effect("done")))
        assertFalse(t.after(pc, effect("no_effect")))
        assertFalse(t.after("com.baidu.BaiduMap", effect("no_effect")))
        assertFalse(t.after("com.hihonor.permissioncontroller", effect("no_effect")))
        assertTrue(t.after("com.hihonor.permissioncontroller", effect("no_effect")))
    }

    @Test fun ordinaryAppsAreNotAffected() {
        val t = PermissionPageTaps()
        repeat(5) { assertFalse(t.after("com.jingdong.app.mall", effect("no_effect"))) }
        assertFalse(t.after(null, effect("no_effect")))
    }
}
