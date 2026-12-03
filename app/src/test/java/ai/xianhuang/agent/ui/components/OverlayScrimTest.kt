package ai.xianhuang.agent.ui.components

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 浮层共用一层蒙层(0.6.18):叠几层都只有一层暗,关掉任一层深度不变。 */
class OverlayScrimTest {
    @After fun clear() = OverlayScrim.reset()

    @Test fun onlyFirstOpenOverlayDrawsScrim() {
        val sheet = Any(); val dialog = Any(); val third = Any()
        OverlayScrim.register(sheet)
        assertTrue(OverlayScrim.owns(sheet))
        OverlayScrim.register(dialog)
        OverlayScrim.register(third)
        assertTrue(OverlayScrim.owns(sheet))
        assertFalse(OverlayScrim.owns(dialog))
        assertFalse(OverlayScrim.owns(third))
        assertEquals(3, OverlayScrim.depth)
    }

    /** 反馈面板上开「写反馈」再关:下面那层仍是唯一一层蒙层。 */
    @Test fun closingTopKeepsSingleScrim() {
        val sheet = Any(); val dialog = Any()
        OverlayScrim.register(sheet); OverlayScrim.register(dialog)
        OverlayScrim.unregister(dialog)
        assertTrue(OverlayScrim.owns(sheet))
        assertEquals(1, OverlayScrim.depth)
    }

    /** 下面那层先关(关于页「写反馈」:面板关、对话框开):蒙层交给上面那层,屏幕不会一下变亮再变暗。 */
    @Test fun closingBottomHandsScrimToNext() {
        val sheet = Any(); val dialog = Any()
        OverlayScrim.register(sheet); OverlayScrim.register(dialog)
        OverlayScrim.unregister(sheet)
        assertTrue(OverlayScrim.owns(dialog))
    }

    @Test fun registerIsIdempotentForRecomposition() {
        val a = Any()
        repeat(5) { OverlayScrim.register(a) }
        assertEquals(1, OverlayScrim.depth)
    }
}

/** 页面里不直接用 androidx 的 AlertDialog / ModalBottomSheet / Dialog,都走 components 里共用蒙层的同名组件。 */
class OverlayScrimUsageTest {
    @Test fun noDirectPlatformOverlays() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main/java").isDirectory || File(it, "app/src/main/java").isDirectory }
        val src = File(root, "src/main/java").takeIf { it.isDirectory } ?: File(root, "app/src/main/java")
        val banned = listOf(
            Regex("""^import androidx\.compose\.material3\.(AlertDialog|ModalBottomSheet|BasicAlertDialog)$""", RegexOption.MULTILINE),
            Regex("""^import androidx\.compose\.ui\.window\.Dialog$""", RegexOption.MULTILINE),
            Regex("""androidx\.compose\.material3\.(AlertDialog|ModalBottomSheet)\("""),
            Regex("""androidx\.compose\.ui\.window\.Dialog\("""),
        )
        val offenders = src.walkTopDown().filter { it.extension == "kt" && it.name != "OverlayScrim.kt" }.filter { f ->
            val t = f.readText()
            banned.any { it.containsMatchIn(t) } ||
                // 星号导入 material3 时必须显式导入共用组件,否则会落到 material3 的同名函数
                (t.contains("import androidx.compose.material3.*") && Regex("""[^\w.](AlertDialog|ModalBottomSheet)\(""").findAll(t).any { m ->
                    !t.contains("import ai.xianhuang.agent.ui.components.${m.groupValues[1]}\n")
                })
        }.map { it.relativeTo(src).path }.toList()
        assertEquals(emptyList<String>(), offenders)
    }
}
