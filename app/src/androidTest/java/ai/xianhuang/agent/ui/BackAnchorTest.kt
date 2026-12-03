package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.components.BackStackStates
import ai.xianhuang.agent.ui.components.PageScaffold
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.6.17 返回保持锚点:列表滚到中部点进下一页,返回后还在同一位置;退出去再进来从顶上开始。 */
@RunWith(AndroidJUnit4::class)
class BackAnchorTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun returningFromANextPageKeepsTheScrollPosition() {
        var stack by mutableStateOf(listOf("list"))
        compose.setContent {
            BackStackStates(stack) { page ->
                if (page == "list") PageScaffold("列表", onBack = {}) {
                    repeat(40) { i ->
                        Text("第 $i 行", Modifier.testTag("row-$i").height(56.dp))
                    }
                    Text("进下一页", Modifier.testTag("go"))
                } else PageScaffold("下一页", onBack = { stack = stack.dropLast(1) }) { Spacer(Modifier.height(10.dp)) }
            }
        }
        compose.onNodeWithTag("row-20").performScrollTo()
        compose.waitForIdle()
        val before = compose.onNodeWithTag("row-20").fetchSemanticsNode().boundsInRoot.top
        assertTrue("scrolled into the middle", compose.onNodeWithTag("row-0").fetchSemanticsNode().boundsInRoot.top < 0f)

        compose.runOnIdle { stack = stack + "next" }
        compose.onNodeWithText("下一页").assertExists()
        compose.runOnIdle { stack = stack.dropLast(1) }
        compose.waitForIdle()

        val after = compose.onNodeWithTag("row-20").fetchSemanticsNode().boundsInRoot.top
        assertEquals(before, after, 0.5f)
    }

    @Test
    fun leavingThePageForgetsItsPosition() {
        var stack by mutableStateOf(listOf("root", "list"))
        compose.setContent {
            BackStackStates(stack) { page ->
                if (page == "list") PageScaffold("列表", onBack = {}) {
                    repeat(40) { i -> Text("第 $i 行", Modifier.testTag("row-$i").height(56.dp)) }
                } else PageScaffold("根", onBack = {}) { Text("根页") }
            }
        }
        compose.onNodeWithTag("row-30").performScrollTo()
        compose.runOnIdle { stack = listOf("root") }
        compose.onNodeWithText("根页").assertExists()
        compose.runOnIdle { stack = listOf("root", "list") }
        compose.waitForIdle()
        assertEquals(compose.onNodeWithTag("row-0").fetchSemanticsNode().boundsInRoot.top > 0f, true)
    }
}
