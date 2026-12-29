package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.7.0.1 缺陷:悬浮大窗里最新一条是很长的「决策卡·需要你」(接管卡)时,「回到闲晃」被挤出卡片、小画面压到标题栏上。
 * 长标题 + 长接管卡下:卡片下方的「回到闲晃」、输入框、收起都在卡片里且看得见;接管卡的长字在卡里滚,三个按钮固定可见可点。
 * 360dp 宽,简体中文,浅 / 深色各截一张到外部文件目录 float-card-shots/。不登录、不联网。
 */
@RunWith(AndroidJUnit4::class)
class CapsuleLongCardShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions = object : CardActions {
        override fun collapse() { calls += "collapse" }
        override fun stop(runKey: String) {}
        override fun takeOver(runKey: String) { calls += "takeOver" }
        override fun finishedMyself(runKey: String) { calls += "finishedMyself" }
        override fun skip(runKey: String) { calls += "skip" }
        override fun handControl(runKey: String, on: Boolean) {}
        override fun resume(runKey: String) {}
        override fun answer(runKey: String, text: String) {}
        override fun approve(runKey: String, requestKey: Int) {}
        override fun decline(runKey: String, requestKey: Int) {}
        override fun openHuanger(conversationId: String?) { calls += "open $conversationId" }
        override fun zoom(on: Boolean) {}
        override fun openInput() {}
        override fun draft(text: String) {}
        override fun send() {}
        override fun freshChat(fresh: Boolean) {}
        override fun loadEarlier() {}
        override fun captureScreen() {}
        override fun dropScreen() {}
    }

    private val goal = "帮我看看转转的发票开出来了吗？发给钉钉里的干娅萍，顺便把重复的那张标出来，再核对一下其余几张的销售方是不是转转"
    private val need = "需要你：我核对了手上的 8 张票，真正属于转转「转转循环科技有限公司」开出的只有 2 张，而且都已被干娅萍指出是同一张 418 元" +
        "（红米 13C / 荣耀 Play7T）的重复件（发票号同为 26922000001332351901 里的内容重复发）。其余手机发票的销售方是昆仑通讯、鸿勝电子、" +
        "一凡数码，不是转转平台开的。所以现在钉钉上能发的转转发票其实就这一张 418 元。你要我怎么发？ A. 只把这张 418 元的转转发票再发一次给干娅萍" +
        "（她会看到重复文件） B. 先不发，我去转转里把这几个手机订单逐笔重新申请开票，开出新的再发 C. 把昆仑、鸿勝、一凡数码那 3 张也一起发过去（说明不是转转开的）"

    private fun frame(): Bitmap = Bitmap.createBitmap(270, 600, Bitmap.Config.ARGB_8888).apply {
        Canvas(this).apply { drawColor(android.graphics.Color.WHITE); drawRect(0f, 0f, 270f, 60f, Paint().apply { color = android.graphics.Color.LTGRAY }) }
    }

    private fun card(): CardView.Detail {
        val r = CardRun(
            CapsuleRun("a", "c-a", TaskState.WaitingTakeover("decision", ""), goal = goal),
            CapsuleKind.NeedTakeover, need, System.currentTimeMillis() - 83_000L,
        )
        return CardView.Detail(r, CapsuleCards.content(r))
    }

    private fun show(dark: Boolean, height: Dp, preview: Bitmap?) {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(360.dp).background(if (dark) Color(0xFF101010) else Color(0xFFE9E6E1)).testTag("shot")) {
                    CapsuleCard(card(), preview, false, actions, { if (it == null) null else "1:23" }, height = height)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun bounds(n: SemanticsNodeInteraction): Rect = n.fetchSemanticsNode().boundsInRoot

    private fun inside(card: Rect, what: String, n: SemanticsNodeInteraction) {
        n.assertIsDisplayed()
        val b = bounds(n)
        assertTrue("「$what」$b 不在卡片 $card 里", b.top >= card.top - 0.5f && b.bottom <= card.bottom + 0.5f && b.height > 0f)
    }

    /** 卡片下方的「回到闲晃」(card_back_to_huanger)、输入框、收起都在卡片可见区域里;接管卡三个按钮不用滚就看得见、点得到;小画面不压到标题栏上。 */
    private fun assertLayout() {
        val card = bounds(compose.onNodeWithTag("capsule-card"))
        val header = bounds(compose.onNodeWithTag("capsule-header"))
        val back = InstrumentationRegistry.getInstrumentation().targetContext.getString(ai.xianhuang.agent.R.string.card_back_to_huanger)
        assertEquals("回到闲晃", back)
        inside(card, "回到闲晃", compose.onNodeWithText(back))
        inside(card, "输入框", compose.onNodeWithTag("capsule-input"))
        inside(card, "收起", compose.onNodeWithContentDescription(CardCopy.COLLAPSE))
        listOf("跳过", "已完成，交回", "我来操作").forEach { inside(card, it, compose.onNodeWithText(it)) }
        val takeover = bounds(compose.onNodeWithTag("capsule-takeover"))
        assertTrue("接管卡 $takeover 压到标题栏 $header 上", takeover.top >= header.bottom)
        val shot = bounds(compose.onNodeWithTag("capsule-scroll"))
        assertTrue("小画面那一行 $shot 压到标题栏 $header 上", shot.top >= header.bottom - 0.5f)
        // 卡片里那段长字自己能滚(滚到底也不把按钮带走)
        compose.onNodeWithTag(ai.xianhuang.agent.ui.TAKEOVER_TEXT_SCROLL).performTouchInput { swipeUp() }
        compose.waitForIdle()
        listOf("我来操作", back).forEach { inside(card, it, compose.onNodeWithText(it)) }
    }

    private fun save(name: String) {
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "float-card-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun longTakeoverLight() { show(false, 460.dp, frame()); save("long-takeover-light"); assertLayout(); save("long-takeover-light-scrolled") }
    @Test fun longTakeoverDark() { show(true, 460.dp, frame()); save("long-takeover-dark"); assertLayout(); save("long-takeover-dark-scrolled") }

    /** 还没有画面(占位)、卡片更矮时也一样。 */
    @Test fun longTakeoverShortCardNoScreen() { show(false, 360.dp, null); assertLayout() }

    /** 按钮点得到、去向不变;「回到闲晃」和收起也点得到。 */
    @Test fun buttonsStillWork() {
        show(false, 460.dp, frame())
        compose.onNodeWithText("我来操作").performClick()
        compose.onNodeWithText("回到闲晃").performClick()
        compose.onNodeWithContentDescription(CardCopy.COLLAPSE).performClick()
        compose.waitForIdle()
        assertEquals(listOf("takeOver", "open c-a", "collapse"), calls)
    }

    // ---- 0.7.0.3 补测:同一个悬浮大窗里,别的长卡(提问带选项、花钱确认、对话卡片下面的接管卡)也不能把「回到闲晃」、输入框挤出去 ----

    private fun show(dark: Boolean, height: Dp, card: CardView, thread: ChatThread? = null, preview: Bitmap? = frame()) {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(360.dp).background(if (dark) Color(0xFF101010) else Color(0xFFE9E6E1)).testTag("shot")) {
                    CapsuleCard(card, preview, false, actions, { if (it == null) null else "1:23" }, thread = thread, height = height)
                }
            }
        }
        compose.waitForIdle()
    }

    /** 底部操作区(回到闲晃、输入框、收起)始终在卡片里,小画面那一行不压到标题栏上。 */
    private fun assertFooterVisible(withInput: Boolean = true) {
        val card = bounds(compose.onNodeWithTag("capsule-card"))
        val back = InstrumentationRegistry.getInstrumentation().targetContext.getString(ai.xianhuang.agent.R.string.card_back_to_huanger)
        inside(card, "回到闲晃", compose.onNodeWithText(back))
        if (withInput) inside(card, "输入框", compose.onNodeWithTag("capsule-input"))
        inside(card, "收起", compose.onNodeWithContentDescription(CardCopy.COLLAPSE))
    }

    private val longOptions = listOf("A. 只把这张 418 元的转转发票再发一次给干娅萍", "B. 先不发，我去转转里把这几个手机订单逐笔重新申请开票", "C. 把昆仑、鸿勝、一凡数码那 3 张也一起发过去")

    private fun run(state: TaskState, kind: CapsuleKind) = CardRun(CapsuleRun("a", "c-a", state, goal = goal), kind, need, System.currentTimeMillis() - 83_000L)

    /** 任务卡片:很长的提问 + 多个长选项,浅色、深色各一张。 */
    private fun longQuestion(dark: Boolean) {
        val r = run(TaskState.WaitingInput(need.repeat(2), longOptions), CapsuleKind.NeedAnswer)
        show(dark, 460.dp, CardView.Detail(r, CapsuleCards.content(r)))
        assertFooterVisible(); save("long-question-" + if (dark) "dark" else "light")
    }
    @Test fun longQuestionKeepsFooterLight() = longQuestion(false)
    @Test fun longQuestionKeepsFooterDark() = longQuestion(true)

    /** 任务卡片:很长的花钱确认。 */
    @Test fun longConfirmKeepsFooter() {
        val content = CardContent.Confirm("要你同意:" + need, need.repeat(2), 7)
        val r = run(TaskState.Running(3, "note", "tap"), CapsuleKind.NeedConfirm)
        show(false, 460.dp, CardView.Detail(r, content))
        // 要你同意时先处理那件事,本来就没有输入框
        assertFooterVisible(withInput = false); save("long-confirm-light")
    }

    /** 对话卡片:下面不跟来回滚的那张接管卡很长,不把输入框和「回到闲晃」挤出去。 */
    @Test fun chatCardLongPinnedTakeoverKeepsFooter() {
        val r = run(TaskState.WaitingTakeover("decision", ""), CapsuleKind.NeedTakeover)
        show(false, 560.dp, CardView.Chat("c-a", r, CapsuleCards.content(r)), preview = null)
        assertFooterVisible(); save("chat-long-takeover-light")
        listOf("跳过", "已完成，交回", "我来操作").forEach { inside(bounds(compose.onNodeWithTag("capsule-card")), it, compose.onNodeWithText(it)) }
    }
}
