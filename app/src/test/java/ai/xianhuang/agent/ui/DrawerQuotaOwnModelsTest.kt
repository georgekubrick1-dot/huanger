package ai.xianhuang.agent.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 0.6.18.4:选了自己的模型时侧栏会员点数卡不能消失(用户以为会员没了),改成照常显示并注明不扣点。 */
class DrawerQuotaOwnModelsTest {
    private fun src(path: String) = listOf(File(path), File("app/$path")).first { it.exists() }.readText()

    @Test fun ownModelsStillShowsMembershipCard() {
        val s = src("src/main/java/ai/xianhuang/agent/ui/DrawerCards.kt")
        val body = s.substringAfter("internal fun DrawerQuotaCard(").substringBefore("internal fun DrawerQuotaCardContent")
        assertFalse("用自己的模型不能把会员卡藏掉", Regex("""if \(own\b[^)]*\) return""").containsMatchIn(body))
        assertTrue(body.contains("if (user == null) return"))
        assertTrue(body.contains("ownModels = own"))
        assertTrue(s.contains("drawer_points_own_models"))
    }

    @Test fun noteTranslatedInEveryLocale() {
        val res = listOf(File("src/main/res"), File("app/src/main/res")).first { it.exists() }
        val dirs = res.listFiles()!!.filter { File(it, "strings_chat.xml").exists() }
        assertTrue(dirs.size >= 10)
        dirs.forEach { assertTrue(it.name, File(it, "strings_chat.xml").readText().contains("name=\"drawer_points_own_models\"")) }
        assertTrue(File(res, "values-zh/strings_chat.xml").readText().contains("正在用自己的模型，不扣点数"))
    }
}
