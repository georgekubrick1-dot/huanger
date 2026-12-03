package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.BodyMessage
import ai.xianhuang.agent.chat.FOLLOWUP_AUTHOR
import ai.xianhuang.agent.ui.biz.CardBatchItem
import ai.xianhuang.agent.ui.biz.CardItem
import ai.xianhuang.agent.ui.biz.TurnCardBatch
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * 0.7.0.1:所有定位(从通知、安排点进来的闪烁,和搜索跳转)都是同一种左右顶到屏幕边的直角通栏;
 * 色带超出气泡可见部分的上下两截一样高([JumpBand.GAP]),不盖到相邻消息。
 *
 * 360dp 宽,列表左右各 16dp(同对话页),每一行包一层 [JumpHighlight](同 ChatScreen 的正文行),行与行之间不留空(同 LazyColumn)。
 * 量法不靠颜色阈值:
 * - 气泡的上下沿、相邻消息的上下沿都取 semantics bounds(气泡用 [jumpBubble] 标的 [JumpBubbleKey],时间标签取那行字);
 * - 色带在哪:同一个画面先截一张不高亮的,再打开高亮截一张,两张逐像素比,变了的就是色带(两张只差这一个状态)。
 * 截图(高亮后那张)存外部文件目录 flash-band-shots/;各类消息量出来的边距写进 flash-band-shots/margins.txt。
 */
