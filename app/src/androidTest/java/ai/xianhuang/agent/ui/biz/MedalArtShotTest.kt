package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.rn.BadgeFixtureHost
import ai.xianhuang.agent.rn.RnPage
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.7.1.2 勋章换 Figma 新图的前后对照截图(同一个测试在换图前后的包上各跑一次):
 * 1. [medalGrid]:九条成长线 + 总等级,L1~L10 亮图、灰图各一张(27dp;emulator-5780 屏宽只有 360dp,整张 352dp 才放得下)。
 * 2. [levelUpTotal]:升级弹窗卡,总等级升到 L3 / L7 / L8。
 * 3. [badgeDetailL9] / [badgeDetailL5]:RN 勋章详情(`XhBadge`)干饭雷达 L9 / L5,数据走测试桥。
 * 4. [meBadgeRowL9] / [meBadgeRowL5]:RN「我的」(`XhMe`)昵称下徽章行(总等级 + 佩戴的两枚)。
 * 截图存 App 外部目录 medal-art/。
 * RN 的两个方法各要一个新进程(测试桥只能装一次):`-e class ...#方法名` 分开跑。
 */
@RunWith(AndroidJUnit4::class)
class MedalArtShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var fixture: AutoCloseable? = null
    private var dark by mutableStateOf(false)

    private val lines = listOf(
        "TOTAL", "DINING_RADAR", "FUN_DETECTIVE", "PHOTO_SPOT_HUNTER", "GROWTH_AMBASSADOR",
        "DINING_FOODIE", "PLACE_PLAYER", "ACTIVE_DAYS", "ROUTE_PIONEER", "ROUTE_FIXER",
    )

    @After fun cleanup() {
        compose.runOnUiThread { compose.activity.setContentView(android.widget.FrameLayout(compose.activity)) }
        compose.waitForIdle()
        fixture?.close()
    }

    @Test fun medalGrid() {
        var lit by mutableStateOf(true)
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                // 不重建树:亮灰切换要靠 MedalImage 自己跟着 path 换图(0.7.1.2 修的旧图残留)
                PageBackground(Modifier.size(352.dp, 380.dp).testTag("shot")) {
                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (lit) "亮图" else "灰图", Modifier.width(52.dp), fontSize = 11.sp)
                            (1..10).forEach { Text("L$it", Modifier.width(29.dp), fontSize = 9.sp) }
                        }
                        lines.forEach { code ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(code.lowercase(), Modifier.width(52.dp), fontSize = 6.sp, lineHeight = 7.sp)
                                // 总等级没有灰图(只用亮图),灰图那张里 MedalImage 找不到图就空着
                                (1..10).forEach { lv -> Box(Modifier.width(29.dp)) { MedalImage(code, lv, lit, 27.dp) } }
                            }
                        }
                    }
                }
            }
        }
        save("medal-grid-lit", 1500)
        compose.runOnIdle { lit = false }
        save("medal-grid-unlit", 1500)
    }

    @Test fun levelUpTotal() {
        var level by mutableStateOf(3)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.size(375.dp, 700.dp).background(HuangerTheme.colors.bg).testTag("shot"), contentAlignment = Alignment.Center) {
                    // 同上:不重建,L3→L7→L8 靠 LevelArt 自己换图
                    LevelUpCard(listOf(UpgradeItem(null, "总等级", level)), animate = false)
                }
            }
        }
        for (lv in listOf(3, 7, 8)) {
            compose.runOnIdle { level = lv }
            save("levelup-total-l$lv", 1000)
        }
    }

    @Test fun badgeDetailL9() = badgeDetail(MEMBERSHIP_L9, 9)

    @Test fun badgeDetailL5() = badgeDetail(MEMBERSHIP_L5, 5)

    @Test fun meBadgeRowL9() = meBadgeRow(MEMBERSHIP_L9, 9)

    @Test fun meBadgeRowL5() = meBadgeRow(MEMBERSHIP_L5, 5)

    private fun badgeDetail(membership: String, lv: Int) {
        fixture = BadgeFixtureHost.install(compose.activity.application)
        BadgeFixtureHost.membership = membership
        compose.setContent {
            HuangerTheme(dark = dark) {
                Box(Modifier.fillMaxSize().testTag("shot")) { RnPage("XhBadge", mapOf("code" to "DINING_RADAR"), onBack = {}) }
            }
        }
        waitText("干饭雷达")
        save("badge-dining-radar-l$lv-light", 2000)
        compose.runOnIdle { dark = true }
        save("badge-dining-radar-l$lv-dark", 2000)
    }

    private fun meBadgeRow(membership: String, lv: Int) {
        fixture = BadgeFixtureHost.install(compose.activity.application)
        BadgeFixtureHost.membership = membership
        compose.setContent {
            HuangerTheme(dark = dark) {
                Box(Modifier.fillMaxSize().testTag("shot")) { RnPage("XhMe", emptyMap(), onBack = {}) }
            }
        }
        waitText("L$lv")
        save("me-badge-row-l$lv-light", 2500)
        compose.runOnIdle { dark = true }
        save("me-badge-row-l$lv-dark", 2500)
    }

    /**
     * 等 RN 页面画出 [text]。L9 的勋章详情 /「我的」页在模拟器上读无障碍树偶尔一直拿不到
     * (画面其实已经出来了),等不到就再多等几秒照拍,截图本身由人看对照图验收。
     */
    private fun waitText(text: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        try {
            waitTextOrThrow(automation, text)
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            android.util.Log.w("MedalArtShotTest", "没在无障碍树里等到「$text」,多等 3 秒照拍", e)
            Thread.sleep(3_000)
        }
    }

    private fun waitTextOrThrow(automation: android.app.UiAutomation, text: String) {
        compose.waitUntil(20_000) {
            fun has(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
                if (node == null) return false
                if (node.text?.contains(text) == true || node.contentDescription?.contains(text) == true) return true
                return (0 until node.childCount).any { has(node.getChild(it)) }
            }
            has(automation.rootInActiveWindow)
        }
    }

    private fun save(name: String, settleMs: Long = 600) {
        compose.waitForIdle()
        // 勋章图从 assets 异步读、RN 在自己的线程上画:等它画上
        Thread.sleep(settleMs)
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "medal-art").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        /** 合成数据:总等级 L9,干饭雷达 L9,开路人 L10;佩戴干饭雷达和开路人。 */
        const val MEMBERSHIP_L9 = """{"total":{"points":32000,"level":9,"display":"L9","nextGap":10000,
"thresholds":[100,300,800,2000,4500,8000,13000,20000,30000,42000]},
"tracks":[{"code":"DINING_RADAR","name":"干饭雷达","points":260,"level":9,"active":true,"display":"L9","nextGap":40,
"thresholds":[1,5,15,30,50,80,120,170,230,300],"maxLevelAt":"2026-11-18T02:00:00Z"},
{"code":"ROUTE_PIONEER","name":"开路人","points":320,"level":10,"active":true,"display":"L10","nextGap":null,
"thresholds":[1,5,15,30,43,80,120,170,230,300],"maxLevelAt":"2026-11-19T02:00:00Z"}],
"certifications":[],"featuredBadges":["DINING_RADAR","ROUTE_PIONEER"],"featuredMode":"MANUAL"}"""

        /** 合成数据:总等级 L5,干饭雷达 L5,开路人 L3;佩戴干饭雷达和开路人。 */
        const val MEMBERSHIP_L5 = """{"total":{"points":5000,"level":5,"display":"L5","nextGap":3000,
"thresholds":[100,300,800,2000,4500,8000,13000,20000,30000,42000]},
"tracks":[{"code":"DINING_RADAR","name":"干饭雷达","points":60,"level":5,"active":true,"display":"L5","nextGap":20,
"thresholds":[1,5,15,30,50,80,120,170,230,300],"maxLevelAt":null},
{"code":"ROUTE_PIONEER","name":"开路人","points":20,"level":3,"active":true,"display":"L3","nextGap":10,
"thresholds":[1,5,15,30,43,80,120,170,230,300],"maxLevelAt":null}],
"certifications":[],"featuredBadges":["DINING_RADAR","ROUTE_PIONEER"],"featuredMode":"MANUAL"}"""
    }
}
