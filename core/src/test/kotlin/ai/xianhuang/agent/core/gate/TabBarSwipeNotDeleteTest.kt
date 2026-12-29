package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * GD-5: 三星健康分类条横滑不判删除（一行 ≥3 短文字段、无时间金额、在屏幕上部/下部按标签条处理），
 * 微信会话左滑删除、闹钟左滑删除及带时间/金额的列表行仍照常拦截。
 */
class TabBarSwipeNotDeleteTest {
    private val d = IrreversibleDetector

    private fun el(
        ref: String,
        name: String,
        bounds: List<Int>,
        clickable: Boolean = true,
        scrollable: Boolean = false,
    ) = UiElement(
        ref = ref,
        role = if (scrollable) "RecyclerView" else "LinearLayout",
        name = name,
        centerX = (bounds[0] + bounds[2]) / 2,
        centerY = (bounds[1] + bounds[3]) / 2,
        bounds = bounds,
        resourceId = null,
        clickable = clickable,
        editable = false,
        scrollable = scrollable,
    )

    private fun snap(pkg: String, vararg els: UiElement) =
        ScreenSnapshot("s1", pkg, els.toList(), 1080, 2400)

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun samsungHealthUpperAndLowerCategoryTabBarsAreNotDelete() {
        val upper = snap(
            "com.sec.android.app.shealth",
            el("@e1", "收藏 活动 睡眠 生命体征 正念 营养", listOf(0, 180, 999, 250)),
        )
        assertNull(
            "三星健康上部自分类条横滑不应判删除",
            d.classify("phone_swipe", args("""{"startX":880,"startY":215,"endX":150,"endY":215}"""), null, upper),
        )

        val lower = snap(
            "com.sec.android.app.shealth",
            el("@e1", "收藏 活动 睡眠 生命体征 正念 营养", listOf(0, 820, 999, 890)),
        )
        assertNull(
            "屏幕下部自分类条横滑不应判删除",
            d.classify("phone_swipe", args("""{"startX":880,"startY":855,"endX":150,"endY":855}"""), null, lower),
        )

        // 子元素拆开的分类条同样放行
        val childTabs = snap(
            "com.sec.android.app.shealth",
            el("@e1", "", listOf(0, 180, 999, 250)),
            el("@e2", "收藏", listOf(20, 190, 150, 240), clickable = false),
            el("@e3", "活动", listOf(180, 190, 310, 240), clickable = false),
            el("@e4", "睡眠", listOf(340, 190, 470, 240), clickable = false),
            el("@e5", "正念", listOf(500, 190, 630, 240), clickable = false),
        )
        assertNull(
            "子元素拼成的分类条横滑不应判删除",
            d.classify("phone_swipe", args("""{"startX":880,"startY":215,"endX":150,"endY":215}"""), null, childTabs),
        )
    }

    @Test
    fun chatAlarmAndAmountListRowsStillClassifyAsDelete() {
        // 1. 微信会话列表左滑（即使在屏幕上部也因含时间词仍拦）
        val wechatTop = snap(
            "com.tencent.mm",
            el("@e1", "张三 昨天 你好", listOf(0, 180, 999, 260)),
        )
        assertEquals(
            IrrevAction.delete,
            d.classify("phone_swipe", args("""{"startX":880,"startY":220,"endX":150,"endY":220}"""), null, wechatTop)?.action,
        )

        // 2. 闹钟列表左滑（含时间词仍拦）
        val alarmTop = snap(
            "com.android.deskclock",
            el("@e1", "07:30 每天 闹钟", listOf(0, 180, 999, 260)),
        )
        assertEquals(
            IrrevAction.delete,
            d.classify("phone_swipe", args("""{"startX":880,"startY":220,"endX":150,"endY":220}"""), null, alarmTop)?.action,
        )

        // 3. 带金额的行（购物车/账单行）仍拦
        val cartRow = snap(
            "com.shop",
            el("@e1", "抽纸 两提 ¥19.9", listOf(0, 180, 999, 260)),
        )
        assertEquals(
            IrrevAction.delete,
            d.classify("phone_swipe", args("""{"startX":880,"startY":220,"endX":150,"endY":220}"""), null, cartRow)?.action,
        )

        // 4. 屏幕中部的普通列表行（不在上部/下部）仍拦
        val middleRow = snap(
            "com.notes",
            el("@e1", "标题 标签 分类", listOf(0, 450, 999, 530)),
        )
        assertEquals(
            IrrevAction.delete,
            d.classify("phone_swipe", args("""{"startX":880,"startY":490,"endX":150,"endY":490}"""), null, middleRow)?.action,
        )
    }
}
