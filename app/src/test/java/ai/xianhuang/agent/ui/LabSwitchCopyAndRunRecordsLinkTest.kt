package ai.xianhuang.agent.ui

import ai.xianhuang.agent.i18n.ResFileTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * 0.7.1(r4/r5 观察):实验开关的说明按此刻开没开写,不再开着时还写「默认关」;
 * 运行记录只在设置里(0.7.2.1 起安全中心不再列)。
 */
class LabSwitchCopyAndRunRecordsLinkTest {
    private val settings get() = File("src/main/java/ai/xianhuang/agent/ui/SettingsScreen.kt").readText()
    private val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-es", "values-pt", "values-ru", "values-in", "values-ar")

    /**
     * 0.7.2.1 验收:「锁屏后继续」走 LabSwitchRow,曾用 Material3 Switch(52×32),比同组 HuangerSwitch(44×26)大一圈。
     * 设置、任务运行、人格、安全中心、应用权限这些设计库 2.0 页面里的开关一律是 HuangerSwitch。
     */
    @Test fun settingsSwitchesAreAllHuangerSwitch() {
        val pages = listOf("SettingsScreen.kt", "SettingsSubPages.kt", "PersonaScreen.kt", "SafetyCenterScreen.kt", "AppPermissionsScreen.kt")
        pages.forEach { name ->
            val src = File("src/main/java/ai/xianhuang/agent/ui/$name").readText()
            assertFalse(name, src.contains("material3.Switch("))
            assertFalse(name, src.contains("import androidx.compose.material3.Switch\n"))
        }
        val lab = settings.substringAfter("internal fun LabSwitchRow(").substringBefore("\n}\n")
        assertTrue(lab, lab.contains("HuangerSwitch(on, onChange"))
    }

    /**
     * 开关的说明都按开、关两种状态选文案(UHID 另有不可用原因)。0.7.2.1:「只显示最近 5 步」删掉;删除前也先问我在安全中心 › 操作安全,
     * 副标题照旧按开没开写;任务运行页没有「确认与安全」组;「常规外卖直接推到付款」连开关、存储一起删掉。
     */
    @Test fun everyLabSwitchSubtitleFollowsItsState() {
        assertFalse(settings.contains("settings_process_recent"))
        val center = File("src/main/java/ai/xianhuang/agent/safety/SafetyCenter.kt").readText()
        assertTrue(center, center.contains("if (f.askBeforeDelete) R.string.settings_ask_delete_on else R.string.settings_ask_delete_off"))
        val sub = File("src/main/java/ai/xianhuang/agent/ui/SettingsSubPages.kt").readText()
        assertFalse(sub.contains("WorkConfirmGroup"))
        assertFalse(sub.contains("R.string.settings_ask_delete"))
        assertFalse(sub.contains("R.string.work_system_settings"))
        // 「常规外卖直接推到付款」0.7.2.1 连开关、存储一起删(pay-card):设置页和字符串里都不再有
        assertFalse(sub.contains("routine_food_pay") || sub.contains("routineFoodPay"))
        assertFalse(settings.contains("routine_food_pay") || settings.contains("routineFoodPay"))
        // 实验功能里只剩副屏 UHID
        val exp = settings.substringAfter("GroupLabel(stringResource(R.string.settings_experiments))").substringBefore("GroupLabel(")
        assertTrue(exp, exp.contains("UhidInputRow(") && !exp.contains("LabSwitchRow("))
        val uhid = settings.substringAfter("fun UhidInputRow(").substringBefore("\n}\n")
        assertTrue(uhid.contains("on -> stringResource(R.string.settings_uhid_on)"))
    }

    /** 开着时的说明不写「默认…」,10 种语言都有开、关两条。 */
    @Test fun onCopyNeverSaysDefault() {
        folders.forEach { f ->
            val t = ResFileTexts(f, Locale.ROOT).strings
            for (k in listOf("settings_ask_delete")) {
                assertTrue("$f ${k}_on", t["${k}_on"].orEmpty().isNotBlank())
                assertTrue("$f ${k}_off", t["${k}_off"].orEmpty().isNotBlank())
            }
            assertFalse("$f", t.containsKey("settings_process_recent_on"))
            assertFalse("$f", t.containsKey("settings_routine_food_pay"))
        }
        val zh = ResFileTexts("values-zh", Locale.ROOT).strings
        listOf("settings_ask_delete_on", "settings_uhid_on").forEach { assertFalse(it, "默认" in zh.getValue(it)) }
    }

    /** 0.7.2.1:安全中心不再有「运行记录」一行;设置里的运行记录照旧,返回回到设置首页。 */
    @Test fun runRecordsOnlyInSettingsNotInSafetyCenter() {
        val safety = File("src/main/java/ai/xianhuang/agent/ui/SafetyCenterScreen.kt").readText()
        assertFalse(safety.contains("onOpenRunRecords"))
        assertFalse(safety.contains("Item.Log"))
        val main = File("src/main/java/ai/xianhuang/agent/ui/MainActivity.kt").readText()
        assertFalse(main.contains("settingsStart = SettingsPage.RunRecords"))
        assertTrue(settings.contains("onOpenRunRecords = { page = SettingsPage.RunRecords }"))
        assertTrue(settings.contains("SettingsPage.RunRecords -> RunRecordsScreen(onBack = toHome, onOpenRun = onOpenRun)"))
        assertEquals(SettingsPage.Home, SettingsPage.RunRecords.parent())
    }
}
