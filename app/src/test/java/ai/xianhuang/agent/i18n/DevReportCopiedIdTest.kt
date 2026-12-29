package ai.xianhuang.agent.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 上报成功、已上报再点都弹的提示:带会话 id,说可以告诉开发者;每种语言都有且只有一个 %1$s。 */
class DevReportCopiedIdTest {
    private fun value(dir: String): String? {
        val f = listOf("src/main/res/$dir/strings_devreport.xml", "app/src/main/res/$dir/strings_devreport.xml").map(::File).firstOrNull { it.exists() } ?: return null
        return Regex("""<string name="devreport_copied_id">(.*?)</string>""").find(f.readText())?.groupValues?.get(1)
    }

    @Test
    fun toastCarriesTheIdInEveryLanguage() {
        val ph = "%1" + '$' + "s"
        assertEquals("已复制对话 ID：" + ph + "，可以告诉开发者此 ID", value("values-zh"))
        for (d in listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-es", "values-pt", "values-ru", "values-ar", "values-in")) {
            val v = value(d)
            assertTrue(d, v != null && v.split(ph).size == 2)
        }
    }
}
