package ai.xianhuang.agent.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/**
 * 一点即生效卡动作按钮的排法(纯计算;宽度的单位随调用方,[OneTapActions] 里是像素)。
 *
 * 0.7.3.4 红米全新安装回归 R3:360dp 宽的屏上,开通询问卡的「暂停 / 这次不用 / 去开通手机操作」排一行,后两个等宽、字只一行,
 * 第三个被截成「去开通手机操…」;英文、俄文这些更长。依次试,先成的算:
 * 1. 等宽放得下:照旧等宽;
 * 2. 按各自要的宽放得下:字多的宽一点,余下的平分;
 * 3. 一行怎么分都放不下:主按钮折到下一行、占满整行,其余的留在第一行。
 */
internal object OneTapFit {
    /** [widths] 是各动作按钮的宽,顺序同 [plan] 的 needs(次按钮在前、主按钮最后);[fold] 为 true 时主按钮在第二行。 */
    data class Plan(val widths: List<Int>, val fold: Boolean)

    /**
     * [row] 整行宽;[leading] 左边的文字按钮(跳过、暂停)一共占多宽,含各自后面的间隔;[gap] 按钮之间的间隔;
     * [needs] 各动作按钮把字完整显示成一行要的宽(含内边距),次按钮在前、主按钮最后。
     */
    fun plan(row: Int, leading: Int, gap: Int, needs: List<Int>): Plan {
        val n = needs.size
        if (n == 0) return Plan(emptyList(), false)
        val avail = row - leading - gap * (n - 1)
        split(avail, needs)?.let { return Plan(it, false) }
        // 左边没有文字按钮、又只有这一个按钮:折了也不会更宽,照旧一行
        if (n == 1 && leading <= 0) return Plan(even(avail, 1), false)
        val rest = needs.dropLast(1)
        val restAvail = row - leading - gap * (rest.size - 1).coerceAtLeast(0)
        return Plan((split(restAvail, rest) ?: even(restAvail, rest.size)) + row.coerceAtLeast(0), true)
    }

    /** [avail] 宽里排下 [needs] 这几个按钮各自的宽;怎么分都排不下为 null。 */
    private fun split(avail: Int, needs: List<Int>): List<Int>? {
        val n = needs.size
        if (n == 0) return emptyList()
        if (avail <= 0) return null
        if (needs.all { it <= avail / n }) return even(avail, n)
        val spare = avail - needs.sum()
        return if (spare >= 0) fill(needs.map { it + spare / n }, avail) else null
    }

    private fun even(avail: Int, n: Int): List<Int> = if (n == 0) emptyList() else fill(List(n) { avail.coerceAtLeast(0) / n }, avail.coerceAtLeast(0))

    /** 除不尽剩下的几个像素给最后一个,几个按钮正好占满 [avail]。 */
    private fun fill(widths: List<Int>, avail: Int): List<Int> = widths.dropLast(1) + (avail - widths.dropLast(1).sum())
}

/**
 * 一点即生效卡的按钮区,按 [OneTapFit] 排,字放得下就不截:[leading] 是左边的文字按钮(跳过、暂停,各自定宽),
 * [options] 每项一颗按钮,第一项是主按钮(一行时在最右,折行时独占第二行),其余次按钮在它左边;点了直接交 [onPick]。
 * 测试标签同决策卡原来那一行(「decision-action-<选项序号>」,0 是主按钮)。
 * 现在只有询问卡用([DecisionItem.fitActions]);付款卡的按钮字短,还是原来那一行。
 */
@Composable
internal fun OneTapActions(
    options: List<String>,
    busy: Boolean,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit = {},
) {
    // 主按钮转圈时字不在、量出来的宽变小:沿用转圈前的排法,免得点下去那一刻按钮区从两行跳回一行
    val last = remember { arrayOfNulls<Pair<Int, OneTapFit.Plan>>(1) }
    Layout(
        content = {
            leading()
            // 每颗按钮包一层 Row:DecisionButton 要在 Row 里用,它在里面占满这层的宽,这层的宽由下面的排法给
            options.drop(1).forEachIndexed { i, o ->
                Row(Modifier.layoutId(ACTION)) {
                    DecisionButton(DecisionAnswer.split(o).first, enabled = !busy, modifier = Modifier.testTag("$DECISION_ACTION-${i + 1}")) { onPick(o) }
                }
            }
            options.firstOrNull()?.let { o ->
                Row(Modifier.layoutId(ACTION)) {
                    DecisionButton(DecisionAnswer.split(o).first, primary = true, enabled = !busy, loading = busy, modifier = Modifier.testTag("$DECISION_ACTION-0")) { onPick(o) }
                }
            }
        },
        modifier = modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val gap = ACTION_GAP.roundToPx()
        val height = DecisionButtonRowHeight.roundToPx()
        val (actions, texts) = measurables.partition { it.layoutId == ACTION }
        val leads = texts.map { it.measure(Constraints(maxHeight = height)) }
        val leading = leads.sumOf { it.width + gap }
        // 按钮把字完整显示成一行要的宽:字宽 + 内边距
        val needs = actions.map { it.maxIntrinsicWidth(height) }
        val row = if (constraints.hasBoundedWidth) constraints.maxWidth else leading + needs.sum() + gap * (needs.size - 1).coerceAtLeast(0)
        val plan = last[0]?.takeIf { busy && it.first == row && it.second.widths.size == actions.size }?.second
            ?: OneTapFit.plan(row, leading, gap, needs).also { last[0] = row to it }
        val buttons = actions.mapIndexed { i, m -> m.measure(Constraints.fixed(plan.widths[i].coerceAtLeast(0), height)) }
        val rows = if (plan.fold) 2 else 1
        layout(row, height * rows + gap * (rows - 1)) {
            var x = 0
            leads.forEach { it.placeRelative(x, (height - it.height) / 2); x += it.width + gap }
            buttons.forEachIndexed { i, b ->
                if (plan.fold && i == buttons.lastIndex) b.placeRelative(0, height + gap)
                else { b.placeRelative(x, 0); x += b.width + gap }
            }
        }
    }
}

private const val ACTION = "one-tap-action"
/** 按钮之间、两行之间都隔 8(同决策卡原来那一行)。 */
private val ACTION_GAP = 8.dp
