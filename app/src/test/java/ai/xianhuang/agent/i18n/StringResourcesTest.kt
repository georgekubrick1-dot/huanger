package ai.xianhuang.agent.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 英文(默认)、简体和繁体三份界面文字要一一对上:同样的条目、同样的占位符(繁体对照简体);英文里不该留着没翻的中文。
 * 其他语言([others])也要和英文一一对上,复数按各自语言的数量词写全。
 */
class StringResourcesTest {
    /** 中英以外的一种界面语言:资源文件夹,和这种语言的复数要写哪几个数量词(按 CLDR 的复数规则)。 */
    private class Other(val folder: String, val locale: Locale, val quantities: Set<String>) {
        val texts by lazy { ResFileTexts(folder, locale) }
    }

    private val others = listOf(
        Other("values-ja", Locale.JAPANESE, setOf("other")),
        Other("values-ko", Locale.KOREAN, setOf("other")),
        Other("values-ar", Locale.forLanguageTag("ar"), setOf("zero", "one", "two", "few", "many", "other")),
        Other("values-es", Locale.forLanguageTag("es"), setOf("one", "many", "other")),
        Other("values-pt", Locale.forLanguageTag("pt"), setOf("one", "many", "other")),
        Other("values-ru", Locale.forLanguageTag("ru"), setOf("one", "few", "many", "other")),
        // 印尼语的资源文件夹沿用安卓的旧语言代码 in
        Other("values-in", Locale.forLanguageTag("id"), setOf("other")),
    )

    private val en = ResFileTexts.english
    private val zh = ResFileTexts.chinese
    private val hant = ResFileTexts.traditional

