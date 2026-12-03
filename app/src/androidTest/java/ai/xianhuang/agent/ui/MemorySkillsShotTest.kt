package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.memory.MemoryItem
import ai.xianhuang.agent.core.memory.MemoryPersistence
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.settings.MemorySettings
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Real Compose pages with isolated empty local data. No login, network, or personal records. */
class MemorySkillsShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After fun cleanup() { scope.cancel() }

    private fun shot(skills: Boolean, dark: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = MemoryStore(object : MemoryPersistence {
            override fun load() = emptyList<MemoryItem>()
            override fun save(items: List<MemoryItem>) = Unit
        }, System::currentTimeMillis, { java.util.UUID.randomUUID().toString() })
        val settings = File(context.cacheDir, "memory-skills-shot.json").apply { delete() }
        val vm = MemoryViewModel(store, MemorySettings(settings), null, scope)
        compose.setContent {
            HuangerTheme(dark = dark) {
                if (skills) SkillsScreen(vm, {}) else MemoryScreen(vm, {})
            }
        }
        compose.waitForIdle()
        // Reject a cropped viewport: the last functional row must remain in the full root.
        val last = compose.onNodeWithText(if (skills) "导入技能" else "全部清除")
            .fetchSemanticsNode().boundsInRoot
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        check(last.bottom <= root.bottom && last.top >= root.top)
        val name = "${if (skills) "skills" else "memory"}-${if (dark) "dark" else "light"}-fixture"
        val output = File(context.getExternalFilesDir(null), "memory-skills/$name.png")
        output.parentFile!!.mkdirs()
        output.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun memoryLight() = shot(skills = false, dark = false)
    @Test fun memoryDark() = shot(skills = false, dark = true)
    @Test fun skillsLight() = shot(skills = true, dark = false)
    @Test fun skillsDark() = shot(skills = true, dark = true)
}
