package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.capsule.CardActions
import ai.xianhuang.agent.ui.CardFitCases.Scenario
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 用户要求:「所有卡片不在卡片内上下滑动。卡片和选项框高度要和文案适应,只有一行文案的选项不要两行文案的高度。」
 * (a) 每种卡在每种文案下,卡片里没有能纵向滚动的节点;(b) 一行的选项比两行的矮,同一张卡里各选项不拉成一样高。
 */
@RunWith(AndroidJUnit4::class)
class CardFitTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private class Shown(val case: CardFitCases.Case, val scenario: Scenario, val width: Dp)
    private var shown by mutableStateOf<Shown?>(null)

    private fun host(capsule: Boolean = false) = compose.setContent {
        shown?.let { s ->
            androidx.compose.runtime.key(s) {
                HuangerTheme(dark = false, reduceMotion = true) {
                    Box(Modifier.width(s.width).padding(horizontal = if (capsule) 0.dp else 16.dp).testTag(CARD)) { s.case.content(s.scenario) }
                }
            }
        }
    }

    private fun show(case: CardFitCases.Case, scenario: Scenario, width: Dp = 400.dp) {
        compose.runOnIdle { shown = Shown(case, scenario, width) }
        compose.waitForIdle()
    }

    /** 能纵向滚动的节点:有纵向滚动范围,或认「按距离滚动」且上下滚得动。(单行文本框那种只横向滚的不算。) */
    private val scrollsVertically = SemanticsMatcher("scrolls vertically") { node ->
        SemanticsProperties.VerticalScrollAxisRange in node.config && node.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() > 0f
    }
    private val hasVerticalAxis = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    private fun optionHeights(): List<Dp> = with(compose.density) {
        compose.onAllNodesWithTag(DECISION_OPTION, useUnmergedTree = true).fetchSemanticsNodes().map { it.size.height.toDp() }
    }

    /** (a) 对话页正文里的每种卡 × 三种文案 × 400 / 360 宽:卡片里没有纵向滚动的节点(连滚动容器都没有)。 */
    @Test fun noBodyCardScrollsInsideItself() {
        host()
        for (case in CardFitCases.body) for (s in Scenario.entries) for (w in listOf(400.dp, 360.dp)) {
            show(case, s, w)
            val inside = compose.onAllNodes(hasAnyAncestor(hasTestTag(CARD)) and hasVerticalAxis, useUnmergedTree = true).fetchSemanticsNodes()
            assertEquals("${case.label} / ${s.label} / $w 卡片里有纵向滚动的节点", 0, inside.size)
        }
    }

    /** (b) 一行的选项就是一行的高(48dp),两行的才更高;同一张卡里不拉成一样高。 */
    @Test fun singleLineOptionsAreShorterThanTwoLineOnes() {
        host()
        val ask = CardFitCases.body.first { it.id == "ask" }
        show(ask, Scenario.Single)
        val single = optionHeights()
        assertEquals(3, single.size)
        single.forEach { assertEquals("一行的选项高 48dp:$single", 48f, it.value, 0.6f) }
        show(ask, Scenario.Mixed)
        val mixed = optionHeights()
        // 第 1、3 项带副标题(两行),第 2 项只有一行
        assertEquals("一行的那项还是 48dp:$mixed", 48f, mixed[1].value, 0.6f)
        assertTrue("两行的比一行的高得看得出来:$mixed", mixed[0] - mixed[1] >= 16.dp && mixed[2] - mixed[1] >= 16.dp)
        show(ask, Scenario.Long)
        val long = optionHeights()
        assertEquals("超长文案里一行的那项还是 48dp:$long", 48f, long[1].value, 0.6f)
        assertTrue("字多的跟着长高:$long", long[0] > mixed[0] && long[2] > long[1])
    }

    /** 选项写死的卡(断点继续、分享路书、密码箱、先问用户、花钱确认、换任务):一行的字就是 48dp,不为副标题预留一行。 */
    @Test fun fixedOptionCardsDoNotReserveASecondLine() {
        host()
        for (id in listOf("confirm", "recover", "switch", "share", "vault", "askfirst")) {
            val case = CardFitCases.body.first { it.id == id }
            show(case, Scenario.Single)
            val h = optionHeights()
            assertTrue("${case.label} 有选项", h.isNotEmpty())
            h.forEach { assertEquals("${case.label} 一行的选项高 48dp:$h", 48f, it.value, 0.6f) }
        }
        // 第二项字多折行:只有它变高
        val recover = CardFitCases.body.first { it.id == "recover" }
        show(recover, Scenario.Mixed, 360.dp)
        val h = optionHeights()
        assertEquals(48f, h[0].value, 0.6f)
        assertTrue("折行的那项更高:$h", h[1] - h[0] >= 16.dp)
    }

    /** 卡片整张按内容高:超长文案比全单行的高;不再有 600dp 的上限把内容关在卡片里滚。 */
    @Test fun cardGrowsWithItsContentInsteadOfScrolling() {
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                // 外面是能滚的对话列表(这里用一个竖向滚动的容器代替):卡片比一屏还高时由它滚,卡片自己按内容高
                Box(Modifier.width(360.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    Box(Modifier.testTag(CARD)) {
                        DecisionCard(listOf(DecisionItem("决策 · 很多选项", "选一个", (1..24).map { "第 $it 个选项\n这一项的说明写两行那么长，看看卡片是不是整张变高。" }, onPick = {}, onFree = {})))
                    }
                }
            }
        }
        compose.waitForIdle()
        val card = with(compose.density) { compose.onNodeWithTag(CARD).fetchSemanticsNode().size.height.toDp() }
        assertTrue("24 个两行选项的卡片按内容长到 600dp 以上(以前封顶 600、在里面滚):$card", card > 1500.dp)
        assertEquals(24, compose.onAllNodesWithTag(DECISION_OPTION, useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasAnyAncestor(hasTestTag(CARD)) and hasVerticalAxis, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /** 只读卡(决定后):还是决策卡,选中项高亮(选中态)、所有选项和按钮都不可用,点了不交任何东西。 */
    @Test fun decidedCardsAreReadOnlyAndKeepTheirSelection() {
        host()
        for (id in listOf("ask-decided", "askfirst-decided", "switch-decided")) {
            val case = CardFitCases.body.first { it.id == id }
            show(case, Scenario.Single)
            val opts = compose.onAllNodesWithTag(DECISION_OPTION, useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue("${case.label} 有选项", opts.isNotEmpty())
            assertTrue("${case.label} 选项都不可点", opts.all { SemanticsProperties.Disabled in it.config })
            assertEquals("${case.label} 有且只有一项选中", 1, opts.count { it.config.getOrElseNullable(SemanticsProperties.Selected) { null } == true })
            assertTrue("${case.label} 写着已决定", compose.onAllNodes(androidx.compose.ui.test.hasText("已决定", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        }
        show(CardFitCases.body.first { it.id == "paused-done" }, Scenario.Single)
        compose.onNodeWithText("继续").assertIsNotEnabled()
        compose.onNodeWithText("取消任务").assertIsNotEnabled()
    }

    // ---------- 悬浮胶囊放大卡 ----------

    private val calls = mutableListOf<String>()
    private val actions: CardActions = object : CardActions by CardFitCases.quietActions {
        override fun answer(runKey: String, text: String) { calls += "answer $runKey $text" }
    }

    /** 胶囊里的选项小卡自己不滚;一行的选项 44dp(小号),字多折行的更高。 */
    @Test fun capsuleDecisionDoesNotScrollInsideItselfAndFitsItsText() {
        host(capsule = true)
        for (case in CardFitCases.capsule(actions)) for (s in Scenario.entries) {
            show(case, s)
            val inside = compose.onAllNodes(hasAnyAncestor(hasTestTag("compact-decision")) and hasVerticalAxis, useUnmergedTree = true).fetchSemanticsNodes()
            assertEquals("${case.label} / ${s.label} 选项小卡里有纵向滚动的节点", 0, inside.size)
            val h = optionHeights()
            if (s == Scenario.Single) h.forEach { assertEquals("${case.label} 一行的选项 44dp:$h", 44f, it.value, 0.6f) }
            if (s == Scenario.Long) assertTrue("${case.label} 字多的选项更高:$h", h.max() - h.min() >= 16.dp)
        }
    }

    /**
     * 胶囊放大卡的取舍:窗口高度有限,选项多、字长放不下时,选项小卡不在自己里面滚、也不被截掉——
     * 它是对话那一段里的一条,由那一段(对话卡片的来回 / 任务卡片中间那段)整体滚动;滚到底能看到并点到「提交决定」。
     */
    @Test fun tallCapsuleDecisionScrollsWithTheConversationAreaAndStaysUsable() {
        host(capsule = true)
        for ((case, area) in CardFitCases.capsule(actions).zip(listOf("capsule-scroll", "capsule-thread"))) {
            calls.clear()
            show(case, Scenario.Long)
            // 承载它的那一段是能滚的,选项小卡在它里面
            val container = compose.onNodeWithTag(area).fetchSemanticsNode()
            assertTrue("${case.label} 的 $area 能纵向滚", scrollsVertically.matches(container) || container.config.contains(SemanticsActions.ScrollBy))
            compose.onAllNodes(hasAnyAncestor(hasTestTag(area)) and hasTestTag("compact-decision"), useUnmergedTree = true).fetchSemanticsNodes().let {
                assertEquals("${case.label} 选项小卡在 $area 里", 1, it.size)
            }
            // 往上滑这一段,滑到底:选最后一项、点「提交决定」都点得到
            repeat(6) { compose.onNodeWithTag(area).performTouchInput { swipeUp() } }
            compose.onNodeWithText("取消 rb4", substring = true).performTouchInputClick()
            compose.onNodeWithText("提交决定").performTouchInputClick()
            compose.runOnIdle { assertEquals("${case.label}", 1, calls.size) }
            assertTrue(calls.single(), calls.single().startsWith("answer a 取消 rb4"))
        }
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.performTouchInputClick() {
        assertIsDisplayedSafely()
        performTouchInput { down(center); up() }
        compose.waitForIdle()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertIsDisplayedSafely() {
        val node = fetchSemanticsNode()
        assertTrue("滚到底后应当看得见、没被截掉", node.boundsInWindow.height > 0f)
    }

    private companion object { const val CARD = "card-under-test" }
}
