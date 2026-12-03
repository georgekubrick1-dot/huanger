package ai.xianhuang.agent.core.assist

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.replay.Events
import ai.xianhuang.agent.core.replay.PagedScreen
import ai.xianhuang.agent.core.replay.ui
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 交接-主迭代-0723 §7 第 1、2 条:重名控件、位置描述当控件名、搜索框占位词、页面特征里的数字。 */
class RouteFollowerTargetTest {
    private fun snap(vararg e: UiElement) = ScreenSnapshot("s", "p", e.toList(), 1000, 1000)
    private fun hint(ref: String, name: String, b: List<Int>, editable: Boolean = false) =
        UiElement(ref, if (editable) "EditText" else "TextView", name, 0, 0, b, null, clickable = true, editable = editable, scrollable = false, hint = true)

    private fun follower(s: PagedScreen): RouteFollower {
        val sink = Events()
        val d = toolDispatcher(s).also { it.captureTargets = true }
        return RouteFollower(d, ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink)), pause = {})
    }

    @Test fun oldJsonWithoutPreciseFieldsStillParses() {
        val old = """{"id":"r","template":"t","packageName":"p","steps":[{"action":"tap","target":"搜索"}]}"""
        val r = AssistRoutes.parse(old)
        val s = r.steps.single()
        assertEquals("搜索", s.target)
        assertNull(s.name); assertNull(s.index); assertNull(s.near); assertTrue(!s.searchBox)
        val withNew = AssistRoutes.parse("""{"id":"r","template":"t","packageName":"p","steps":[{"action":"tap","target":"顶部周","name":"周","index":1,"near":"日","bounds":[1,2,3,4],"unknownField":7}]}""")
        assertEquals(1, withNew.steps.single().index)
        assertEquals(withNew, AssistRoutes.parse(AssistRoutes.encode(withNew)))
    }

    @Test fun sameNameControlsAreDisambiguatedByIndexNearAndBounds() {
        val a = ui("@ea", "TextView", "周", listOf(100, 100, 200, 150))
        val b = ui("@eb", "TextView", "周", listOf(100, 600, 200, 650))
        val day = ui("@ed", "TextView", "日", listOf(220, 600, 300, 650))
        val s = snap(a, b, day)
        // 没有任何提示:不唯一,不乱点
        assertTrue(RouteFollower.locate(s, "周", false, AssistStep("tap", target = "周")) is RouteFollower.Pick.Ambiguous)
        assertNull(RouteFollower.find(s, "周", editable = false))
        // index
        assertEquals("@eb", (RouteFollower.locate(s, "周", false, AssistStep("tap", target = "周", index = 1)) as RouteFollower.Pick.Found).element.ref)
        // near 锚点
        assertEquals("@eb", (RouteFollower.locate(s, "周", false, AssistStep("tap", target = "周", near = "日")) as RouteFollower.Pick.Found).element.ref)
        // 录的位置
        assertEquals("@ea", (RouteFollower.locate(s, "周", false, AssistStep("tap", target = "周", bounds = listOf(100, 90, 200, 140))) as RouteFollower.Pick.Found).element.ref)
        // index 选中的挪远了:不认
        assertTrue(RouteFollower.locate(s, "周", false, AssistStep("tap", target = "周", index = 0, bounds = listOf(100, 900, 200, 950))) is RouteFollower.Pick.Ambiguous)
    }

    @Test fun preciseNameOrResourceIdBeatsTheDescriptiveTarget() {
        val glass = ui("@eg", "ImageView", "搜索", listOf(900, 40, 980, 100), rid = "com.x:id/search_icon")
        val other = ui("@eo", "TextView", "搜索历史", listOf(0, 300, 400, 340))
        val s = snap(glass, other)
        assertEquals("@eg", (RouteFollower.locate(s, "首页右上角放大镜", false, AssistStep("tap", target = "首页右上角放大镜", name = "搜索")) as RouteFollower.Pick.Found).element.ref)
        assertEquals("@eg", (RouteFollower.locate(s, "放大镜", false, AssistStep("tap", target = "放大镜", resourceId = "com.x:id/search_icon")) as RouteFollower.Pick.Found).element.ref)
    }

    @Test fun pageFeaturesIgnoreDigits() {
        assertTrue(RouteFollower.pageShows(listOf("11月14日 提前16天"), listOf("11月14日 提前17天")))
        assertTrue(RouteFollower.pageShows(listOf("2026年12月"), listOf("2026年11月")))
        assertTrue(!RouteFollower.pageShows(listOf("首页"), listOf("周期变化")))
        // 去掉数字后为空的特征不核
        assertTrue(RouteFollower.pageShows(listOf("首页"), listOf("1/9")))
        // 名字里数字变了也认得出
        val s = snap(ui("@ea", "TextView", "全部(12)", listOf(0, 0, 100, 50)))
        assertEquals("@ea", (RouteFollower.locate(s, "全部(3)", false, AssistStep("tap", target = "全部(3)")) as RouteFollower.Pick.Found).element.ref)
    }

    @Test fun descriptiveWordsAreRecognized() {
        for (t in listOf("顶部搜索框中间", "月份左边小文档图标", "放大镜", "位置栏", "右上角⋮")) assertTrue(t, RouteFollower.descriptive(t))
        for (t in listOf("搜索", "进入", "经期历史", "周")) assertTrue(t, !RouteFollower.descriptive(t))
    }

    @Test fun descriptiveTargetStopsWithClearReasonAndDoesNotTap() = runTest {
        val s = PagedScreen(mapOf("home" to listOf(ui("@e1", "TextView", "首页", listOf(0, 0, 200, 60)), ui("@e2", "ImageView", "", listOf(100, 100, 150, 150)))), start = "home").apply { pkg = "com.x" }
        val r = AssistRoute("r", "t", "com.x", listOf(AssistStep("tap", target = "月份左边小文档图标")), followable = true)
        val out = follower(s).follow(r, emptyMap())
        assertEquals(0, out.done)
        assertTrue(out.stop, out.stop!!.contains(RouteFollower.DESCRIPTIVE))
        assertTrue(s.taps.isEmpty())
    }

    @Test fun ambiguousTargetStopsWithoutTapping() = runTest {
        val s = PagedScreen(mapOf("home" to listOf(ui("@e1", "Button", "进入", listOf(0, 100, 200, 160)), ui("@e2", "Button", "进入", listOf(0, 500, 200, 560)))), start = "home").apply { pkg = "com.x" }
        val r = AssistRoute("r", "t", "com.x", listOf(AssistStep("tap", target = "进入")), followable = true)
        val out = follower(s).follow(r, emptyMap())
        assertTrue(out.stop, out.stop!!.contains(RouteFollower.AMBIGUOUS))
        assertTrue(s.taps.isEmpty())
        // 给了序号就点得下去
        val out2 = follower(s).follow(r.copy(steps = listOf(AssistStep("tap", target = "进入", index = 1, page = listOf("详情")))), emptyMap())
        assertEquals(listOf("进入"), s.taps)
        assertTrue(out2.stop, out2.stop!!.contains("expected page"))
    }

    @Test fun typeIntoSearchBoxWhosePlaceholderRotatesTapsTheBoxFirst() = runTest {
        // 淘宝闪购 ele-1:首页搜索框是个按钮,显示的滚动提示词已从「奶茶」换成「炸鸡」;点开后才有输入框
        val home = listOf(ui("@e1", "TextView", "淘宝闪购", listOf(0, 0, 300, 60)), hint("@e2", "炸鸡", listOf(100, 80, 800, 140)))
        val search = listOf(hint("@e3", "搜索商家、商品", listOf(100, 80, 800, 140), editable = true), ui("@e4", "Button", "搜索", listOf(820, 80, 990, 140)))
        val s = PagedScreen(mapOf("home" to home, "search" to search), start = "home").apply { pkg = "com.x"; links["home" to "炸鸡"] = "search" }
        val r = AssistRoute("r", "t", "com.x", listOf(AssistStep("type", target = "奶茶", text = "{关键词}")), followable = true)
        val out = follower(s).follow(r, mapOf("关键词" to "咖啡"))
        assertNull(out.stop, out.stop)
        assertEquals(listOf("炸鸡"), s.taps)
        assertEquals(listOf("咖啡"), s.typed)
    }

    @Test fun tapStepMarkedSearchBoxTapsWhateverPlaceholderShowsNow() = runTest {
        val home = listOf(ui("@e1", "TextView", "淘宝闪购", listOf(0, 0, 300, 60)), hint("@e2", "炸鸡", listOf(100, 80, 800, 140)))
        val s = PagedScreen(mapOf("home" to home), start = "home").apply { pkg = "com.x" }
        val r = AssistRoute("r", "t", "com.x", listOf(AssistStep("tap", target = "奶茶", searchBox = true)), followable = true)
        val out = follower(s).follow(r, emptyMap())
        assertNull(out.stop, out.stop)
        assertEquals(listOf("炸鸡"), s.taps)
        assertTrue(AssistRoutes.hint(r, withFollow = false).contains("search box"))
    }
}
