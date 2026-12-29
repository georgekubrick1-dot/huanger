package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.GateReason
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.task.ScreenUse
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** 「后台屏」那一页的排序和文字(不碰界面,也不碰真任务)。 */
class ScreensCopyTest {
    @get:Rule val texts = ChineseTexts()

    private fun row(displayId: Int, key: String = "k$displayId", foreground: String? = null, web: Boolean = false) =
        ScreenRow(key, "c$displayId", "做点什么", displayId, TaskState.Running(0, "打开设置"), foreground, web)

    /** 建了屏的在前(按建屏先后);还没建屏(-1)的排在后面,彼此保持原来的先后。 */
    @Test fun screensAreOrderedWithUnbuiltOnesLast() {
        val rows = listOf(row(-1, "a"), row(15), row(-1, "b"), row(12))
        assertEquals(listOf("k12", "k15", "a", "b"), orderedScreens(rows).map { it.key })
        assertEquals(emptyList<ScreenRow>(), orderedScreens(emptyList()))
    }

    /** 第二行说在用哪个 App,不写屏号、像素、密度这些开发用的东西。 */
    @Test fun placeSaysWhichAppNotDisplayInternals() {
        assertEquals("正在用微信", ScreensCopy.place(row(12, foreground = "微信")))
        assertEquals("正在用浏览器", ScreensCopy.place(row(-1, web = true)))
        assertEquals("还没打开 App", ScreensCopy.place(row(-1)))
        assertEquals("暂时看不到在用哪个 App", ScreensCopy.place(row(12)))
        listOf(row(12, foreground = "微信"), row(12), row(-1)).map(ScreensCopy::place).forEach {
            assertFalse(it, it.contains("12") || it.contains("dpi") || it.contains("×"))
        }
    }

    /** 每种状态都有一句;等着的、要你动手的和真在干活的分得开。 */
    @Test fun everyStateHasALabel() {
        assertEquals("正在执行", ScreensCopy.state(TaskState.Running(1, "点了一下")))
        assertEquals("任务完成", ScreensCopy.state(TaskState.Succeeded("好了")))
        assertEquals("任务没有完成", ScreensCopy.state(TaskState.Failed("出错了", FailKind.Model)))
        assertEquals("任务已停止", ScreensCopy.state(TaskState.Cancelled))
        val needsYou = listOf(
            TaskState.WaitingInput("密码是什么"),
            TaskState.WaitingTakeover("payment", "要你付款"),
            TaskState.Held(GateReason("waiting_user", "在系统的选择框里选一个", needsYou = true)),
        )
        assertEquals(listOf("等你处理", "等你处理", "等你处理"), needsYou.map(ScreensCopy::state))
        // 只是等条件(锁屏、助手没连上)的不算「要你处理」
        assertEquals("等待中", ScreensCopy.state(TaskState.Held(GateReason("locked", "锁屏了"))))
        assertEquals("等待中", ScreensCopy.state(TaskState.Idle))
    }

    private fun queued(key: String) = ScreenRow(key, "c$key", "排着的", -1, TaskState.Held(GateReason.queued("前面还有 1 个任务")))

    /** 额度里:占着屏的一个任务一块,剩下的空着;排队的不算占用,另列。 */
    @Test fun slotsSplitBusyFreeAndQueued() {
        val s = screenSlots(listOf(queued("q"), row(15), row(-1, "a")), max = 3)
        assertEquals(listOf("k15", "a"), s.busy.map { it.key })
        assertEquals(1, s.free)
        assertEquals(listOf("q"), s.queued.map { it.key })
        assertEquals(3, s.total)
        assertEquals("后台屏 3 块 · 2 块占用中", ScreensCopy.quota(s))
        // 没任务:全空;额度刚变小、占着的比额度多:照实列,不出负数
        assertEquals(ScreenSlots(emptyList(), 2, emptyList()), screenSlots(emptyList(), 2))
        val over = screenSlots(listOf(row(1), row(2)), max = 1)
        assertEquals(0, over.free)
        assertEquals(2, over.busy.size)
        assertEquals(1, screenSlots(emptyList(), 0).free)
    }

    /** 不操作手机的任务(问答、读日程)不占屏:不算占用,另列;额度里的空屏照算。 */
    @Test fun offScreenRunsDoNotTakeAScreen() {
        val chat = ScreenRow("chat", "c", "我明天都有什么安排？", -1, TaskState.Running(1, "读日程"), screen = false)
        val s = screenSlots(listOf(row(12), chat), max = 1)
        assertEquals(listOf("k12"), s.busy.map { it.key })
        assertEquals(0, s.free)
        assertEquals(emptyList<ScreenRow>(), s.queued)
        assertEquals(listOf("chat"), s.offScreen.map { it.key })
        assertEquals("后台屏 1 块 · 1 块占用中", ScreensCopy.quota(s))
        assertEquals("正在执行", ScreensCopy.state(chat.state))
    }

    /** 占着的屏第一行:占用中 + 在用哪个 App,不写屏号。 */
    @Test fun busyTitleSaysInUseAndApp() {
        assertEquals("占用中 · 正在用高德地图", ScreensCopy.busyTitle(row(12, foreground = "高德地图")))
        assertFalse(ScreensCopy.busyTitle(row(12)).contains("12"))
    }

    /** 占用记录:「跑了 高德地图 · 14:05–14:12」;不是今天的带上日期,跨天的结束也带日期。 */
    @Test fun usageEntryShowsAppAndClockRange() {
        val zone = ZoneId.of("Asia/Shanghai")
        fun at(d: LocalDate, h: Int, m: Int) = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
        val today = LocalDate.of(2026, 11, 15)
        val now = at(today, 15, 0)
        assertEquals("跑了 高德地图 · 14:05–14:12",
            ScreensCopy.used(ScreenUse("高德地图", "查路线", "c", at(today, 14, 5), at(today, 14, 12)), now, zone))
        val yesterday = today.minusDays(1)
        assertEquals("跑了 微信 · 11 月 14 日 23:50–11 月 15 日 00:10",
            ScreensCopy.used(ScreenUse("微信", "回消息", "c", at(yesterday, 23, 50), at(today, 0, 10)), now, zone))
    }
}
