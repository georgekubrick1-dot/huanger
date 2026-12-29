package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisibleTextTest {
    @Test fun quantityChipSplitOffATitleIsNotNoise() {
        // 以中文为主的屏上,单独切出来的数量按钮(x2、×3)照留;认错的零碎串照样去掉
        val kept = VisibleText.legible(listOf(
            VisibleTextLine("当当网 示例书名甲", listOf(376, 235, 880, 249)),
            VisibleTextLine("x2", listOf(903, 233, 930, 250)),
            VisibleTextLine("×3", listOf(903, 333, 930, 350)),
            VisibleTextLine("a1", listOf(20, 20, 40, 40)),
        ))
        assertEquals(listOf("当当网 示例书名甲", "x2", "×3"), kept.map { it.text })
    }

    /** s23-ele-15-s3r30a1-180233 第 4 步原样节选:只认西文的那套把同一家店又读成一串乱码,晃儿数成了 9 家。 */
    @Test fun aChineseLineReadAgainAsGibberishIsDropped() {
        val kept = VisibleText.legible(listOf(
            VisibleTextLine("supermanžtBBQ1E(3K>IJS)I", listOf(103, 799, 659, 816)),
            VisibleTextLine("ŠeTR", listOf(702, 799, 810, 816)),
            VisibleTextLine("Superman美式BBQ低温慢烤(张江店)1本店已下架", listOf(103, 800, 804, 815)),
            VisibleTextLine("10CXy4-6 40)", listOf(567, 353, 861, 369)),
            VisibleTextLine("4.4分起送¥20满10免配送费40分钟3.3km", listOf(321, 354, 974, 368)),
            // 旁边没有中文的照留:西文、数字本来就由那一套读得准
            VisibleTextLine("NOWWA COFFEE", listOf(322, 152, 600, 169)),
            VisibleTextLine("159****8034", listOf(162, 56, 420, 70)),
        ))
        assertEquals(listOf("Superman美式BBQ低温慢烤(张江店)1本店已下架", "4.4分起送¥20满10免配送费40分钟3.3km", "NOWWA COFFEE", "159****8034"), kept.map { it.text })
    }

    @Test fun keepsOnlyVisibleTextMissingFromTreeAndNeverReturnsPasswordField() {
        val screen = ScreenSnapshot("p1", "com.example", listOf(
            UiElement("@e1", "TextView", "搜索", 500, 80, listOf(450, 50, 550, 100), null, true, false, false),
            UiElement("@e2", "EditText", "", 500, 900, listOf(100, 850, 900, 950), null, false, true, false, secret = true),
        ), 1080, 2400)
        val lines = VisibleText.missing(screen, listOf(
            VisibleTextLine("搜索", listOf(460, 60, 540, 95)),
            VisibleTextLine("明天改到下午", listOf(150, 400, 720, 450)),
            VisibleTextLine("明天改到下午", listOf(152, 402, 718, 448)),
            VisibleTextLine("123456", listOf(200, 875, 600, 925)),
        ))
        assertEquals(listOf("明天改到下午"), lines.map { it.text })
    }

    @Test fun phoneObservationShowsOcrOnlyTextWithoutSendingAnImage() = runTest {
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ScreenSnapshot("p1", "com.example", listOf(
                UiElement("@e1", "TextView", "群聊", 500, 80, listOf(400, 40, 600, 110), null, false, false, false),
            ), 1080, 2400)
            override suspend fun readVisibleText() = listOf(
                VisibleTextLine("群聊", listOf(420, 55, 580, 100)),
                VisibleTextLine("明天改到下午", listOf(150, 400, 720, 450)),
            )
        }
        val result = toolDispatcher(screen).executeRead(Part.ToolCall("o", "phone_observe", "{}"))
        val shown = result.content["visibleText"].toString()
        assertTrue(shown, "明天改到下午" in shown)
        assertTrue(shown, "群聊" !in shown)
        assertEquals(null, result.image)
    }
}
