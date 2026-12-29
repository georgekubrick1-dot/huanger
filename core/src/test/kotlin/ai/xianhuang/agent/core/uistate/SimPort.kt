package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.tool.FakeScreen

/**
 * 接在假桌面 [SimLauncher] 上的端口:读屏读到它此刻的那一页,横滑翻页,HOME 收起文件夹,活的拖动交给它当手。
 * [onDrag] 在每次拖动结束后跑一下(模拟桌面自己挤开别的图标)。
 */
internal class SimPort(val sim: SimLauncher, private val onDrag: (SimLauncher) -> Unit = {}) : ScreenPort by FakeScreen() {
    private var reads = 0
    var homes = 0
    /** 盖在桌面上的别家悬浮球。 */
    var covers = emptyList<ScreenCover.Cover>()
    var drags = 0
    val taps = ArrayList<Pair<Int, Int>>()

    private fun shown(): ScreenSnapshot = sim.shown().let { s ->
        s.copy(snapshotId = "s${++reads}", covers = covers, elements = ScreenBoxes.of(s).mapIndexed { i, b ->
            UiElement("@e${i + 1}", "TextView", b.name, toPx(b.centerX, s.width), toPx(b.centerY, s.height), listOf(b.left, b.top, b.right, b.bottom), null, clickable = true, editable = false, scrollable = false)
        })
    }
    override suspend fun snapshot() = shown()
    override suspend fun peek() = shown()
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun homeScreen(): ActionResult { homes++; sim.folder = null; return ActionResult.Ok(changed = true) }
    override suspend fun back(): ActionResult { sim.folder = null; return ActionResult.Ok(changed = true) }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += x to y; return ActionResult.Ok(changed = false) }
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
        if (sim.folder == null && x1 != x2) { if (x1 > x2) { if (sim.page < sim.pages.size) sim.page++ } else if (sim.page > 1) sim.page-- }
        return ActionResult.Ok(changed = true)
    }
    override suspend fun liveDrag(script: suspend (DragHand) -> Unit): ActionResult { drags++; script(sim); onDrag(sim); return ActionResult.Ok(changed = true) }
}
