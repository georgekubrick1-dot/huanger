package ai.xianhuang.agent.ui

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.about.HuangerLinks
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * 0.7.3.5 真机回归 P4:完整包登录后,关于页要有《隐私政策》《用户协议》两行(以前只在应用商店精简包显示,
 * 完整包登录后在 App 里找不到这两份协议);原有的「帮助与支持」保留。
 */
class AboutLegalRowsTest {
    @get:Rule val texts = ChineseTexts()

    private val about = File("src/main/java/ai/xianhuang/agent/ui/AboutScreen.kt").readText()

    /** 两行所在的那张卡:从它的标记到下一张卡(开源许可)。 */
    private val legal = about.substringAfter("GroupCard(Modifier.testTag(\"about-legal\"))", "").substringBefore("GroupCard(Modifier.testTag(\"about-license\"))")

    @Test fun bothRowsOpenTheAgreementPages() {
        assertTrue("关于页没有协议那张卡", legal.isNotEmpty())
        assertTrue(legal, legal.contains("AboutCopy.PRIVACY, first = true, onClick = { onOpenUrl(HuangerLinks.APP_PRIVACY) }"))
        assertTrue(legal, legal.contains("AboutCopy.TERMS, onClick = { onOpenUrl(HuangerLinks.APP_TERMS) }"))
    }

    /** 这张卡不看是哪种包:它前面那一行不是按 STORE 分支的 if / else。 */
    @Test fun rowsAreNotLimitedToTheStoreBuild() {
        val before = about.substringBefore("GroupCard(Modifier.testTag(\"about-legal\"))").trimEnd().lines().last { !it.trim().startsWith("//") }
        assertEquals("        }", before)
        assertFalse(legal, legal.contains("BuildConfig.STORE"))
        // 页面上不再有写死的中文
        assertFalse(about.contains("\"隐私政策\""))
        assertFalse(about.contains("\"用户协议\""))
    }

    /** 完整包原有的「帮助与支持」还在。 */
    @Test fun helpRowStaysInTheFullBuild() {
        assertTrue(about.contains("if (!ai.xianhuang.agent.BuildConfig.STORE) GroupCard {\n            ListRow(HuangerIcons.Book, AboutCopy.GUIDE, AboutCopy.GUIDE_SUB"))
    }

    @Test fun copyInChineseAndEnglish() {
        assertEquals("隐私政策", AboutCopy.PRIVACY)
        assertEquals("用户协议", AboutCopy.TERMS)
        assertEquals("Privacy Policy", ResFileTexts.english.strings.getValue("about_privacy"))
        assertEquals("Terms of Service", ResFileTexts.english.strings.getValue("about_terms"))
    }

    /** 十种界面语言都有这两行的字,不留空、不沿用别的语言。 */
    @Test fun everyLanguageHasBothRows() {
        val folders = listOf("values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt", "values-ru", "values-in")
        val seen = HashSet<String>()
        for (t in listOf(ResFileTexts.english, ResFileTexts.chinese) + folders.map { ResFileTexts(it, Locale.ROOT) }) {
            for (key in listOf("about_privacy", "about_terms")) {
                val text = t.strings.getValue(key)
                assertTrue(key, text.isNotBlank())
                assertTrue("$key 重复:$text", seen.add("$key=$text"))
            }
        }
        assertEquals(20, seen.size)
    }

    /** 地址:完整包开完整包那一套,商店包开商店包那一套(各写各有的功能、权限)。 */
    @Test fun linksFollowTheBuild() {
        val suffix = if (BuildConfig.STORE) "-store.html" else ".html"
        assertEquals("https://xianhuang.fun/app-privacy$suffix", HuangerLinks.APP_PRIVACY)
        assertEquals("https://xianhuang.fun/app-terms$suffix", HuangerLinks.APP_TERMS)
    }
}
