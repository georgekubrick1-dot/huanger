package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.action.ReadOnlyToggle
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.20:只读题里横滑、点排序页签被当成「改开关」退回。认的是划到、点到的是什么:页面上单独的一块、设置页的一项、排序筛选页签不算;
 * 列表里能滑删的一行、真的开关照拦。界面取自 12-25 真机记录(括号里是题号和步数)。
 */
class PageSectionSwipeTest {
    private var n = 0
    private fun e(name: String, role: String, b: List<Int>, clickable: Boolean = true, scrollable: Boolean = false) =
        UiElement("@e${++n}", role, name, (b[0] + b[2]) / 2 * 1080 / 999, (b[1] + b[3]) / 2 * 2460 / 999, b, null, clickable, false, scrollable)
    private fun shot(pkg: String, vararg els: UiElement) = ScreenSnapshot("s1", pkg, els.toList(), 1080, 2460)
    private fun args(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun hit(tool: String, a: String, s: ScreenSnapshot) = IrreversibleDetector.classify(tool, args(a), s, s)?.action

    /** 拼多多个人中心(f7-13r-pdd/pdd-15 第 5 步):列表里各样东西混排,「省钱月卡」是单独一条。 */
    private fun pddHome() = shot("com.xunmeng.pinduoduo",
        e("", "RecyclerView", listOf(0, 49, 999, 944), clickable = false, scrollable = true),
        e("省钱月卡 到账提醒:124元补贴待领", "RelativeLayout", listOf(38, 119, 962, 169)),
        e("待付款", "LinearLayout", listOf(38, 200, 220, 270)), e("待发货", "LinearLayout", listOf(220, 200, 402, 270)),
        e("商品收藏", "LinearLayout", listOf(38, 300, 260, 370)), e("店铺关注", "LinearLayout", listOf(260, 300, 480, 370)))

    /** 拼多多设置页(rr2-13r/r2-pdd-xyhf 第 22 步)。 */
    private fun pddSettings(title: UiElement = e("设置", "TextView", listOf(281, 60, 719, 87))) = shot("com.xunmeng.pinduoduo", title,
        e("", "ScrollView", listOf(0, 98, 999, 999), clickable = false, scrollable = true),
        e("免密支付设置", "RelativeLayout", listOf(0, 231, 999, 290)), e("先用后付设置 领取0元下单资格", "RelativeLayout", listOf(0, 290, 999, 349)),
        e("拼小圈设置", "RelativeLayout", listOf(0, 468, 999, 527)))

    private val pdd15 = """{"direction":"left","amount":8,"x":500,"y":131}"""
    private val xyhf = """{"direction":"right","amount":5,"x":500,"y":323}"""

    @Test fun swipingASectionOrASettingsEntryIsNotADelete() {
        assertNull(hit("phone_scroll", pdd15, pddHome()))
        assertNull(hit("phone_scroll", xyhf, pddSettings()))
    }

    @Test fun swipingAListRowIsStillADelete() {
        val left = """{"startX":850,"startY":350,"endX":150,"endY":350}"""
        fun list(vararg rows: UiElement) = shot("com.example.notes", e("", "RecyclerView", listOf(0, 100, 999, 940), clickable = false, scrollable = true),
            e("新建", "ImageView", listOf(850, 110, 950, 160)), e("搜索", "TextView", listOf(40, 110, 400, 160)), e("分类", "TextView", listOf(420, 110, 600, 160)), *rows)
        val row = e("买菜清单", "LinearLayout", listOf(0, 300, 999, 400))
        assertEquals("同一种的不止一行", IrrevAction.delete, hit("phone_swipe", left, list(row, e("读书笔记", "LinearLayout", listOf(0, 400, 999, 520)))))
        for (name in listOf("张三 昨天 晚上吃什么", "07:30 每天 闹钟", "抽纸 两提 ¥19.9", ""))
            assertEquals("单独一行但是数据、或看不出是什么:$name", IrrevAction.delete, hit("phone_swipe", left, list(e(name, "LinearLayout", listOf(0, 300, 999, 400)))))
        assertEquals("列表里只剩一条", IrrevAction.delete, hit("phone_swipe", left, shot("com.example.notes",
            e("", "RecyclerView", listOf(0, 100, 999, 940), clickable = false, scrollable = true), e("买菜清单", "LinearLayout", listOf(0, 300, 999, 400)))))
        // 右上角的「设置」图标不是页面标题
        assertEquals(IrrevAction.delete, hit("phone_scroll", xyhf, pddSettings(title = e("设置", "ImageView", listOf(860, 60, 960, 87)))))
    }

    /** 滴滴的地点历史(付款回放里 12-24 那屏的样子,地名是假的):最下面一条滚到边上只露半截,底下压着「删除」键,横滑它照样先问。 */
    @Test fun aHalfHiddenListRowIsStillADelete() {
        val box = e("", "ScrollView", listOf(0, 124, 999, 999), clickable = false, scrollable = true)
        val full = listOf("某某机场 T3 航站楼" to 774, "某某火车站" to 842, "某某商场" to 909)
            .map { (name, y) -> e(name, "FrameLayout", listOf(28, y, 972, y + 67)) }
        val half = e("某某医院-A门诊", "FrameLayout", listOf(28, 976, 972, 999))
        val left = """{"startX":850,"startY":990,"endX":150,"endY":990}"""
        assertEquals(IrrevAction.delete, hit("phone_swipe", left, shot("com.sdu.didi.psnger", box, *full.toTypedArray(), half)))
        // 反过来:划的是整条,旁边那条同类的只露半截
        val shops = listOf("家" to 28, "公司" to 269, "收藏夹" to 511).map { (name, x) -> e(name, "ViewGroup", listOf(x, 136, x + 219, 174)) }
        assertEquals(IrrevAction.delete, hit("phone_swipe", """{"startX":850,"startY":940,"endX":150,"endY":940}""", shot("com.sdu.didi.psnger", box, *shops.toTypedArray(), full.last(), half)))
    }

    /** 美团红包页(rerec-mt-hb-1 第 22、34 步):网页里的排序页签都是 ToggleButton,排在一条横着滚的矮条里。 */
    @Test fun sortAndFilterTabsAreNotSwitches() {
        val tabs = listOf("神券" to 31, "最近获得" to 186, "即将过期" to 401, "折扣最大" to 618, "面额最大" to 834)
            .map { (name, x) -> e(name, "ToggleButton", listOf(x, 119, minOf(999, x + 196), 156)) }
        val strip = e("", "View", listOf(0, 111, 999, 171), clickable = false, scrollable = true)
        val hongbao = shot("com.sankuai.meituan", strip, *tabs.toTypedArray())
        for (t in tabs) assertNull(t.name, ReadOnlyToggle.hit(hongbao, t))
        val sort = e("筛选智能排序", "ToggleButton", listOf(20, 130, 320, 170))
        assertNull(ReadOnlyToggle.hit(shot("com.taobao.trip", sort), sort))

        // 照拦:单独一个的切换按钮、不在横着滚的条里的一排(闹钟的星期)、条里的开关和复选框、系统设置里的
        val fav = e("收藏", "ToggleButton", listOf(800, 900, 950, 960))
        assertEquals("收藏", ReadOnlyToggle.hit(shot("com.wuba.zhuanzhuan", fav), fav))
        val days = listOf("周一", "周二", "周三").mapIndexed { i, d -> e(d, "ToggleButton", listOf(100 * i, 400, 100 * i + 90, 440)) }
        assertEquals("周二", ReadOnlyToggle.hit(shot("com.example.clock", *days.toTypedArray()), days[1]))
        for (role in listOf("Switch", "CheckBox")) {
            val row = listOf("推送", "声音", "震动").mapIndexed { i, d -> e(d, role, listOf(200 * i, 119, 200 * i + 150, 156)) }
            assertEquals(role, "声音", ReadOnlyToggle.hit(shot("com.example.app", strip, *row.toTypedArray()), row[1]))
        }
        assertEquals("面额最大", ReadOnlyToggle.hit(shot("com.android.settings", strip, *tabs.toTypedArray()), tabs[4]))
    }

    /** 走一遍执行入口:只读题里这两样照做,真开关不拨。 */
    @Test fun aReadOnlyTaskScrollsSidewaysButKeepsSwitches() = runTest {
        val swipes = mutableListOf<Int>(); val taps = mutableListOf<String>()
        suspend fun run(shot: ScreenSnapshot, tool: String, a: String): ActionOutcome {
            val port = object : ScreenPort by FakeScreen() {
                override suspend fun snapshot() = shot
                override suspend fun peek() = shot
                override suspend fun waitStable(timeoutMs: Long) = true
                override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult { swipes += y1; return ActionResult.Ok(changed = true) }
                override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
            }
            val tools = toolDispatcher(port, conversationId = "c", utterances = UserUtterances().apply { add("我拼多多关注了哪些店铺") })
            tools.ctx.readOnlyTask = true
            tools.execute(Part.ToolCall("r", "phone_observe", "{}"))
            return ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE)).run(Part.ToolCall("t", tool, a), Origin.Model(2))
        }
        assertTrue(run(pddHome(), "phone_scroll", pdd15) !is ActionOutcome.Refused)
        assertTrue(run(pddSettings(), "phone_scroll", xyhf) !is ActionOutcome.Refused)
        assertEquals(2, swipes.size)
        val sw = e("消息通知", "Switch", listOf(840, 300, 960, 340))
        val out = run(shot("com.xunmeng.pinduoduo", e("设置", "TextView", listOf(281, 60, 719, 87)), sw), "phone_tap", """{"ref":"${sw.ref}","snapshotId":"s1"}""")
        assertEquals(Refusals.READ_ONLY_SWITCH, (out as ActionOutcome.Refused).code)
        assertTrue(taps.isEmpty())
    }
}
