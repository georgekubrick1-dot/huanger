package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 列表类答复交出前核对条目(ADR 0083)。例子是虚构的(书店、文具),结构同真机上错的那几次。 */
class ListAnswerGuardTest {
    private val all = ListAsk(ListAsk.Want.All)
    private fun first(n: Int) = ListAsk(ListAsk.Want.First, n)
    private fun pick(n: Int) = ListAsk(ListAsk.Want.Pick, n)
    private fun items(n: Int, from: Int = 1) = (from until from + n).joinToString("\n") { "$it. **书店$it** — 营业中" }
    private val ok = """{"status":"ok"}"""
    private fun wrong(p: String) = """{"status":"wrong","problem":"$p"}"""

    // ── 数条数 ──

    @Test fun totalThatDisagreesWithTheListedEntriesIsFound() {
        assertEquals("The answer says 9 but lists 8", ListAnswerGuard.countGap(all, "你收藏了 **9 家**店:\n\n${items(8)}"))
        assertNull(ListAnswerGuard.countGap(all, "你收藏了 8 家店:\n\n${items(8)}"))
        // 分成两组、各从 1 编号:加起来算;先写分组小计的,照样拿总数比
        assertNotNull(ListAnswerGuard.countGap(all, "一共 9 家,5 家营业、4 家休息。\n\n${items(5)}\n\n休息的:\n${items(3)}"))
        assertNull(ListAnswerGuard.countGap(all, "一共 8 家,5 家营业、3 家休息。\n\n${items(5)}\n\n休息的:\n${items(3)}"))
        // 接着往下编号的两组是同一串
        assertNull(ListAnswerGuard.countGap(all, "一共 8 家。\n\n${items(5)}\n\n休息的:\n${items(3, from = 6)}"))
        // 表格
        val table = "| 序号 | 店 |\n|---|---|\n| 1 | 甲 |\n| 2 | 乙 |"
        assertNull(ListAnswerGuard.countGap(all, "共 2 家:\n$table"))
        assertNotNull(ListAnswerGuard.countGap(all, "共 3 家:\n$table"))
    }

    @Test fun sayingHowManyAreListedIsNotAMismatch() {
        assertNull(ListAnswerGuard.countGap(all, "一共 40 件,先列前面读到的,下面是 5 件:\n\n${items(5)}"))
        // 后半段没编号的也是条目
        assertNull(ListAnswerGuard.countGap(all, "一共 5 件:\n${items(3)}\n\n已签收:\n- 甲\n- 乙"))
        assertNotNull(ListAnswerGuard.countGap(all, "一共 9 件:\n${items(3)}\n\n已签收:\n- 甲\n- 乙"))
        // 没编号、没写数、价钱和第几名不算总数
        assertNull(ListAnswerGuard.countGap(all, "你收藏了 9 家店,都在营业。"))
        assertNull(ListAnswerGuard.countGap(all, "这些店你都收藏了:\n${items(4)}"))
        assertNull(ListAnswerGuard.countGap(all, "第 3 家最便宜,满 3.5 个月:\n${items(4)}"))
    }

    @Test fun linesIndentedUnderAnEntryAreItsDetails() {
        // s23-ctrip-4-s3r30a2:说 5 条、列了 4 条,每条下面缩进的说明被当成没编号的条目凑够了数
        val trips = (1..4).joinToString("\n\n") { "$it. **12月2${it}日 G326$it** — 甲站 → 乙站\n   - 18:52 出发,23:15 到达;状态:购票成功\n   - 检票口:二楼 10B" }
        assertEquals("The answer says 5 but lists 4", ListAnswerGuard.countGap(all, "有 5 条未来行程:\n\n$trips"))
        assertNull(ListAnswerGuard.countGap(all, "有 4 条未来行程:\n\n$trips"))
    }

