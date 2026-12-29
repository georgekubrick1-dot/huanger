package ai.xianhuang.agent.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.14 RC0 vivo X60:英文设置页「Language & appearance」被右边的「English · Follow the system」挤成竖排。
 * 宽度按 [TitleValueWidths.split] 分,这里按真机量级(可用宽约 900px、间距 40px)核对各种语言。
 */
class TitleValueWidthsTest {
    private val gap = 40

    @Test fun fitsKeepsNaturalWidthsAndTitleTakesRest() {
        val s = TitleValueWidths.split(900, 300, listOf(120, 40), gap)
        assertEquals(listOf(120, 40), s.trailing)
        assertEquals(900 - 2 * gap - 160, s.title)
    }

    @Test fun longValueNoLongerSqueezesTitle() {
        // 英文:标题 ~520px,值 ~640px,箭头 40px,可用 900px —— 以前标题只剩几十像素
        val s = TitleValueWidths.split(900, 520, listOf(640, 40), gap)
        assertTrue("title=${s.title}", s.title >= (900 * TitleValueWidths.TITLE_MIN_FRACTION).toInt())
        assertEquals("箭头不被挤掉", 40, s.trailing[1])
        assertTrue("值让出宽度去换行/省略", s.trailing[0] < 640)
        assertEquals(900, s.title + s.trailingTotal + 2 * gap)
    }

    @Test fun shortTitleOnlyReservesWhatItNeeds() {
        // 标题本身很短(「Model」):值可以多拿
        val s = TitleValueWidths.split(900, 120, listOf(900, 40), gap)
        assertEquals(120, s.title)
        assertEquals(900 - 120 - 40 - 2 * gap, s.trailing[0])
    }

    @Test fun allLanguagesKeepTitleReadable() {
        // 十种界面语言下「语言与外观」一行的大致单行宽(字符数 × 平均字宽),值取最长的组合
        val cases = mapOf(
            "en" to ("Language & appearance" to "English · Follow the system"),
            "ar" to ("اللغة والمظهر" to "العربية · اتباع إعدادات النظام"),
            "es" to ("Idioma y apariencia" to "Español · Seguir el sistema"),
            "pt" to ("Idioma e aparência" to "Português · Seguir o sistema"),
            "ru" to ("Язык и оформление" to "Русский · Всегда тёмное"),
            "in" to ("Bahasa & tampilan" to "Bahasa Indonesia · Ikuti sistem"),
            "ja" to ("言語と外観" to "日本語 · システムに合わせる"),
            "ko" to ("언어 및 화면" to "한국어 · 시스템 설정 따르기"),
            "zh" to ("语言与外观" to "跟随系统 · 一直深色"),
            "zh-Hant" to ("語言與外觀" to "跟隨系統 · 一直深色"),
        )
        for ((lang, pair) in cases) {
            val (title, value) = pair
            val titleW = width(title)
            val s = TitleValueWidths.split(900, titleW, listOf(width(value), 40), gap)
            val floor = minOf(titleW, (900 * TitleValueWidths.TITLE_MIN_FRACTION).toInt())
            assertTrue("$lang title=${s.title} floor=$floor", s.title >= floor)
            assertEquals("$lang 箭头", 40, s.trailing[1])
            assertEquals(lang, 900, s.title + s.trailingTotal + 2 * gap)
        }
    }

    @Test fun narrowScreenNeverNegative() {
        val s = TitleValueWidths.split(100, 500, listOf(500, 40), gap)
        assertTrue(s.title >= 0 && s.trailing.all { it >= 0 })
        assertEquals(0, TitleValueWidths.split(0, 10, listOf(10), gap).title)
    }

    @Test fun shrinksWidestFirst() {
        assertEquals(listOf(300, 40, 60), TitleValueWidths.shrinkWidest(listOf(500, 40, 60), 400))
        assertEquals(listOf(10, 20), TitleValueWidths.shrinkWidest(listOf(10, 20), 100))
    }

    @Test fun noTrailingTitleTakesAll() {
        assertEquals(900, TitleValueWidths.split(900, 2000, emptyList(), gap).title)
    }

    /** 粗估单行宽:中日韩字 44px,其他 24px(15.5sp@2.75x 量级)。 */
    private fun width(s: String): Int = s.fold(0) { acc, ch -> acc + if (ch.code in 0x3000..0xD7FF) 44 else 24 }
}
