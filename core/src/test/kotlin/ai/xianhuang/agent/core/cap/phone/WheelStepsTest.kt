package ai.xianhuang.agent.core.cap.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 拿几种模拟的滚轮跑 [WheelSteps]:一下一格的数字滚轮(循环、不循环、往前变小)、一下好几格的列表、文字列表。 */
class WheelStepsTest {
    /** 模拟一个滚轮:[values] 从上到下,[index] 选中的,一下滚 [perAction] 格,[wrap] 循环。 */
    private class Wheel(val values: List<String>, var index: Int, val wrap: Boolean, val perAction: Int = 1, val forwardIsNext: Boolean = true) {
        fun step(forward: Boolean) {
            val d = (if (forward == forwardIsNext) 1 else -1) * perAction
            index = if (wrap) Math.floorMod(index + d, values.size) else (index + d).coerceIn(0, values.size - 1)
        }
        val current get() = values[index]
        fun visible(): List<String> = (-2..2).mapNotNull { o ->
            val i = index + o
            if (wrap) values[Math.floorMod(i, values.size)] else values.getOrNull(i)
        }
    }

    /** 跑到停为止,返回最后一步和一共滚了几下。 */
    private fun run(w: Wheel, target: String, cap: Int = 80): Pair<WheelSteps.Step, Int> {
        val s = WheelSteps(target, cap)
        var guard = 0
        while (guard++ < 500) {
            when (val step = s.next(w.current, w.visible())) {
                is WheelSteps.Step.Act -> repeat(step.count) { w.step(step.forward) }
                else -> return step to s.actions
            }
        }
        error("did not stop")
    }

    private val minutes = (0..59).map { "%02d".format(it) }

    @Test fun numberPickerReaches40From0TheShortWayRound() {
        val w = Wheel(minutes, 0, wrap = true)
        val (step, actions) = run(w, "40")
        assertEquals(WheelSteps.Step.Done, step)
        assertEquals("40", w.current)
        assertEquals(20, actions)
    }

    @Test fun nonWrappingWheelGoesTheLongWay() {
        val w = Wheel(minutes, 0, wrap = false)
        val (step, actions) = run(w, "40")
        assertEquals(WheelSteps.Step.Done, step)
        assertEquals(40, actions)
    }

    @Test fun alreadyThereDoesNothing() {
        val w = Wheel(minutes, 9, wrap = true)
        assertEquals(WheelSteps.Step.Done to 0, run(w, "9"))
    }

    @Test fun wheelWhoseForwardDecreasesIsCalibrated() {
        val w = Wheel(minutes, 10, wrap = false, forwardIsNext = false)
        val (step, actions) = run(w, "15")
        assertEquals(WheelSteps.Step.Done, step)
        assertEquals("15", w.current)
        assertTrue("$actions", actions <= 15)
    }

    /** 循环的滚轮没有头:滚了值不动是这一下没起作用,报 not_moving(交给拖动),不报到头。 */
    @Test fun stuckWrappingWheelIsNotAtItsEnd() {
        val s = WheelSteps("40")
        val visible = listOf("58", "59", "00", "01", "02")
        assertTrue(s.next("00", visible) is WheelSteps.Step.Act)
        assertEquals(WheelSteps.Step.Stop("not_moving"), s.next("00", visible))
    }

    @Test fun valueBeyondTheEndStops() {
        val hours = (0..23).map { "$it" }
        val w = Wheel(hours, 20, wrap = false)
        val (step, _) = run(w, "30")
        assertEquals(WheelSteps.Step.Stop("at_end"), step)
        assertEquals("23", w.current)
    }

    @Test fun pageSizedStepsThatOvershootStop() {
        val w = Wheel(minutes, 0, wrap = false, perAction = 7)
        val (step, _) = run(w, "40")
        // 一下七格停不到 40(只能停在 7 的倍数):来回越过几次后停,交给拖动
        assertEquals(WheelSteps.Step.Stop("overshoot"), step)
    }

    @Test fun textListScansThenReverses() {
        val cities = listOf("北京", "天津", "上海", "重庆", "广州", "深圳", "杭州", "成都")
        val w = Wheel(cities, 5, wrap = false)
        val (step, _) = run(w, "北京")
        assertEquals(WheelSteps.Step.Done, step)
        assertEquals("北京", w.current)
    }