    /** s23-ele-15(12-25 f6-s23)原句:写「一共 9 家」,第 9 条是「……」。只有编号没有内容的一条不算一条。 */
    @Test fun anEntryWithoutWordsIsNotAnEntry() {
        val shops = listOf("NOWWA挪瓦咖啡(东西湖客厅店)", "老乡鸡(武汉盘龙城名流商业广场店)", "小二贵州羊肉粉(奥莱店)", "金禧岭南潮粤菜(奥莱店) — 显示“本店已下架”",
            "咏發顺德海鲜大排档(长泰广场店)", "superman-美式BBQ-低温慢烤(张江店) — 显示“本店已下架”", "诸暨次坞打面(软件园店) — 显示“本店已下架”", "郭八两海南鸡饭店(张江店)")
        fun answer(total: Int, last: String?) = "滑到“到底了”，一共 $total 家：\n\n" + (shops + listOfNotNull(last)).withIndex().joinToString("\n") { (i, s) -> "${i + 1}. $s" }
        val all = ListAsk(ListAsk.Want.All)
        assertEquals(Feedback.format("list_total_off", "said" to 9, "listed" to 8), ListAnswerGuard.countGap(all, answer(9, "……")))
        assertEquals(Feedback.format("list_total_off", "said" to 9, "listed" to 8), ListAnswerGuard.countGap(all, answer(9, "**...**")))
        assertNull(ListAnswerGuard.countGap(all, answer(8, null)))
        assertNull(ListAnswerGuard.countGap(all, answer(8, "……")))
        assertNull(ListAnswerGuard.countGap(all, answer(9, "7-11 便利店")))
        // 中间省略的,编号照样往下接
        assertEquals(listOf(3), ListAnswerGuard.numbered("1. 甲店\n2. 乙店\n3. ……\n4. 丁店")?.first)
        // 表格里没写内容的一行也一样
        assertEquals(Feedback.format("list_total_off", "said" to 3, "listed" to 2),
            ListAnswerGuard.countGap(all, "一共 3 家：\n\n| 店 | 评分 |\n|---|---|\n| 甲店 | 4.8 |\n| 乙店 | 4.6 |\n| …… | …… |"))
    }

    @Test fun rowsOfAnUnnumberedTableAreCounted() {
        fun table(vararg rows: String) = "| 车次 | 出发 | 二等座 |\n|---|---|---|\n" + rows.joinToString("\n") { "| $it | 08:00 | ¥300 |" }
        // s23-ctrip-2-s3r30a1:写 16 班、表里 12 行
        assertEquals("The answer says 4 but lists 3", ListAnswerGuard.countGap(all, "上午共查到 4 班:\n\n${table("G1", "G2", "G3")}"))
        assertNull(ListAnswerGuard.countGap(all, "上午共查到 3 班:\n\n${table("G1", "G2", "G3")}"))
        // 同一车次到两个站各占一行,按车次数也对
        assertNull(ListAnswerGuard.countGap(all, "一共 2 个车次:\n\n${table("G1", "G1", "G2")}"))
        // 一样一列的对比表;「一个」说的不是条数
        assertNull(ListAnswerGuard.countGap(all, "收藏了 2 款:\n\n| 项目 | 甲 | 乙 |\n|---|---|---|\n| 价格 | 1 | 2 |\n| 重量 | 3 | 4 |\n| 颜色 | 红 | 蓝 |"))
        assertNull(ListAnswerGuard.countGap(all, "只查了一个页面:\n\n${table("G1", "G2", "G3")}"))
        assertEquals("3 wanted, 2 listed", ListAnswerGuard.countGap(pick(3), "挑好了:\n\n${table("G1", "G2")}"))
        // 没编号的「-」不数
        assertNull(ListAnswerGuard.countGap(all, "共 5 张券,都是同一款:\n- 类型:升房券\n- 有效期:2 月 24 日"))
    }

