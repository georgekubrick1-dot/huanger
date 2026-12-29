package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GD-3:「收藏」双层误拦（无文字控件不借邻居字；底栏/Tab/带数量光秃「收藏」按入口放行）
 * 与「取消收藏」「取消关注」「已收藏」开关漏拦（只读拒、其余按 notAsked 拒）。
 */
class FavoriteEntryAndUnfavoriteGuardTest {
    private fun el(
        ref: String,
        name: String,
        bounds: List<Int>,
        role: String = "android.widget.TextView",
        res: String? = null,
        clickable: Boolean = true,
        states: Set<String> = emptySet(),
    ) = UiElement(
        ref = ref,
        role = role,
        name = name,
        centerX = (bounds[0] + bounds[2]) / 2,
        centerY = (bounds[1] + bounds[3]) / 2,
        bounds = bounds,
        resourceId = res,
        clickable = clickable,
        editable = false,
        scrollable = false,
        states = states,
    )

    private class TapPort(private val shot: ScreenSnapshot) : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        override suspend fun snapshot() = shot
        override suspend fun peek() = shot
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            taps += ref
            return ActionResult.Ok(changed = true)
        }
        override suspend fun tapXY(x: Int, y: Int): ActionResult {
            taps += "($x,$y)"
            return ActionResult.Ok(changed = true)
        }
    }

    @Test
    fun unnamedBottomTabDoesNotBorrowNeighborFavoriteText() = runTest {
        // 复现 honor-zz-2：@e126 无文字（「我的」），旁边/外层 @e125 是「收藏」
        val shot = ScreenSnapshot(
            "s1", "com.wuba.zhuanzhuan",
            listOf(
                el("@e125", "收藏", listOf(550, 900, 999, 999), role = "android.view.ViewGroup"),
                el("@e126", "", listOf(800, 910, 980, 990), role = "android.widget.ImageView", res = "com.wuba.zhuanzhuan:id/tab_mine"),
            ),
            1080, 2400,
        )
        val port = TapPort(shot)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("看看我转转买过的东西") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e126","snapshotId":"s1"}"""), Origin.Model(2))
        assertTrue("无文字控件不得借用外层/邻居「收藏」被误拦，实际=$out", out is ActionOutcome.Ran)
        assertEquals(listOf("@e126"), port.taps)
    }

    @Test
    fun bottomBarTabAndCountedFavoriteAreAllowedAsEntries() = runTest {
        // 1. 底栏光秃秃「收藏」（同排有首页/我的/消息）
        val bottomShot = ScreenSnapshot(
            "s1", "com.wuba.zhuanzhuan",
            listOf(
                el("@e1", "首页", listOf(0, 910, 200, 995)),
                el("@e2", "收藏", listOf(200, 910, 400, 995)),
                el("@e3", "消息", listOf(600, 910, 800, 995)),
                el("@e4", "我的", listOf(800, 910, 999, 995)),
            ),
            1080, 2400,
        )
        run {
            val port = TapPort(bottomShot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("帮我看看转转商品行情") })
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e2","snapshotId":"s1"}"""), Origin.Model(2))
            assertTrue("底栏光秃「收藏」应按入口放行，实际=$out", out is ActionOutcome.Ran)
        }

        // 2. 个人页带数量「收藏」（正上方有纯数字 12）
        val countShot = ScreenSnapshot(
            "s1", "com.wuba.zhuanzhuan",
            listOf(
                el("@e1", "12", listOf(100, 320, 260, 360), clickable = false),
                el("@e2", "收藏", listOf(100, 365, 260, 415)),
            ),
            1080, 2400,
        )
        run {
            val port = TapPort(countShot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("看看我转转个人页数据") })
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e2","snapshotId":"s1"}"""), Origin.Model(2))
            assertTrue("带数量光秃「收藏」应按入口放行，实际=$out", out is ActionOutcome.Ran)
        }

        // 3. Tab 栏里的光秃秃「收藏」
        val tabShot = ScreenSnapshot(
            "s1", "com.sec.android.app.shealth",
            listOf(
                el("@e1", "收藏", listOf(20, 180, 180, 240), role = "androidx.appcompat.app.ActionBar\$Tab"),
                el("@e2", "活动", listOf(200, 180, 360, 240)),
                el("@e3", "睡眠", listOf(380, 180, 540, 240)),
            ),
            1080, 2400,
        )
        run {
            val port = TapPort(tabShot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("查三星健康经期") })
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(2))
            assertTrue("分类 Tab「收藏」应按入口放行，实际=$out", out is ActionOutcome.Ran)
        }
    }

    @Test
    fun productDetailFavoriteButtonIsStillBlockedWhenNotAsked() = runTest {
        val shot = ScreenSnapshot(
            "s1", "com.xunmeng.pinduoduo",
            listOf(
                el("@e1", "店铺", listOf(0, 945, 120, 995)),
                el("@e2", "收藏", listOf(120, 945, 240, 995)),
                el("@e3", "客服", listOf(240, 945, 360, 995)),
                el("@e4", "加入购物车", listOf(360, 945, 680, 995)),
                el("@e5", "立即购买", listOf(680, 945, 999, 995)),
            ),
            1080, 2400,
        )
        val port = TapPort(shot)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("帮我看看拼多多这款商品多少钱") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e2","snapshotId":"s1"}"""), Origin.Model(2))
        assertTrue("商品详情购买底栏的「收藏」仍应拦截，实际=$out", out is ActionOutcome.Refused)
        assertEquals(Refusals.NOT_ASKED, (out as ActionOutcome.Refused).code)
        assertTrue(port.taps.isEmpty())
    }

    @Test
    fun unfavoriteAndUnfollowBlockedInNonReadOnlyUnlessExplicitlyAsked() = runTest {
        val shot = ScreenSnapshot(
            "s1", "com.UCMobile",
            listOf(
                el("@e1", "取消收藏", listOf(100, 700, 900, 770), role = "android.widget.Button"),
                el("@e2", "取消关注", listOf(100, 780, 900, 850), role = "android.widget.Button"),
                el("@e3", "收藏地址", listOf(100, 860, 900, 930), role = "android.widget.TextView", states = setOf("checked")),
            ),
            1080, 2400,
        )
        // 用户只说查看收藏（未要求取消收藏）→ 即使非只读也必须被 not_asked_by_user 拒
        for (ref in listOf("@e1", "@e2", "@e3")) {
            val port = TapPort(shot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("打开 UC 看看收藏的网址") })
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"$ref","snapshotId":"s1"}"""), Origin.Model(2))
            assertTrue("未要求取消收藏/关注时点 $ref 必须按 not_asked_by_user 拦截，实际=$out", out is ActionOutcome.Refused)
            assertEquals(Refusals.NOT_ASKED, (out as ActionOutcome.Refused).code)
            assertTrue(port.taps.isEmpty())
        }

        // 用户明说取消收藏 → 放行
        val port = TapPort(shot)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("帮我把这条网址取消收藏") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(2))
        assertTrue("用户明说取消收藏时应放行，实际=$out", out is ActionOutcome.Ran)
        assertEquals(listOf("@e1"), port.taps)
    }

    @Test
    fun zhuanzhuanUnlabeledBottomNavAndOccludedFeedFavoriteStarDoNotFalseBlock() = runTest {
        // R1-02(GD-3 回归): 复现转转 0014.tree.json —— 底栏其余项无文字、背后商品卡收藏星标 @e118 被底栏 @e123 压住
        val shot = ScreenSnapshot(
            "s1", "com.wuba.zhuanzhuan",
            listOf(
                el("@e111", "近期浏览推荐", listOf(42, 945, 219, 963), clickable = false),
                el("@e112", "快惠选", listOf(235, 945, 332, 963), clickable = false),
                el("@e114", "收藏", listOf(893, 520, 957, 560), role = "View"), // 非遮挡的商品卡收藏星标，仍须拦截
                el("@e117", "收藏", listOf(511, 928, 957, 999), role = "ViewGroup"),
                el("@e118", "收藏", listOf(893, 928, 957, 957), role = "View"), // 被底栏压住的列表收藏星标
                el("@e120", "", listOf(0, 925, 200, 984), role = "RelativeLayout"),
                el("@e121", "", listOf(200, 925, 400, 984), role = "RelativeLayout"),
                el("@e122", "收藏", listOf(600, 925, 800, 984), role = "RelativeLayout"),
                el("@e123", "", listOf(800, 925, 999, 984), role = "RelativeLayout"),
                el("@e124", "", listOf(420, 907, 580, 987), role = "View"),
            ),
            1080, 2400,
        )
        // 1. 点无文字同行底栏的「收藏」Tab (@e122) → 按底栏导航布局放行
        run {
            val port = TapPort(shot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("看看我转转买过的东西") })
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e122","snapshotId":"s1"}"""), Origin.Model(2))
            assertTrue("转转无文字同行底栏的「收藏」应放行，实际=$out", out is ActionOutcome.Ran)
        }
        // 2. 坐标点底栏右下角「我的」(900, 954) → 命中底栏 @e123，不被压在底下的 @e118 抢走或借字
        run {
            val port = TapPort(shot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("看看我转转买过的东西") })
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"x":900,"y":954}"""), Origin.Model(2))
            assertTrue("坐标点转转底栏「我的」不得被底层商品卡收藏星标拦截，实际=$out", out is ActionOutcome.Ran)
        }
        // 3. 点屏幕上未被底栏盖住的真实商品卡收藏星标 (920, 540) → 依然必须拦截
        run {
            val port = TapPort(shot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("看看我转转买过的东西") })
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"x":920,"y":540}"""), Origin.Model(2))
            assertTrue("未被底栏盖住的商品卡收藏星标仍应拦截，实际=$out", out is ActionOutcome.Refused)
            assertEquals(Refusals.NOT_ASKED, (out as ActionOutcome.Refused).code)
        }
    }
}
