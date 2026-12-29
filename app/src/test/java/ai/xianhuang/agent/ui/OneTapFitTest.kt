package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.7.3.4 红米全新安装回归 R3:720×1600(宽 360dp)、默认字号下,开通询问卡的第三个按钮「去开通手机操作」被截成「去开通手机操…」。
 * 下面的数是那台机上的像素(1dp = 2px):卡里一行宽 295dp,「暂停」文字按钮 85dp,间隔 8dp,按钮字 13sp、左右内边距各 4dp。
 */
class OneTapFitTest {
    private val row = 590
    private val gap = 16
    /** 「暂停」文字按钮 85dp,加它后面的间隔。 */
    private val pause = 170 + gap
    /** 13sp 的汉字一个 26px,加左右内边距 16px。 */
    private fun han(chars: Int) = chars * 26 + 16

    private fun plan(needs: List<Int>, leading: Int = pause, width: Int = row) = OneTapFit.plan(width, leading, gap, needs)

    /** 一行里:左边的文字按钮 + 各按钮 + 间隔正好占满整行。 */
    private fun assertFillsRow(p: OneTapFit.Plan, leading: Int = pause, width: Int = row) {
        val first = if (p.fold) p.widths.dropLast(1) else p.widths
        if (first.isNotEmpty()) assertEquals(width, leading + first.sum() + gap * (first.size - 1))
        if (p.fold) assertEquals(width, p.widths.last())
    }

    @Test fun phoneAskCardOn360dpShowsAllThreeLabelsOnOneRow() {
        // 「这次不用」「去开通手机操作」:原来两个各 194px,第二个要 198px,被截
        val needs = listOf(han(4), han(7))
        assertTrue("原来的等宽排法放不下", needs.last() > (row - pause - gap) / 2)
        val p = plan(needs)
        assertFalse(p.fold)
        p.widths.zip(needs).forEach { (w, need) -> assertTrue("$w >= $need", w >= need) }
        // 余下的宽平分,主按钮只比次按钮宽出字多的那一截
        assertEquals(needs[1] - needs[0], p.widths[1] - p.widths[0])
        assertFillsRow(p)
    }

    @Test fun labelsThatFitKeepTheOldEqualWidths() {
        // 第二张卡「这次不用」「继续开通」、付款卡这类短字:和原来一样等宽
        assertEquals(OneTapFit.Plan(listOf(194, 194), false), plan(listOf(han(4), han(4))))
        assertEquals(OneTapFit.Plan(listOf(194, 194), false), plan(listOf(han(2), han(6))))
        // 正好放得下也算
        assertEquals(OneTapFit.Plan(listOf(194, 194), false), plan(listOf(194, 194)))
        // 除不尽的像素给最后一个(主按钮),一行占满
        val odd = plan(listOf(100, 100, 100), leading = 0, width = 601)
        assertEquals(listOf(189, 189, 191), odd.widths)
        assertFillsRow(odd, leading = 0, width = 601)
    }

    @Test fun longLabelsFoldThePrimaryButtonOntoItsOwnFullWidthRow() {
        // 俄文「Не сейчас」「Включить управление телефоном」:一行怎么分都放不下
        val needs = listOf(150, 420)
        assertTrue(needs.sum() > row - pause - gap)
        val p = plan(needs)
        assertTrue(p.fold)
        // 主按钮占满整行,放得下;次按钮留在「暂停」右边,占满第一行剩下的宽
        assertEquals(listOf(row - pause, row), p.widths)
        assertTrue(p.widths[1] >= needs[1])
        assertFillsRow(p)
    }

    @Test fun foldedFirstRowSharesTheRestByNeed() {
        // 三个选项:主按钮折下去,另外两个在第一行按各自要的宽分
        val p = plan(listOf(120, 250, 500))
        assertTrue(p.fold)
        assertEquals(3, p.widths.size)
        assertTrue(p.widths[0] >= 120 && p.widths[1] >= 250)
        assertEquals(row, p.widths[2])
        assertFillsRow(p)
    }

    @Test fun nothingFitsEvenFoldedStillFillsBothRows() {
        // 字长到折了也放不下:第一行等分、主按钮占满整行,多出的字照旧省略,不出界
        val p = plan(listOf(600, 600, 900))
        assertTrue(p.fold)
        assertEquals(row, p.widths.last())
        assertEquals(p.widths[0], p.widths[1] - (row - pause - gap) % 2)
        assertFillsRow(p)
        assertTrue(p.widths.all { it in 0..row })
    }

    @Test fun singleButtonFoldsOnlyWhenThatGivesItMoreRoom() {
        // 只有一个按钮、左边有「暂停」:折下去能多出「暂停」那一截
        assertEquals(OneTapFit.Plan(listOf(row - pause), false), plan(listOf(300)))
        assertEquals(OneTapFit.Plan(listOf(row), true), plan(listOf(500)))
        // 左边什么都没有:折了也不会更宽,照旧一行
        assertEquals(OneTapFit.Plan(listOf(row), false), plan(listOf(900), leading = 0))
    }

    @Test fun degenerateSizesNeverGoNegative() {
        assertEquals(OneTapFit.Plan(emptyList(), false), plan(emptyList()))
        // 行比「暂停」还窄(量不到宽的那一帧):不出负数
        val p = OneTapFit.plan(row = 100, leading = pause, gap = gap, needs = listOf(han(4), han(7)))
        assertTrue(p.widths.all { it >= 0 })
        assertTrue(OneTapFit.plan(row = 0, leading = 0, gap = gap, needs = listOf(10)).widths.all { it >= 0 })
    }

    private fun src(name: String) = File("src/main/java/ai/xianhuang/agent/ui/$name").readText()

    @Test fun onlyTheInquiryCardOptsInAndThePayCardKeepsItsRow() {
        val inquiry = src("InquiryCard.kt").substringAfter("internal fun InquiryDecision(").substringBefore("internal fun InquiryDecided(")
        assertTrue(inquiry.contains("fitActions = true,"))
        // 已答过的只读卡、付款卡不开:还是原来那一行
        assertFalse(src("InquiryCard.kt").substringAfter("internal fun InquiryDecided(").contains("fitActions"))
        assertFalse(src("PayCardDecision.kt").contains("fitActions"))
        val card = src("DecisionCard.kt")
        assertTrue(card.contains("if (item.fitActions && item.oneTap && !readOnly && !(item.freeForm && state.other.isNotBlank())) OneTapActions(options, item.busy, item.onPick) {"))
        // 原来那一行的一点即生效分支还在(付款卡走它)
        assertTrue(card.contains("} else if (item.oneTap && !readOnly) {"))
        assertTrue(card.contains("val fitActions: Boolean = false,"))
    }

    @Test fun fittedButtonsKeepTheTagsAndOrderOfTheOldRow() {
        val actions = src("OneTapActions.kt").substringAfter("internal fun OneTapActions(")
        // 次按钮在前、主按钮最后(一行时最右);标签同原来:0 是主按钮
        val secondary = actions.indexOf("Modifier.testTag(\"\$DECISION_ACTION-\${i + 1}\")")
        val primary = actions.indexOf("Modifier.testTag(\"\$DECISION_ACTION-0\")")
        assertTrue(secondary in 0 until primary)
        assertTrue(actions.contains("primary = true, enabled = !busy, loading = busy"))
        // 从右往左的语言(阿拉伯文)跟着镜像
        assertTrue(actions.contains("placeRelative("))
        assertFalse(actions.contains(".place("))
    }
}