    @Test fun oneEntryListedTwiceIsFound() {
        val twice = "你一共关注了 5 家店:\n\n**营业的**\n1. 书店甲（东街店）\n2. 书店乙\n3. 书店丙·旧书（西街店）\n\n**下架的**\n4. 书店丁\n5. 书店丙 旧书（西街店）"
        assertEquals("Entries 3 and 5 match", ListAnswerGuard.repeated(all, twice))
        // 一条有说明、一条只有名字
        assertNotNull(ListAnswerGuard.repeated(all, "共 3 家:\n1. 书店甲 — 营业中\n2. 书店乙\n3. 书店甲"))
        // 同名但说明不同的是两条:同款两件、同名的两张券
        assertNull(ListAnswerGuard.repeated(all, "共 2 张:\n1. **回归券**：8.0 折\n2. **回归券**：15 元"))
        // 总数没把它多算,或没写总数:后面那串是复述
        assertNull(ListAnswerGuard.repeated(all, "共 2 家:\n1. 书店甲\n2. 书店乙\n\n能下单的:\n1. 书店甲"))
        assertNull(ListAnswerGuard.repeated(all, "关注的店:\n1. 书店甲\n2. 书店甲"))
        // 只管要全部的;不重复的不受影响
        assertNull(ListAnswerGuard.repeated(pick(2), "共 2 家:\n1. 书店甲\n2. 书店甲"))
        assertNull(ListAnswerGuard.repeated(all, "共 8 家:\n${items(8)}"))
        assertNotNull(ListAnswerGuard({}, { 0L }).check(all, twice))
    }

    @Test fun askedNumberIsCompared() {
        assertEquals("3 wanted, 4 listed", ListAnswerGuard.countGap(pick(3), "挑了三本:\n${items(4)}"))
        assertNull(ListAnswerGuard.countGap(pick(3), "挑了三本:\n${items(3)}"))
        // 不够数、答复自己说清了
        assertNull(ListAnswerGuard.countGap(pick(3), "在卖的只有 2 本:\n${items(2)}"))
        // 要前三名:附带列了后面几名不算错,说了「三本」却列四本才算
        assertNull(ListAnswerGuard.countGap(first(3), "热搜榜前三名和后面几条:\n${items(8)}"))
        assertNotNull(ListAnswerGuard.countGap(first(3), "最便宜的三本:\n${items(4)}"))
        // 并列第二
        assertNull(ListAnswerGuard.countGap(first(3), "最早的三班:\n1. 甲\n2. 乙\n2. 丙"))
        assertNotNull(ListAnswerGuard.countGap(first(10), "最近的演出:\n${items(9)}"))
        // 两个平台各列前三;「共 7 班,最早三班」的 7 不是要的个数
        assertNull(ListAnswerGuard.countGap(first(3), "甲店:\n${items(3)}\n乙店:\n${items(3)}"))
        assertNull(ListAnswerGuard.countGap(first(3), "共 7 个班次,最早三班:\n${items(3)}"))
    }

    // ── 关卡 ──

    @Test fun mismatchBouncesOnceThenPasses() {
        val events = mutableListOf<RunEvent>()
        val g = ListAnswerGuard({ events += it }, { 0L })
        val bad = "你收藏了 9 家店:\n${items(8)}"
        val n = g.check(all, bad)!!
        assertTrue(n.text, "says 9 but lists 8" in n.text && "still open" in n.text)
        // 只退回一次:还是没改也照常交出
        assertNull(g.check(all, bad))
        assertEquals(listOf("all: The answer says 9 but lists 8"), events.filterIsInstance<RunEvent.State>().map { it.detail })
        // 数得上的放行,记一笔
        val fine = ListAnswerGuard({ events += it }, { 0L })
        assertNull(fine.check(pick(2), items(2)))
        assertFalse(fine.bounced)
        assertEquals(ListAnswerGuard.CHECKED_STATE, events.filterIsInstance<RunEvent.State>().last().name)
    }

