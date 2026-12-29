package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.gate.classify
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 0.7.3.8 β:换个看法的手势、按钮不当成改设置、删数据(只读题里拦下就办不成)。屏幕按真机读屏的结构造(控件、位置照抄):
 * - 小米天气首页(0.7.3.7 R2 13r rp-miweather2 r2 第 2 步):按城市左右翻页,起手在「分钟级降水」卡片上,被当成滑删列表行拦下;
 * - 三星健康步数月视图(0.7.3.7 J s23 shealth-month r2 第 108 步):图表右下角的 ToggleButton「放大」被当成开关拦下。
 * 每个放行都配照拦:列表里的行、只有一层 ScrollView 的行;设置行里的切换按钮、开关、整页里的切换按钮。
 */
class ViewSwitchNotSettingTest {
    private var n = 0
    private fun e(name: String, role: String, b: List<Int>, clickable: Boolean = false, scrollable: Boolean = false, rid: String? = null) =
        UiElement("@e${++n}", role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, rid, clickable, false, scrollable)
    private fun args(json: String) = Json.parseToJsonElement(json).jsonObject
    private val swipe = args("""{"startX":800,"startY":600,"endX":150,"endY":600}""")

    /** 小米天气首页:外层按城市翻页的容器(类名混淆成「c」),里面竖着滚的 ScrollView 放一张张卡片。 */
    private fun weather(inner: String = "ScrollView", outer: Boolean = true) = ScreenSnapshot("w${++n}", "com.miui.weather2", listOfNotNull(
        e("城市管理", "ImageView", listOf(733, 58, 835, 103), clickable = true),
        e("更多设置", "ImageView", listOf(855, 58, 959, 103), clickable = true),
        if (outer) e("", "c", listOf(0, 112, 999, 999), scrollable = true, rid = "com.miui.weather2:id/activity_main_all_cities") else null,
        e("", inner, listOf(0, 112, 999, 999), scrollable = true, rid = "com.miui.weather2:id/activity_main_weather_scroll"),
        e("10分钟左右雨渐停，不过20分钟左右还会下雨 现在 1小时后 2小时后", "ViewGroup", listOf(31, 555, 969, 714), clickable = true),
        e("10分钟左右雨渐停，不过20分钟左右还会下雨", "TextView", listOf(81, 573, 918, 594)),
        e("今天 小雨 空气质量：良 最高温7摄氏度 最低温4摄氏度", "ViewGroup", listOf(81, 733, 918, 784), clickable = true),
        e("黄陂区 腾龙大道", "TextView", listOf(81, 143, 718, 196)),
    ), 1080, 2460)

    @Test fun swipingCityPagesOnTheWeatherHomeIsNotADelete() {
        assertNull(IrreversibleDetector.classify("phone_swipe", swipe, null, weather()))
    }

    /** 照拦:里层是列表(一行行的,能滑删),外面套着翻页容器也照拦。 */
    @Test fun aListInsideAPagerIsStillADelete() {
        assertEquals(IrrevAction.delete, IrreversibleDetector.classify("phone_swipe", swipe, null, weather(inner = "RecyclerView"))?.action)
    }

    /** 照拦:只有一层 ScrollView(看不出外面有翻页)时照旧按列表行算。 */
    @Test fun aScrollViewWithoutAPagerIsStillADelete() {
        assertEquals(IrrevAction.delete, IrreversibleDetector.classify("phone_swipe", swipe, null, weather(outer = false))?.action)
    }

    /** 三星健康步数月视图:图表(不可点、有描述)右下角叠着 ToggleButton「放大」。 */
    private fun chart(toggleRole: String = "ToggleButton", extra: List<UiElement> = emptyList()): Pair<ScreenSnapshot, UiElement> {
        val zoom = e("放大", toggleRole, listOf(822, 684, 917, 728), clickable = true)
        val s = ScreenSnapshot("c${++n}", "com.sec.android.app.shealth", listOf(
            e("月, 第 4 个标签，共 4 个", "TextView", listOf(703, 92, 905, 144), clickable = true),
            e("图表, 2026 用两根手指向左或向右滑动以获得更多数据。 双击图表中的每个条形可查看详细信息。", "View", listOf(78, 459, 922, 742)),
            e("目标, 6000 步", "TextView", listOf(817, 459, 922, 480)),
            e("2000 步", "TextView", listOf(833, 616, 921, 638)),
            zoom,
            e("此时间段的其他数据, 标题", "TextView", listOf(0, 788, 999, 811)),
        ) + extra, 1080, 2340)
        return s to zoom
    }

    @Test fun theZoomToggleOnAChartIsNotASwitch() {
        val (s, zoom) = chart()
        assertNull(ReadOnlyToggle.hit(s, zoom))
    }

    /** 照拦:叠在同一块内容上的是开关(Switch)照旧算开关。 */
    @Test fun aSwitchOnAContentBlockIsStillASwitch() {
        val (s, sw) = chart(toggleRole = "android.widget.Switch")
        assertEquals("放大", ReadOnlyToggle.hit(s, sw))
    }

    /** 照拦:块里还有别的可点控件(整页、卡片)时不按「叠在内容上」认。 */
    @Test fun aToggleInABlockWithOtherControlsIsStillASwitch() {
        val (s, zoom) = chart(extra = listOf(e("查看详情", "Button", listOf(100, 690, 300, 730), clickable = true)))
        assertEquals("放大", ReadOnlyToggle.hit(s, zoom))
    }

    /** 照拦:设置里一行(和它差不多高)上的切换按钮照旧算开关。 */
    @Test fun aToggleInASettingsRowIsStillASwitch() {
        val t = e("", "ToggleButton", listOf(850, 610, 950, 670), clickable = true)
        val s = ScreenSnapshot("r${++n}", "com.sec.android.app.shealth", listOf(
            e("步数提醒 每天 20:00", "ViewGroup", listOf(0, 600, 999, 680)), e("步数提醒", "TextView", listOf(40, 615, 400, 665)), t,
        ), 1080, 2340)
        assertEquals("开关", ReadOnlyToggle.hit(s, t))
    }
}
