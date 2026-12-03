package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.Problem
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 新抽屉(Figma「闲晃 App 2.0」浅 4021:17775 / 深 4043:3302):浅色、深色、手机操作没就绪三种各截一张,
 * 存到 App 外部目录 drawer-shots/(adb pull 出来和设计稿比);没就绪时「去准备」走 onPrepare。
 * 另有系统字体大小四档的侧栏截图和等级徽章特写,以及徽章文字不随字体大小变的检查。
 */
@RunWith(AndroidJUnit4::class)
class DrawerDesignTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val ready = Prerequisites.Check(emptyList())
    private val notReady = Prerequisites.Check(listOf(Problem.Accessibility(AccessibilityState.Off)))

    private var dark by mutableStateOf(false)
    private var check by mutableStateOf(ready)
    private var prepared = 0

    private fun host() {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(296.dp).height(760.dp).testTag("shot")) {
                    ChatDrawer(
                        check, DrawerSections(emptyList(), emptyList()), canSwitch = true,
                        onNew = {}, onMemory = {}, onBrowser = {}, onSettings = {}, onOpen = {},
                        onPrepare = { prepared++ },
                        eventBanner = null,
                    )
                }
            }
        }
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "drawer-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun shots() {
        host()
        save("ready-light")
        dark = true
        save("ready-dark")
        check = notReady
        save("prepare-dark")
        dark = false
        save("prepare-light")
    }

    /** 登录了、是会员时的点数卡(设计稿「高级会员 · 12/7 到期 · 40,847 点可用」),浅/深各一张。 */
    @Test fun quotaShots() {
        val until = java.time.LocalDate.now().plusDays(27).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val p = ai.xianhuang.agent.account.HuangerPoints(daily = 0.0, usedToday = 0.0, remaining = 40847.0, member = 45000.0, memberUntil = until)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(296.dp).background(drawerPalette().page).padding(16.dp).testTag("shot")) {
                    DrawerQuotaCardContent(p) {}
                }
            }
        }
        save("quota-light")
        dark = true
        save("quota-dark")
    }

    @Test fun textColorsFollowThemeWithoutChangingLightAppearance() {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                androidx.compose.foundation.layout.Column(Modifier.width(296.dp)) {
                    DrawerLevelBadge(4)
                    Box(Modifier.height(170.dp)) {
                        DrawerShortcutCard(ai.xianhuang.agent.R.drawable.drawer_routebook, "路线", "路线说明", Modifier.width(140.dp)) {}
                    }
                    DrawerQuotaCardContent(null) {}
                }
            }
        }
        fun textColor(node: androidx.compose.ui.test.SemanticsNodeInteraction): androidx.compose.ui.graphics.Color {
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(results) }
            return results.single().layoutInput.style.color
        }
        for (isDark in listOf(false, true, false)) {
            compose.runOnIdle { dark = isDark }
            compose.waitForIdle()
            assertEquals(
                androidx.compose.ui.graphics.Color(if (isDark) 0xFFC0C0C0 else 0xFF656565),
                textColor(compose.onNodeWithTag("drawer-level-text", useUnmergedTree = true)),
            )
            assertEquals(
                androidx.compose.ui.graphics.Color(if (isDark) 0xFFC0C0C0 else 0xFF656565),
                textColor(compose.onNodeWithText("路线说明", useUnmergedTree = true)),
            )
            assertEquals(
                androidx.compose.ui.graphics.Color(0xFFFD6715),
                textColor(compose.onNodeWithTag("drawer-user-membership", useUnmergedTree = true)),
            )
        }
    }

    @Test fun illustratedEntriesKeepTheirDestinations() {
        var memoryClicks = 0
        var skillsClicks = 0
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(296.dp).height(760.dp)) {
                    ChatDrawer(
                        ready, DrawerSections(emptyList(), emptyList()), canSwitch = true,
                        onNew = {}, onMemory = { memoryClicks++ }, onBrowser = {},
                        onSkills = { skillsClicks++ }, onSettings = {}, onOpen = {},
                        eventBanner = null,
                    )
                }
            }
        }
        for (isDark in listOf(false, true)) {
            compose.runOnIdle { dark = isDark }
            compose.onNodeWithTag("drawer-memory").assertIsDisplayed().performClick()
            compose.onNodeWithTag("drawer-skills").assertIsDisplayed().performClick()
            // 没配活动横幅:横幅位什么都不画(不再有写死的大赛图)
            compose.onNodeWithTag("drawer-event-banner").assertDoesNotExistCompat()
            compose.onNodeWithTag("drawer-banner").assertDoesNotExistCompat()
        }
        assertEquals(2, memoryClicks)
        assertEquals(2, skillsClicks)
    }

    /**
     * 运营后台配的活动横幅:配了就显示(浅/深各一张),点 App 内链接交给 onEventPage;配置撤掉(null)就不显示。
     * 截图 banner-shown-*.png / banner-hidden-*.png。图片用本地文件地址,不依赖网络。
     */
    @Test fun eventBannerShownAndHidden() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val img = File(ctx.cacheDir, "event-banner-test.png")
        val bmp = Bitmap.createBitmap(1088, 320, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bmp).apply {
            drawPaint(android.graphics.Paint().apply {
                shader = android.graphics.LinearGradient(0f, 0f, 1088f, 0f, 0xFF5B3DF5.toInt(), 0xFF22C1C3.toInt(), android.graphics.Shader.TileMode.CLAMP)
            })
            drawText("闲晃 · AI Phone Use 大赛", 544f, 190f, android.graphics.Paint().apply {
                color = android.graphics.Color.WHITE; textSize = 72f; textAlign = android.graphics.Paint.Align.CENTER; isAntiAlias = true
            })
        }
        img.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val sample = ai.xianhuang.agent.account.EventBanner(
            "b1", "file://${img.absolutePath}", 1088, 320, "闲晃 · AI Phone Use 大赛",
            "xianhuang://page/membership", null, null, 1,
        )
        var banner by mutableStateOf<ai.xianhuang.agent.account.EventBanner?>(sample)
        val opened = mutableListOf<String>()
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(296.dp).height(760.dp).testTag("shot")) {
                    ChatDrawer(
                        ready, DrawerSections(emptyList(), emptyList()), canSwitch = true,
                        onNew = {}, onMemory = {}, onBrowser = {}, onSettings = {}, onOpen = {},
                        eventBanner = banner, onEventPage = { opened += it },
                    )
                }
            }
        }
        for (isDark in listOf(false, true)) {
            compose.runOnIdle { dark = isDark; banner = sample }
            compose.waitUntil(5_000) { ai.xianhuang.agent.ui.biz.NetImages.cached(ai.xianhuang.agent.ui.biz.NetImages.keyOf(sample.imageUrl)) != null }
            compose.onNodeWithTag("drawer-event-banner").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("闲晃 · AI Phone Use 大赛").assertExists()
            save(if (isDark) "banner-shown-dark" else "banner-shown-light")
            compose.onNodeWithTag("drawer-event-banner").performClick()
            compose.runOnIdle { banner = null }
            compose.onNodeWithTag("drawer-event-banner").assertDoesNotExistCompat()
            save(if (isDark) "banner-hidden-dark" else "banner-hidden-light")
        }
        assertEquals(listOf("membership", "membership"), opened)
    }

    @Test fun prepareRowOnlyWhenNotReadyAndOpensSetup() {
        host()
        compose.onNodeWithText("去准备").assertDoesNotExistCompat()
        check = notReady
        compose.waitForIdle()
        compose.onNodeWithText("去准备").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, prepared)
    }

    private val sampleSections = DrawerSections(
        running = emptyList(),
        recent = listOf(
            DrawerConversation("b", "帮我订明早八点的闹钟", "", false, false, true, time = "18:20"),
            DrawerConversation("c", "挑一个降噪耳机", "", false, false, true, time = "周一", site = "shop.example.com"),
        ),
        pinned = listOf(DrawerConversation("a", "周末去哪儿吃早茶", "", false, true, true, time = "昨天", pinned = true)),
    )

    /** 系统字体大小四档(0.85 / 1.0 标准 / 1.15 / 1.3)× 浅/深:侧栏(带对话)和一行昵称+等级徽章各截一张。 */
    @Test fun fontScaleShots() {
        var scale by mutableStateOf(1f)
        compose.setContent {
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, scale),
            ) {
                HuangerTheme(dark = dark, reduceMotion = true) {
                    androidx.compose.foundation.layout.Column(Modifier.width(296.dp).testTag("shot")) {
                        Box(Modifier.width(296.dp).background(drawerPalette().page).padding(16.dp)) { ProfileLine() }
                        Box(Modifier.width(296.dp).height(760.dp)) {
                            ChatDrawer(ready, sampleSections, canSwitch = true, onNew = {}, onMemory = {}, onBrowser = {}, onSettings = {}, onOpen = {})
                        }
                    }
                }
            }
        }
        for (s in listOf(0.85f, 1f, 1.15f, 1.3f)) {
            for (isDark in listOf(false, true)) {
                scale = s; dark = isDark
                save("font-${(s * 100).toInt()}-${if (isDark) "dark" else "light"}")
            }
        }
    }

    /** 等级徽章特写(放大 4 倍看):L1、L4、L7,浅/深各一张。 */
    @Test fun levelBadgeCloseups() {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                androidx.compose.foundation.layout.Column(
                    Modifier.background(drawerPalette().page).padding(12.dp).testTag("shot"),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                ) {
                    for (lv in listOf(1, 4, 7)) {
                        Box(Modifier.graphicsLayerScale(4f)) { DrawerLevelBadge(lv) }
                    }
                }
            }
        }
        save("badge-light")
        dark = true
        save("badge-dark")
    }

    /** 徽章是固定尺寸的图形:系统字体调到 1.3,「L4」的字高和 1.0 时一样,不撑出胶囊。 */
    @Test fun levelBadgeTextIgnoresFontScale() {
        var scale by mutableStateOf(1f)
        compose.setContent {
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, scale),
            ) { HuangerTheme(dark = false, reduceMotion = true) { DrawerLevelBadge(4) } }
        }
        compose.waitForIdle()
        val base = compose.onNodeWithTag("drawer-level-text", useUnmergedTree = true).fetchSemanticsNode().size
        scale = 1.3f
        compose.waitForIdle()
        val big = compose.onNodeWithTag("drawer-level-text", useUnmergedTree = true).fetchSemanticsNode().size
        assertEquals(base, big)
    }

    @androidx.compose.runtime.Composable
    private fun ProfileLine() {
        val pal = drawerPalette()
        androidx.compose.foundation.layout.Row(
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            androidx.compose.material3.Text("闲晃用户8034", style = ai.xianhuang.agent.ui.theme.HuangerType.Drawer.Name, color = pal.textPrimary)
            DrawerLevelBadge(1)
        }
    }

    private fun Modifier.graphicsLayerScale(k: Float): Modifier =
        this.then(Modifier.padding(horizontal = (44 * (k - 1) / 2).dp, vertical = (22 * (k - 1) / 2).dp))
            .then(androidx.compose.ui.Modifier.graphicsLayer(scaleX = k, scaleY = k))

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertDoesNotExistCompat() = assertDoesNotExist()
}