    /** 「有没有订单」没归成列表,答复自己又写总数又列条目:照样数(大麦的订单,屏上 7 单答成 8、9)。 */
    @Test fun totalTheAnswerStatesItselfIsCounted() {
        val rows = (1..7).joinToString("\n") { "| 演出$it | 交易完成 | ¥${it}80 |" }
        val head = "| 演出 | 状态 | 金额 |\n|---|---|---|\n"
        assertEquals("The answer says 8 but lists 7", ListAnswerGuard.totalGap("有,「我的订单」里一共能看到 8 笔演出订单:\n\n$head$rows"))
        assertEquals("The answer says 9 but lists 7", ListAnswerGuard.totalGap("有,订单里能看到 9 单,都翻到底了:\n\n${items(7)}"))
        assertNull(ListAnswerGuard.totalGap("有,一共 7 笔:\n\n$head$rows"))
        assertNull(ListAnswerGuard.totalGap("有,一共 30 单,最近 7 单是:\n\n${items(7)}"))
        // 摘了几条,不到总数一半
        assertNull(ListAnswerGuard.totalGap("共 22 班在计划中,最早的几班:\n\n$head$rows"))
        // 没写总数、没列条目:不数
        assertNull(ListAnswerGuard.totalGap("最近的 9 家里先看这些:\n${items(7)}"))
        assertNull(ListAnswerGuard.totalGap("有,一共 8 笔。"))
        val g = ListAnswerGuard({}, { 0L })
        assertNotNull(g.check(null, "一共 8 笔:\n${items(7)}"))
        assertNull(g.check(null, "一共 8 笔:\n${items(7)}"))
    }

    /** 清单写在过程话里、答复只说「上面表格」:用户看不到,退回一次。 */
    @Test fun answerThatPointsAtAnEarlierListIsSentBack() {
        val answer = "一共 8 家,上面表格里列了每一家。"
        val g = ListAnswerGuard({}, { 0L })
        val n = g.check(all, answer, sequenceOf("继续往下滚。", items(8)))!!
        assertTrue(n.text, "lists no entries" in n.text && "saw neither" in n.text)
        assertNull("只退回一次", g.check(all, answer, sequenceOf(items(8))))
        // 末尾几条「-」是说明,不是清单;真用「-」列全了的不退
        assertTrue(ListAnswerGuard.missing(all, "上面表格里列了每一家。\n- 有两家在郊区\n- 周一休息", sequenceOf(items(8))))
        assertFalse(ListAnswerGuard.missing(all, (1..8).joinToString("\n") { "- 书店$it" }, sequenceOf(items(8))))
        // 数目对不上退回之后又只回一句更正,也算没交出清单
        val h = ListAnswerGuard({}, { 0L })
        assertNotNull(h.check(all, "一共 9 家:\n${items(8)}"))
        assertNotNull(h.check(all, "更正:是 8 家。", sequenceOf("一共 9 家:\n${items(8)}")))
        // 从没列过(一条都没有)、没要全部的,不退
        assertNull(ListAnswerGuard({}, { 0L }).check(all, "一家都没收藏。", sequenceOf("打开收藏页看看。")))
        assertNull(ListAnswerGuard({}, { 0L }).check(null, answer, sequenceOf(items(8))))
    }

    // ── 目标说明 ──