@RunWith(AndroidJUnit4::class)
class FlashBandShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private var seq = 0L
    private fun msg(author: String, text: String) =
        BodyMessage(eventId = "e${++seq}", atMs = 0L, sequence = seq, conversationId = "c", runId = "r", kind = "text", text = text, author = author)

    private val user = msg("user", "看看麦当劳外卖到哪了")
    private val reply = msg("assistant", "您的麦当劳外卖已经送到了，App 上显示「已送达」，四步进度全部走完。趁热吃吧。")
    private val reply2 = msg("assistant", "我先打开麦当劳 App，查看一下订单状态。")
    private val reply3 = msg("assistant", "订单在骑手手上，预计 12 分钟送到。")
    private val cardsReply = msg("assistant", "顺便给你找了两份附近的精选：[card:0]要不要我帮你把晚饭也订了？")
    private val followup = msg(FOLLOWUP_AUTHOR, "查看「麦当劳」的外卖进度")
    private val timeAt = 1_700_000_000_000L

    /** 一行:时间标签,或一条正文消息。 */
    private sealed interface Row
    private data class Time(val at: Long) : Row
    private data class Msg(val m: BodyMessage) : Row

    private val cards = CardBatchItem(0, 0L, "biz_show_cards", listOf(
        CardItem("curation", "c1", "杭州本地人常去的小馆子", "12 家店", null, badge = "精选"),
        CardItem("curation", "c2", "西湖边看雪", "8 家店", null, badge = "精选"),
    ))

    private fun setRows(dark: Boolean, rows: List<Row>, target: String?, flash: Boolean, on: () -> Boolean) {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = false) {
                val page = if (dark) Color(0xFF121212) else Color(0xFFFAF6F0)
                Column(Modifier.width(360.dp).background(page).testTag("shot")) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        rows.forEachIndexed { k, r -> Box(Modifier.testTag("row-$k")) {
                            when (r) {
                                is Time -> TimeLabel(r.at)
                                is Msg -> JumpHighlight(r.m.eventId == target && on(), reduceMotion = false, flash = flash) {
                                    val slot = if (r.m === cardsReply) BubbleCards(listOf(cards)) { TurnCardBatch(it, open = {}, send = { true }) } else null
                                    BodyMessageBubble(r.m, null, slot)
                                }
                            }
                        } }
                    }
                }
            }
        }
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(FLASH_MS + 1_000L)
        compose.waitForIdle()
    }

    private val shotRoot: Rect get() = compose.onNodeWithTag("shot").fetchSemanticsNode().boundsInRoot

    /** 所有标了 [JumpBubbleKey] 的气泡,从上到下(相对截图左上角,像素)。 */
    private fun bubbles(): List<Rect> {
        val o = shotRoot.topLeft
        return compose.onAllNodes(SemanticsMatcher.keyIsDefined(JumpBubbleKey), useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.boundsInRoot.translate(-o) }.sortedBy { it.top }
    }

    private fun timeBounds(at: Long): Rect = compose.onNodeWithText(ChatTime.label(at), useUnmergedTree = true)
        .fetchSemanticsNode().boundsInRoot.translate(-shotRoot.topLeft)

    private fun save(bmp: Bitmap, name: String) {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "flash-band-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val px get() = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density

    /**
     * 一个场景:[rows] 里 eventId == [target] 那条定位。断言:
     * 1. 左右顶边:最左、最右一列都有色带;
     * 2. 直角、没有描边:色带在每一列上的上下沿都一样(左右边缘、列表内边距里、气泡外几列);
     * 3. 上下超出气泡可见部分(semantics bounds)一样高,差不过 1dp,且都大于 0;
     * 4. 不盖到相邻消息:色带上沿不高于上一条可见部分的下沿,下沿不低于下一条的上沿。
     */
    private fun scene(name: String, dark: Boolean, rows: List<Row>, target: BodyMessage, flash: Boolean) {
        var on by mutableStateOf(false)
        setRows(dark, rows, target.eventId, flash) { on }
        settle()
        val before = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        on = true
        settle()
        val after = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        save(after, name)
        compose.onNodeWithTag(if (flash) "jump-flash" else "jump-highlight").assertExists()

        val w = after.width
        fun changedRows(x: Int) = (0 until after.height).filter { y -> after.getPixel(x, y) != before.getPixel(x, y) }
        // 1) 左右顶边
        val left = changedRows(0); val right = changedRows(w - 1)
        assertTrue("$name:最左一列没有色带", left.isNotEmpty())
        assertTrue("$name:最右一列没有色带", right.isNotEmpty())
        val top = left.first(); val bottom = left.last()
        assertEquals("$name:最左一列色带应是连续的一段", bottom - top + 1, left.size)
        // 2) 直角、没有描边:边缘几列和内边距里的几列,色带上下沿完全一样
        val pad = (16 * px).toInt()
        listOf(1, pad / 2, pad - 1, w - pad, w - 2, w - 1).forEach { x ->
            val r = changedRows(x)
            assertEquals("$name:第 $x 列色带上沿和最左列不一样(圆角或描边)", top, r.first())
            assertEquals("$name:第 $x 列色带下沿和最左列不一样(圆角或描边)", bottom, r.last())
        }
        // 3) 上下超出量一样
        val all = bubbles()
        val i = all.indexOfFirst { b -> b.top <= (top + bottom) / 2f && b.bottom >= (top + bottom) / 2f }
        assertTrue("$name:色带中间没有对上哪个气泡", i >= 0)
        val bubble = all[i]
        val above = bubble.top - top
        val below = (bottom + 1) - bubble.bottom
        val log = "$name:气泡 ${bubble.top}..${bubble.bottom} px,色带 $top..${bottom + 1} px,上超出 ${above / px}dp,下超出 ${below / px}dp"
        Log.i("FlashBand", log)
        assertTrue("$log;上下超出差过 1dp", abs(above - below) <= px)
        assertTrue("$log;上下都应超出", above > 0 && below > 0)
        // 4) 不盖到相邻消息(时间标签按字的范围算)
        val neighbors = all.filterIndexed { j, _ -> j != i } + rows.filterIsInstance<Time>().map { timeBounds(it.at) }
        neighbors.filter { it.bottom <= bubble.top }.maxByOrNull { it.bottom }?.let { prev ->
            assertTrue("$log;盖到了上一条(下沿 ${prev.bottom})", top >= prev.bottom - 0.5f)
        }
        neighbors.filter { it.top >= bubble.bottom }.minByOrNull { it.top }?.let { next ->
            assertTrue("$log;盖到了下一条(上沿 ${next.top})", bottom + 1 <= next.top + 0.5f)
        }
    }

    private val single = listOf(Msg(user), Msg(reply), Msg(reply2))
    private val adjacent = listOf(Msg(user), Msg(reply2), Msg(reply), Msg(reply3))

    @Test fun flashUserLight() = scene("flash-user-light", false, single, user, flash = true)
    @Test fun flashUserDark() = scene("flash-user-dark", true, single, user, flash = true)
    @Test fun flashReplyLight() = scene("flash-reply-light", false, single, reply, flash = true)
    @Test fun flashReplyDark() = scene("flash-reply-dark", true, single, reply, flash = true)
    @Test fun flashAdjacentLight() = scene("flash-adjacent-light", false, adjacent, reply, flash = true)
    @Test fun flashAdjacentDark() = scene("flash-adjacent-dark", true, adjacent, reply, flash = true)
    @Test fun searchUserLight() = scene("search-user-light", false, single, user, flash = false)
    @Test fun searchUserDark() = scene("search-user-dark", true, single, user, flash = false)
    @Test fun searchReplyLight() = scene("search-reply-light", false, single, reply, flash = false)
    @Test fun searchReplyDark() = scene("search-reply-dark", true, single, reply, flash = false)
    @Test fun searchAdjacentLight() = scene("search-adjacent-light", false, adjacent, reply, flash = false)
    @Test fun searchAdjacentDark() = scene("search-adjacent-dark", true, adjacent, reply, flash = false)

    // 带卡片的回答、跟进行、紧挨时间标签的消息:同样的断言
    private val mixed = listOf(Time(timeAt), Msg(reply2), Msg(cardsReply), Msg(reply3), Msg(followup), Msg(user), Msg(reply))
    @Test fun flashCardsReplyLight() = scene("flash-cards-light", false, mixed, cardsReply, flash = true)
    @Test fun flashFollowupDark() = scene("flash-followup-dark", true, mixed, followup, flash = true)
    @Test fun searchAfterTimeLight() = scene("search-after-time-light", false, mixed, reply2, flash = false)

    /**
     * 量各类消息的真实外边距(行的上下沿到气泡可见部分)和相邻消息可见部分之间的间距(semantics bounds,dp),写进 margins.txt;
     * 断言最紧的相邻间距不小于 [JumpBand.GAP]:色带只从目标这一边伸进间距里,不超过间距就不盖到相邻消息。
     */
    @Test fun measureMargins() {
        val names = listOf("时间标签", "用户气泡", "晃儿回答(接用户)", "晃儿回答(紧接回答)", "带卡片的回答", "晃儿回答(接卡片)", "跟进行", "用户气泡(接跟进行)", "晃儿回答")
        val rows = listOf(Time(timeAt), Msg(user), Msg(reply), Msg(reply2), Msg(cardsReply), Msg(reply3), Msg(followup), Msg(user.copy(eventId = "u2")), Msg(reply.copy(eventId = "r9")))
        setRows(false, rows, null, false) { false }
        settle()
        val o = shotRoot.topLeft
        val rowRects = rows.indices.map { compose.onNodeWithTag("row-$it").fetchSemanticsNode().boundsInRoot.translate(-o) }
        val b = bubbles()
        assertEquals("气泡数", rows.size - 1, b.size)
        val visible = listOf(timeBounds(timeAt)) + b
        val out = StringBuilder("类型\t上外边距dp\t下外边距dp\t可见高dp\t和上一条可见间距dp\n")
        var minGap = Float.MAX_VALUE
        fun f(v: Float) = "%.1f".format(v)
        visible.forEachIndexed { k, r ->
            val row = rowRects[k]
            val gap = if (k == 0) null else (r.top - visible[k - 1].bottom) / px
            gap?.let { minGap = minOf(minGap, it) }
            out.append("${names[k]}\t${f((r.top - row.top) / px)}\t${f((row.bottom - r.bottom) / px)}\t${f(r.height / px)}\t${gap?.let(::f) ?: "-"}\n")
        }
        out.append("最小相邻间距 ${f(minGap)}dp,GAP ${JumpBand.GAP.value}dp\n")
        Log.i("FlashBand", out.toString())
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "flash-band-shots").apply { mkdirs() }
        File(dir, "margins.txt").writeText(out.toString())
        assertTrue("最紧的相邻间距 ${minGap}dp 小于 GAP", minGap >= JumpBand.GAP.value - 0.05f)
    }
}
