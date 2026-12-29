package ai.xianhuang.agent.settings

import ai.xianhuang.agent.i18n.ChineseTexts
import org.junit.Rule
import ai.xianhuang.agent.ui.AgendaHeadsUpCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadsUpSwitchTest {
    @get:Rule val texts = ChineseTexts()

    @Test fun brandsMapToTheirSwitch() {
        val cases = mapOf(
            ("Xiaomi" to "Redmi") to HeadsUpSwitch.Xiaomi,
            ("Xiaomi" to "POCO") to HeadsUpSwitch.Xiaomi,
            ("HUAWEI" to "HUAWEI") to HeadsUpSwitch.HuaweiHonor,
            ("HONOR" to "HONOR") to HeadsUpSwitch.HuaweiHonor,
            ("OPPO" to "OPPO") to HeadsUpSwitch.Oppo,
            ("OnePlus" to "OnePlus") to HeadsUpSwitch.Oppo,
            ("realme" to "realme") to HeadsUpSwitch.Oppo,
            ("vivo" to "vivo") to HeadsUpSwitch.Vivo,
            ("vivo" to "iQOO") to HeadsUpSwitch.Vivo,
            ("samsung" to "samsung") to HeadsUpSwitch.Samsung,
            ("Google" to "google") to HeadsUpSwitch.Other,
            ("LENOVO" to "Lenovo") to HeadsUpSwitch.Other,
            (null to null) to HeadsUpSwitch.Other,
            // 厂商名认不出(代工)时看品牌名
            ("unknown-odm" to "Redmi") to HeadsUpSwitch.Xiaomi,
        )
        cases.forEach { (k, v) -> assertEquals("$k", v, HeadsUpSwitch.of(k.first, k.second)) }
    }

    @Test fun onlyBrandRomSwitchesAreHidden() {
        assertTrue(HeadsUpSwitch.Xiaomi.hiddenSwitch && HeadsUpSwitch.HuaweiHonor.hiddenSwitch && HeadsUpSwitch.Oppo.hiddenSwitch && HeadsUpSwitch.Vivo.hiddenSwitch)
        assertFalse(HeadsUpSwitch.Samsung.hiddenSwitch)
        assertFalse(HeadsUpSwitch.Other.hiddenSwitch)
    }

    /** 中文叫法按 2026-11 核对的各家官方说法。 */
    @Test fun chineseNamesPerBrand() {
        assertEquals("悬浮通知", AgendaHeadsUpCopy.switchName(HeadsUpSwitch.Xiaomi))
        assertEquals("横幅通知", AgendaHeadsUpCopy.switchName(HeadsUpSwitch.HuaweiHonor))
        assertEquals("横幅通知", AgendaHeadsUpCopy.switchName(HeadsUpSwitch.Oppo))
        assertEquals("悬浮通知", AgendaHeadsUpCopy.switchName(HeadsUpSwitch.Vivo))
        assertEquals("显示为弹出窗口", AgendaHeadsUpCopy.switchName(HeadsUpSwitch.Samsung))
        assertEquals("在屏幕上弹出", AgendaHeadsUpCopy.switchName(HeadsUpSwitch.Other))
        // 只剩读不到的品牌开关:不下结论,「如果没弹出来」再去看
        assertEquals("如果日程到点时没在屏幕顶部弹出，点「去看看」，在闲晃的通知设置里打开「悬浮通知」；已经开着就不用管。",
            AgendaHeadsUpCopy.hint(HeadsUpStep.OpenBrandSwitch, HeadsUpSwitch.Xiaomi))
        assertEquals("去看看", AgendaHeadsUpCopy.go(HeadsUpStep.OpenBrandSwitch))
        assertEquals("知道了", AgendaHeadsUpCopy.later(HeadsUpStep.OpenBrandSwitch))
        // 缺闹钟和提醒:说那一项,并说清和悬浮通知不是同一个开关
        assertEquals("让日程提醒准时到", AgendaHeadsUpCopy.title(HeadsUpStep.OpenExactAlarm))
        assertEquals("点「去开启」，打开「允许设置闹钟和提醒」。它和通知里的「悬浮通知」不是同一个开关。",
            AgendaHeadsUpCopy.hint(HeadsUpStep.OpenExactAlarm, HeadsUpSwitch.Xiaomi))
        assertEquals("去开启", AgendaHeadsUpCopy.go(HeadsUpStep.OpenExactAlarm))
        assertEquals("点「去开启」，打开「日程提醒」的「在屏幕上弹出」。", AgendaHeadsUpCopy.hint(HeadsUpStep.OpenChannel, HeadsUpSwitch.Other))
        assertEquals("日程到点时在屏幕顶部弹出提醒，不会错过。", AgendaHeadsUpCopy.BODY)
        assertEquals("去开启", AgendaHeadsUpCopy.GO)
        assertEquals("以后再说", AgendaHeadsUpCopy.LATER)
    }
}