    @Test fun specCarriesTheKindOfList() {
        fun list(json: String) = TaskSpec.parse("""{"intent":"read","goal":"看收藏"$json}""")!!.list
        assertEquals(all, list(""","list":"all""""))
        assertEquals(first(3), list(""","list":"first 3""""))
        assertEquals(pick(3), list(""","list":"Pick 3""""))
        // 不是列表、写错、要几个却没说几个:都不核对
        for (j in listOf("", ""","list":null""", ""","list":"no"""", ""","list":"some"""", ""","list":"pick"""", ""","list":"first N"""", ""","list":"first 1""""))
            assertNull(j, list(j))
        // 要几个只认用户说过的数
        assertEquals(first(3), first(3).checked("最早的三班"))
        assertEquals(first(12), first(12).checked("前 12 名"))
        assertEquals(all, first(3).checked("附近最近的停车场是哪几个"))
        val spec = TaskSpec(IntentGate.Intent.Read, "看收藏", list = first(3))
        assertEquals(first(3), TaskSpec.parse(spec.toJson().toString())!!.list)
        assertTrue("\"list\"" in Prompts.role("task_spec"))
    }

    @Test fun addedWordsKeepTheListUnlessTheyChangeIt() = runTest {
        val judge = FakeModel(answerReply("""{"intent":"read","goal":"看收藏"}"""), answerReply("""{"intent":"read","goal":"看收藏","list":"first 5"}"""))
        val w = TaskSpecWriter(judge)
        val now = "Local time: 2026-12-23 10:00 Wednesday"
        val spec = TaskSpec(IntentGate.Intent.Read, "看收藏", list = first(3))
        assertEquals(first(3), w.update(spec, "快一点", now)!!.list)
        assertEquals(first(5), w.update(spec, "要五个", now)!!.list)
    }

    // ── 接进主循环 ──

    private var seq = 0
    private fun look() = ModelReply(listOf(Part.ToolCall("l${++seq}", "phone_observe", "{}")), StopReason.ToolUse, null)
    private fun loop(main: FakeModel, judge: FakeModel, spec: String, events: MutableList<RunEvent> = mutableListOf()) =
        AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = FakeModel(answerReply(spec)), goalJudge = judge, reviewFinalAnswer = false,
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
    private fun names(events: List<RunEvent>) = events.filterIsInstance<RunEvent.State>().map { it.name }

    @Test fun listAnswerIsSentBackOnceThenDelivered() = runTest {
        val events = mutableListOf<RunEvent>()
        val fixed = "你收藏了 8 家店:\n${items(8)}"
        val main = FakeModel(look(), answerReply("你收藏了 9 家店:\n${items(8)}"), look(), answerReply(fixed))
        val judge = FakeModel()
        val end = loop(main, judge, """{"intent":"read","goal":"看收藏了哪些店","list":"all"}""", events).run("打开 X 查一下我收藏了哪些店")
        assertEquals(fixed, (end as TaskState.Succeeded).answer)
        val told = main.requests[2].flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(told, "says 9 but lists 8" in told)
        assertEquals(1, names(events).count { it == ListAnswerGuard.OFF_STATE })
        assertEquals(0, judge.requests.size)
    }

    @Test fun otherTasksAreNotChecked() = runTest {
        // 只读、目标说明没归成列表、答复也没自己写总数:不核对,不多一次模型调用
        val events = mutableListOf<RunEvent>()
        val judge = FakeModel()
        val main = FakeModel(look(), answerReply("最近的 9 家里先看这些:\n${items(8)}"))
        val end = loop(main, judge, """{"intent":"read","goal":"看营业时间"}""", events).run("打开 X 查一下书店几点关门")
        assertTrue(end is TaskState.Succeeded)
        assertEquals(2, main.requests.size)
        assertEquals(0, judge.requests.size)
        // 要动手办事的归办成核对管,这里不再核对一次
        val act = mutableListOf<RunEvent>()
        val actJudge = FakeModel(answerReply("""{"status":"achieved"}"""))
        loop(FakeModel(look(), answerReply("加好了 9 件:\n${items(8)}")), actJudge, """{"intent":"act","goal":"加购物车","list":"all"}""", act).run("在淘宝买齐这套文具,办完为止")
        assertEquals(1, actJudge.requests.size)
        assertTrue(names(events + act).none { it == ListAnswerGuard.OFF_STATE || it == ListAnswerGuard.CHECKED_STATE })
    }
}
