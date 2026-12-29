package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

/** 会员升级弹窗(0.6.16 重做):主角怎么选、等级号与等级图、说明文字、十种语言。 */
class LevelUpCopyTest {
    @get:Rule val texts = ChineseTexts()

    private val total2 = UpgradeItem(null, "总等级", 2)
    private val dining3 = UpgradeItem("DINING_RADAR", "干饭雷达", 3)
    private val fun1 = UpgradeItem("FUN_DETECTIVE", "乐子侦探", 1)

    @Test fun `有总等级时以总等级为主角，图用 total-level 对应等级`() {
        val list = Celebrations.merge(listOf(dining3, total2, fun1))
        assertEquals(total2, LevelUpCopy.hero(list))
        assertEquals("总等级 L2", LevelUpCopy.name(total2))
        assertEquals("membership/total-level-l2-lit.webp", LevelUpCopy.art(total2))
        assertEquals("同时升级：干饭雷达 L3、乐子侦探 L1", LevelUpCopy.description(list))
        for (lv in 1..10) {
            val path = LevelUpCopy.art(UpgradeItem(null, "总等级", lv))!!
            assertEquals("membership/total-level-l$lv-lit.webp", path)
            assertTrue(path, File("src/main/assets/$path").isFile)
        }
    }

    @Test fun `只有成长线时取第一条，单条写默认说明`() {
        assertEquals(dining3, LevelUpCopy.hero(listOf(dining3, fun1)))
        assertEquals("干饭雷达 L3", LevelUpCopy.name(dining3))
        assertEquals("membership/dining-radar-l3-lit.webp", LevelUpCopy.art(dining3))
        assertEquals("你走出的路，正在成为别人的方向", LevelUpCopy.description(listOf(dining3)))
        assertNull(LevelUpCopy.hero(emptyList()))
        assertEquals("", LevelUpCopy.description(emptyList()))
    }

    @Test fun `按钮次左主右：左边描边「好的」，右边实底「去看看」（按用户要求）`() {
        assertEquals("好的", LevelUpCopy.secondaryLabel())
        assertEquals("去看看", LevelUpCopy.primaryLabel())
    }

    @Test fun `里程纪念卡配色照稿 2026-11-16 版、按钮照 11-17 版，日出插画两张都在`() {
        val light = ai.xianhuang.agent.ui.RewardPalette.MilestoneLight
        val dark = ai.xianhuang.agent.ui.RewardPalette.MilestoneDark
        assertEquals(0xFFFDB58D.toInt(), light.dot.toArgbInt())
        assertEquals(0xFFAA5E22.toInt(), dark.dot.toArgbInt())
        assertEquals(0xFF656565.toInt(), light.text2.toArgbInt())
        assertEquals(0xFFC0C0C0.toInt(), dark.text2.toArgbInt())
        // 主按钮(稿 2026-11-17 版组件库):浅色 #FFDDC8 底 + 白描边 + 暖棕字,深色 #4B3329 底 + #795B49 描边
        assertEquals(0xFFFFDDC8.toInt(), light.primaryBg.toArgbInt())
        assertEquals(0xFFFFFFFF.toInt(), light.primaryEdge.toArgbInt())
        assertEquals(0xFF714020.toInt(), light.primaryLabel.toArgbInt())
        assertEquals(0xFF4B3329.toInt(), dark.primaryBg.toArgbInt())
        assertEquals(0xFF795B49.toInt(), dark.primaryEdge.toArgbInt())
        assertEquals(0xFFE5E5E5.toInt(), dark.primaryLabel.toArgbInt())
        // 次按钮:无底,1 描边;浅色字也是暖棕
        assertEquals(0, light.secondaryBg.toArgbInt() ushr 24)
        assertEquals(0, dark.secondaryBg.toArgbInt() ushr 24)
        assertEquals(0xFFFFDDC8.toInt(), light.secondaryEdge.toArgbInt())
        assertEquals(0xFF714020.toInt(), light.secondaryLabel.toArgbInt())
        assertEquals(0xFF795B49.toInt(), dark.secondaryEdge.toArgbInt())
        assertEquals(0xFFE5E5E5.toInt(), dark.secondaryLabel.toArgbInt())
        for (pal in listOf(light, dark)) {
            assertEquals(1f, pal.buttonEdgeWidth, 0f)
            assertEquals(20f, pal.buttonPaddingH, 0f)
        }
        // 注册到账弹窗不受影响
        assertEquals(0.65f, ai.xianhuang.agent.ui.RewardPalette.Light.buttonEdgeWidth, 0f)
        assertEquals(0, ai.xianhuang.agent.ui.RewardPalette.Light.primaryEdge.toArgbInt() ushr 24)
        for (n in listOf("levelup_sunrise_light", "levelup_sunrise_dark")) {
            assertTrue(n, File("src/main/res/drawable-nodpi/$n.webp").isFile)
        }
    }

    private fun androidx.compose.ui.graphics.Color.toArgbInt(): Int =
        ((alpha * 255 + 0.5f).toInt() shl 24) or ((red * 255 + 0.5f).toInt() shl 16) or ((green * 255 + 0.5f).toInt() shl 8) or
            (blue * 255 + 0.5f).toInt()

    // 0.7.1 r2:个人主页画面 L10,读屏却念「闲晃总等级 L7，已点亮」(勋章图名只到 L7)。读屏文字跟实际等级走、按 App 语言写
    @Test fun `总等级徽章读屏跟实际等级，L8~L10 不念成图上的 L7，十种语言`() {
        assertEquals("总等级 L10", LevelUpCopy.badgeDescription(10))
        assertEquals("总等级 L0", LevelUpCopy.badgeDescription(0))
        for (lv in 0..10) {
            val d = LevelUpCopy.badgeDescription(lv)
            assertTrue(d, d.endsWith(" L$lv"))
            assertTrue(d, !d.contains("已点亮"))
        }
        val expected = mapOf(
            "values" to "Overall level L10", "values-zh" to "总等级 L10", "values-b+zh+Hant" to "總等級 L10",
            "values-ja" to "総合レベル L10", "values-ko" to "전체 레벨 L10", "values-ar" to "المستوى العام L10",
            "values-es" to "Nivel general L10", "values-pt" to "Nível geral L10", "values-ru" to "Общий уровень L10",
            "values-in" to "Level total L10",
        )
        val previous = UiText.source
        try {
            expected.forEach { (f, want) ->
                UiText.source = ResFileTexts(f, Locale.ROOT)
                assertEquals(f, want, LevelUpCopy.badgeDescription(10))
            }
        } finally {
            UiText.source = previous
        }
    }

    @Test fun `十种语言都有，等级号照填`() {
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt",
            "values-ru", "values-in")
        val previous = UiText.source
        try {
            val totals = folders.map { f ->
                UiText.source = ResFileTexts(f, Locale.ROOT)
                val n = LevelUpCopy.name(total2)
                assertTrue(f, n.contains("L2"))
                assertTrue(f, LevelUpCopy.description(listOf(total2, dining3)).contains("L3"))
                n
            }
            assertEquals(folders.size, totals.toSet().size)
        } finally {
            UiText.source = previous
        }
    }
}