    @Test fun textMissingFromBothEndsStops() {
        val w = Wheel(listOf("上午", "下午"), 0, wrap = false)
        val (step, _) = run(w, "晚上")
        assertEquals(WheelSteps.Step.Stop("at_end"), step)
    }

    @Test fun capLimitsTheActions() {
        val w = Wheel((0..2000).map { "$it" }, 0, wrap = false)
        val (step, actions) = run(w, "1500", cap = 80)
        assertEquals(WheelSteps.Step.Stop("cap"), step)
        assertEquals(80, actions)
    }

    @Test fun unreadableValueStops() {
        assertEquals(WheelSteps.Step.Stop("unknown_value"), WheelSteps("9").next(null))
    }

    /** 连着滚 5 下只走 1 格的滚轮(后一下顶掉前一下):发现以后一下一下来,不把次数白白用完。 */
    @Test fun aWheelThatSwallowsQuickStepsIsTurnedOneByOne() {
        val w = Wheel(minutes, 0, wrap = true)
        val s = WheelSteps("40")
        var guard = 0
        while (guard++ < 200) {
            when (val step = s.next(w.current, w.visible())) {
                is WheelSteps.Step.Act -> w.step(step.forward)
                else -> { assertEquals(WheelSteps.Step.Done, step); break }
            }
        }
        assertEquals("40", w.current)
        // 第一批 5 下只走了 1 格,之后 19 格各一下
        assertEquals(24, s.actions)
    }

    /** 0.7.3.17 红米真机:0–59 循环的分钟滚轮里找 75,原来滚完再拖,拖了约 8 分钟才放弃。 */
    @Test fun valueMissingFromAWrappingWheelStopsAtOnceWhenTheSeamIsInSight() {
        assertEquals(WheelSteps.Step.Stop("at_end") to 0, run(Wheel(minutes, 0, wrap = true), "75"))
    }

    @Test fun valueMissingFromAWrappingWheelStopsWithinOneLap() {
        // 57 起头一批就跨过了接口,看不出来,要多走一批
        for (start in listOf(3, 15, 30, 57)) {
            val (step, actions) = run(Wheel(minutes, start, wrap = true), "75")
            assertEquals("from $start", WheelSteps.Step.Stop("at_end"), step)
            assertTrue("from $start: $actions", actions <= 65)
        }
    }

    /** 只报得出选中那一格的滚轮:看不见接口,靠数往反方向跳认出转过了一圈。 */
    @Test fun wheelThatShowsOnlyItsSelectedValueStillNoticesTheSeam() {
        for (start in listOf(0, 30, 58)) {
            val w = Wheel(minutes, start, wrap = true)
            val s = WheelSteps("75", cap = 200)
            var step = s.next(w.current, listOf(w.current))
            while (step is WheelSteps.Step.Act) {
                repeat(step.count) { w.step((step as WheelSteps.Step.Act).forward) }
                step = s.next(w.current, listOf(w.current))
            }
            assertEquals("from $start", WheelSteps.Step.Stop("at_end"), step)
            assertTrue("from $start: ${s.actions}", s.actions <= 125)
        }
    }

    /** 转过接口不等于值不在:在范围里的照样转到。 */
    @Test fun crossingTheSeamStillReachesAValueOnTheWheel() {
        for (start in listOf(1, 30, 58)) for (target in listOf("2", "29", "57")) {
            val w = Wheel(minutes, start, wrap = true)
            val s = WheelSteps(target)
            var step = s.next(w.current, listOf(w.current))
            while (step is WheelSteps.Step.Act) {
                repeat(step.count) { w.step((step as WheelSteps.Step.Act).forward) }
                step = s.next(w.current, listOf(w.current))
            }
            assertEquals("$start to $target", WheelSteps.Step.Done, step)
        }
    }

    /** 循环的文字滚轮扫满一圈还没有:停,不绕到次数用完。 */
    @Test fun textMissingFromAWrappingWheelStopsAfterOneLap() {
        val months = listOf("一月", "二月", "三月", "四月", "五月", "六月", "七月", "八月", "九月", "十月", "冬月", "腊月")
        val (step, actions) = run(Wheel(months, 4, wrap = true), "闰月")
        assertEquals(WheelSteps.Step.Stop("at_end"), step)
        assertEquals(12, actions)
    }
}
