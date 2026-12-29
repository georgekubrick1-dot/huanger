package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.i18n.ChineseTexts
import org.junit.Rule
import org.junit.Test

/**
 * 长任务卡顿的量化(0.7.0.1「步数多了以后整个 App 很卡」):构造一次 [STEPS] 步的假运行,每步一件实际做过的事、
 * 再跟着 [TOKENS] 次文字增量(模型边写边推的 preview),按聊天页和悬浮胶囊的走法逐次调 [ChatViewModel.reduce],
 * 量每次处理耗时、步骤列表换了几次身份(换了身份吊顶那一块就要重算 [WorkPanel.lines]、整块重组)。
 * 只打印数字给报告用,不按耗时断言(机器负载不稳)。
 */
class LongTaskLagBench {
    @get:Rule val texts = ChineseTexts()

    @Test fun reducePerTokenOnLongRun() {
        repeat(2) { run(print = it == 1) } // 第一遍预热 JIT
    }

    private fun run(print: Boolean) {
        val log = ArrayList<RunEvent.Activity>()
        var ex = Exchange("比价", emptyList(), ExchangeStatus.Working, live = true)
        var stepsChanged = 0
        var calls = 0
        val tokenNs = LongArray(STEPS + 1)
        val actNs = LongArray(STEPS + 1)
        for (step in 1..STEPS) {
            log += if (step % 3 == 0) RunEvent.Activity(step * 1000L, step, "observe", "phone_observe", "com.chat", "completed", title = "会话列表 $step")
            else RunEvent.Activity(step * 1000L, step, "act", "phone_tap", "com.chat", "completed")
            // 和 TaskRun.logView 一样:每来一件事给出一份新的只读视图
            val view: List<RunEvent.Activity> = ArrayList(log)
            var t = System.nanoTime()
            var before = ex.steps
            ex = ChatViewModel.reduce(ex.copy(activities = view), TaskState.Running(step, "", "phone_tap", narration = "第 $step 步我去点一下"))
            actNs[step] = System.nanoTime() - t
            if (ex.steps !== before) stepsChanged++
            calls++
            t = System.nanoTime()
            val sb = StringBuilder()
            repeat(TOKENS) { k ->
                sb.append("字")
                before = ex.steps
                // 悬浮胶囊每次都 before.copy(activities = acts),列表还是同一份
                ex = ChatViewModel.reduce(ex.copy(activities = view), TaskState.Running(step, "", "phone_tap", narration = "第 $step 步我去点一下", preview = sb.toString()))
                if (ex.steps !== before) stepsChanged++
                calls++
            }
            tokenNs[step] = (System.nanoTime() - t) / TOKENS
        }
        if (!print) return
        fun avgUs(a: LongArray, from: Int, to: Int) = (from..to).map { a[it] }.average() / 1000.0
        println("LAG-BENCH steps=$STEPS tokens/step=$TOKENS reduceCalls=$calls stepsListChanged=$stepsChanged")
        for ((a, b) in listOf(1 to 50, 101 to 150, 251 to 300, 451 to 500)) {
            println("LAG-BENCH step $a-$b: perToken=%.1fus perActivity=%.1fus".format(avgUs(tokenNs, a, b), avgUs(actNs, a, b)))
        }
        println("LAG-BENCH totalTokenWork=%.1fms".format((1..STEPS).sumOf { tokenNs[it] * TOKENS } / 1e6))
    }

    companion object {
        const val STEPS = 500
        const val TOKENS = 20
    }
}
