package ai.xianhuang.agent.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 横竖屏切换时 Activity 会重建,intent 仍是上次从通知/胶囊点进来的那个。
 * 重建时不能再按它打开对话,否则会从正在跑任务的对话切到旧对话(0.7.2.2 用户报)。
 */
class RotateKeepsConversationTest {
    private val src get() = File("src/main/java/ai/xianhuang/agent/ui/MainActivity.kt").readText()

    @Test fun openConversationExtraIsOnlyReadOnFreshLaunch() {
        val onCreate = src.substringAfter("override fun onCreate(savedInstanceState: Bundle?) {").substringBefore("setContent {")
        val guarded = onCreate.substringAfter("if (savedInstanceState == null) {").substringBefore("}")
        assertTrue(guarded.contains("requestedConversation = intent.getStringExtra(EXTRA_OPEN_CONVERSATION)"))
        assertTrue(guarded.contains("requestedFocus = intent.getStringExtra(EXTRA_FOCUS)"))
        // 守卫之外不能再有一处无条件读取
        val unguarded = onCreate.replace(guarded, "")
        assertTrue(!unguarded.contains("getStringExtra(EXTRA_OPEN_CONVERSATION)"))
    }

    @Test fun newIntentStillOpensTheTappedConversation() {
        val onNewIntent = src.substringAfter("override fun onNewIntent(intent: Intent) {").substringBefore("\n    }")
        assertTrue(onNewIntent.contains("requestedConversation = intent.getStringExtra(EXTRA_OPEN_CONVERSATION)"))
    }
}