    /** 标了 translatable="false" 的条目只在默认文件里。 */
    private val fixed: Set<String> = ResFileTexts.resFiles("values").flatMap { f ->
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).getElementsByTagName("string")
        (0 until nodes.length).map { nodes.item(it) as Element }.filter { it.getAttribute("translatable") == "false" }.map { it.getAttribute("name") }
    }.toSet()

    @Test
    fun everyStringHasBothLanguages() {
        assertEquals(en.strings.keys - fixed, zh.strings.keys)
        assertEquals(en.plurals.keys, zh.plurals.keys)
        assertTrue(en.strings.size > 300)
    }

    @Test
    fun placeholdersMatch() {
        // 日期两种语言取的字段不同(中文写月份数字,英文写月份名)
        for (name in zh.strings.keys - setOf("date_month_day", "date_year_month_day")) assertEquals(name, args(en.strings.getValue(name)), args(zh.strings.getValue(name)))
        for (name in zh.plurals.keys) {
            val expected = args(zh.plurals.getValue(name).getValue("other"))
            en.plurals.getValue(name).values.forEach { assertEquals(name, expected, args(it)) }
        }
    }

    @Test
    fun traditionalMatchesSimplified() {
        assertEquals(zh.strings.keys, hant.strings.keys)
        assertEquals(zh.plurals.keys, hant.plurals.keys)
        for (name in zh.strings.keys) assertEquals(name, args(zh.strings.getValue(name)), args(hant.strings.getValue(name)))
        for (name in zh.plurals.keys) {
            assertEquals(name, zh.plurals.getValue(name).keys, hant.plurals.getValue(name).keys)
            zh.plurals.getValue(name).forEach { (q, v) -> assertEquals("$name/$q", args(v), args(hant.plurals.getValue(name).getValue(q))) }
        }
    }

    @Test
    fun otherLanguagesMatchEnglish() {
        for (o in others) {
            val t = o.texts
            assertEquals(o.folder, en.strings.keys - fixed, t.strings.keys)
            assertEquals(o.folder, en.plurals.keys, t.plurals.keys)
            for (name in t.strings.keys - setOf("date_month_day", "date_year_month_day")) {
                assertEquals("${o.folder}/$name", args(en.strings.getValue(name)), args(t.strings.getValue(name)))
            }
            for (name in t.plurals.keys) {
                val forms = t.plurals.getValue(name)
                assertEquals("${o.folder}/$name", o.quantities, forms.keys)
                val expected = args(en.plurals.getValue(name).getValue("other"))
                forms.forEach { (q, v) ->
                    val actual = args(v)
                    val mayOmitCount = o.folder == "values-ar" && q in setOf("one", "two") && "%1\$d" in expected
                    if (mayOmitCount) {
                        assertTrue("${o.folder}/$name/$q", actual == expected || actual == expected - "%1\$d")
                    } else {
                        assertEquals("${o.folder}/$name/$q", expected, actual)
                    }
                }
            }
        }
    }

    /** 不用汉字的语言里不该留着没翻的中文;日语本来就用汉字,不查。 */
    @Test
    fun otherLanguagesHaveNoChineseLeftOver() {
        val cjk = Regex("[\\u4e00-\\u9fff]")
        for (o in others.filter { it.folder != "values-ja" }) {
            val left = o.texts.strings.filter { (k, v) -> k != "chat_example_creator" && cjk.containsMatchIn(v) }.keys +
                o.texts.plurals.filter { (_, forms) -> forms.values.any(cjk::containsMatchIn) }.keys
            assertEquals(o.folder, emptySet<String>(), left)
        }
    }

    /** 每种界面语言在资源里都有对应的文件夹,ui_locale 写的就是这种语言。 */
    @Test
    fun everyAppLanguageHasItsTexts() {
        val byLanguage = others.associateBy { AppLanguage.modernCode(it.locale.language) }
        for (l in AppLanguage.entries) {
            val code = l.language ?: continue
            if (code == "zh" || code == "en") continue
            val o = byLanguage[code]
            assertTrue("$l has no folder", o != null)
            assertEquals(l.toString(), code, AppLanguage.modernCode(Locale.forLanguageTag(o!!.texts.strings.getValue("ui_locale")).language))
        }
    }

    @Test
    fun englishHasNoChineseLeftOver() {
        // 例子里的博主名本来就是中文
        val allowed = fixed + "chat_example_creator"
        val cjk = Regex("[\\u4e00-\\u9fff]")
        val left = en.strings.filter { (k, v) -> k !in allowed && cjk.containsMatchIn(v) }.keys +
            en.plurals.filter { (_, forms) -> forms.values.any(cjk::containsMatchIn) }.keys
        assertEquals(emptySet<String>(), left)
    }

    @Test
    fun languageFromTag() {
        // 单测里没有安卓的 ICU:补文字体系这一步换成假的,只认一个私用标签是繁体
        val likely = { tag: String -> if (tag == "zh-x-hant") "Hant" else "Hans" }
        fun of(tag: String?) = AppLanguage.fromTag(tag, likely)
        assertEquals(AppLanguage.System, of(null))
        assertEquals(AppLanguage.System, of(""))
        // 以前选「中文」存下的是 zh-Hans
        assertEquals(AppLanguage.SimplifiedChinese, of("zh-Hans"))
        assertEquals(AppLanguage.TraditionalChinese, of("zh-Hant"))
        assertEquals(AppLanguage.SimplifiedChinese, of("zh"))
        // 没写文字体系时按补出来的算
        assertEquals(AppLanguage.TraditionalChinese, of("zh-x-hant"))
        // 写了文字体系就按写的,不再补
        assertEquals(AppLanguage.SimplifiedChinese, AppLanguage.fromTag("zh-Hans") { "Hant" })
        assertEquals(AppLanguage.English, of("en"))
        assertEquals(AppLanguage.English, of("fr-FR"))
        assertEquals(AppLanguage.Arabic, of("ar"))
        assertEquals(AppLanguage.Arabic, of("ar-MA"))
        // 其他语言只看语言代码,地区不管
        assertEquals(AppLanguage.Japanese, of("ja-JP"))
        assertEquals(AppLanguage.Portuguese, of("pt-PT"))
        assertEquals(AppLanguage.Portuguese, of("pt-BR"))
        assertEquals(AppLanguage.Spanish, of("es-419"))
        // 印尼语:现行代码和安卓 Locale 还在用的旧代码都认
        assertEquals(AppLanguage.Indonesian, of("id-ID"))
        assertEquals(AppLanguage.Indonesian, of("in-ID"))
    }

    @Test
    fun eachLanguageHasItsOwnTag() {
        for (l in AppLanguage.entries) assertEquals(l, AppLanguage.fromTag(l.tag) { "Hans" })
    }

    @Test
    fun communityConnectorDisclaimersPresentAcrossAllTenLocales() {
        val keys = listOf(
            "connectors_community_tag",
            "connectors_community_card_note",
            "connectors_community_dialog_title",
            "connectors_community_confirm",
            "connectors_community_notice",
            "connectors_community_continue",
            "apps_paste_url_label",
            "apps_paste_url_format",
        )
        val allLocales = listOf("values" to en, "values-zh" to zh, "values-b+zh+Hant" to hant) +
            others.map { it.folder to it.texts }
        assertEquals(10, allLocales.size)
        for ((folder, res) in allLocales) {
            for (k in keys) {
                val v = res.strings[k]
                assertTrue("$folder missing or blank $k", !v.isNullOrBlank())
            }
            assertEquals(setOf("%1\$s"), args(res.strings.getValue("connectors_community_confirm")))
            assertEquals(setOf("%1\$s"), args(res.strings.getValue("connectors_community_notice")))
        }
        assertEquals(
            "这是开源社区提供的第三方服务，不是 %1\$s 官方出品。闲晃不审核、也不承诺它的安全性和可用性，你的数据会发给该服务。确认继续？",
            zh.strings["connectors_community_confirm"],
        )
        assertTrue(zh.strings.getValue("connectors_community_card_note").contains("第三方开源"))
        assertTrue(zh.strings.getValue("connectors_community_card_note").contains("不承诺安全"))
    }

    /**
     * 应用访问页顶部的说明十种语言是同一句(0.7.3.4 小米回归:英文比中文多一句)。0.7.1.2 缩短设置页小字时
     * 中文和另外八种语言只留了「选择晃儿能读取和操作的应用」,英文没跟着改,还带着「Shell 命令、沙箱和电脑接入(MCP)
     * 不受此设置限制」那一句。以缩短后的为准:十种语言句数一致,都不带那一句(边界说明留在 docs/dev/app-access.md)。
     */
    @Test
    fun appAccessIntroIsTheSameShortSentenceInAllTenLocales() {
        val allLocales = listOf("values" to en, "values-zh" to zh, "values-b+zh+Hant" to hant) + others.map { it.folder to it.texts }
        assertEquals(10, allLocales.size)
        val dropped = listOf("MCP", "shell", "sandbox", "沙箱", "シェル", "サンドボックス", "셸", "샌드박스", "песочниц", "وضع الحماية", "صندوق")
        for ((folder, res) in allLocales) {
            val intro = res.strings.getValue("appaccess_intro")
            assertEquals("$folder 只有一句:$intro", 1, intro.split(Regex("(?<=[.。])\\s*")).count { it.isNotBlank() })
            dropped.forEach { word -> assertFalse("$folder 不该再提 $word:$intro", intro.contains(word, ignoreCase = true)) }
        }
        assertEquals("选择晃儿能读取和操作的应用。", zh.strings["appaccess_intro"])
        assertEquals("Choose which apps Huanger may read and operate.", en.strings["appaccess_intro"])
    }

    private fun args(s: String): Set<String> = Regex("%(\\d+\\$)?[sd]").findAll(s).map { it.value }.toSet()
}
