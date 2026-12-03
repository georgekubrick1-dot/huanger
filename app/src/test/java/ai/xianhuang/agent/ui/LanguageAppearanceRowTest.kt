package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.6.14 S12:设置页「语言与外观」一行原来只写语言那一项,选了「一直深色」仍显示「跟随系统」。 */
class LanguageAppearanceRowTest {
    @Test fun rowShowsBothLanguageAndAppearance() {
        assertEquals("跟随系统 · 一直深色", languageAppearanceValue("跟随系统", "一直深色"))
        assertEquals("English · 一直浅色", languageAppearanceValue("English", "一直浅色"))
        // 两项都跟随系统:只写一次
        assertEquals("跟随系统", languageAppearanceValue("跟随系统", "跟随系统"))
        assertEquals("Follow system", languageAppearanceValue("Follow system", "Follow the system", bothSystem = true))
    }
}
