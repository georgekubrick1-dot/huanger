package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.account.KickPreview
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 登录前预检(0.6.17):服务端 kick_confirm 的 details 解析与弹窗文案。 */
class KickConfirmTest {
    private fun details(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun parsesDevicesAndLimit() {
        val p = KickPreview.parse(details("""{"limit":3,"devices":[{"device":"Redmi K70","lastActiveAt":1794631000000},{"device":null,"lastActiveAt":5}]}"""))!!
        assertEquals(3, p.limit)
        assertEquals(listOf(KickPreview.Device("Redmi K70", 1794631000000), KickPreview.Device(null, 5)), p.devices)
    }

    @Test
    fun noDevicesMeansNoPreview() {
        assertNull(KickPreview.parse(null))
        assertNull(KickPreview.parse(details("""{"limit":3,"devices":[]}""")))
        assertNull(KickPreview.parse(details("""{"ticket":"x"}""")))
    }

    @Test
    fun needsKickConfirmOnlyWithTicketAndDevices() {
        val p = KickPreview(1, listOf(KickPreview.Device("vivo X100", 1)))
        assertTrue(HuangerError(409, "m", "kick_confirm", "t", kick = p).needsKickConfirm)
        assertFalse(HuangerError(409, "m", "kick_confirm", null, kick = p).needsKickConfirm)
        assertFalse(HuangerError(409, "m", "kick_confirm", "t").needsKickConfirm)
        assertFalse(HuangerError(403, "m", "invite_required", "t", kick = p).needsKickConfirm)
    }

    @Test
    fun copyNamesDeviceAndLastActive() {
        // 北京时间 2026-11-14 12:00
        val now = 1794628800000L
        val p = KickPreview(3, listOf(KickPreview.Device("Redmi K70", now - 2 * 3_600_000L)))
        assertEquals("这个账号最多同时在 3 台手机上登录。继续登录会让下面这台手机下线：", KickCopy.intro(p))
        assertEquals("Redmi K70，今天 10:00 用过", KickCopy.line(p.devices[0], now))
        assertEquals("一台未知型号的手机，5 分钟前用过", KickCopy.line(KickPreview.Device(null, now - 5 * 60_000L), now))
        assertEquals("刚刚还在用", KickCopy.lastActive(now - 1000, now))
        assertEquals("昨天 23:30 用过", KickCopy.lastActive(now - 12 * 3_600_000L - 30 * 60_000L, now))
        assertEquals("11月10日 08:00 用过", KickCopy.lastActive(now - 4 * 86_400_000L - 4 * 3_600_000L, now))
        assertEquals("最近活跃时间不详", KickCopy.lastActive(0, now))
        val two = KickPreview(1, listOf(KickPreview.Device("a", 1), KickPreview.Device("b", 2)))
        assertEquals("这个账号最多同时在 1 台手机上登录。继续登录会让下面 2 台手机下线：", KickCopy.intro(two))
    }
}
