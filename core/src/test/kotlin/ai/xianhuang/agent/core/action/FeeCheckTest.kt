package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeeCheckTest {
    private fun screen(vararg texts: String) = ScreenSnapshot("s", "ctrip.android.view",
        texts.mapIndexed { i, t -> UiElement("e$i", "text", t, 50, i * 10 + 5, listOf(0, i * 10, 100, i * 10 + 9), null, clickable = true, editable = false, scrollable = false) }, 1080, 2400)

    @Test fun newFeeBlocksUntilUserAnswers() {
        val f = FeeCheck()
        val s = screen("退票重订", "预计产生退票手续费 34 元/人", "可能出票失败", "去支付")
        val hit = f.blocks("去支付", s, answered = emptyList(), granted = false)
        assertTrue(hit!!.contains("手续费") && hit.contains("34 元/人"))
        // 还没答话:再点还拦
        assertTrue(f.blocks("去支付", s, answered = emptyList(), granted = false) != null)
        // 用户答过话之后同一批字样放行
        assertNull(f.blocks("去支付", s, answered = listOf("这单要退票重订，退票手续费 34 元/人，还可能出票失败，继续吗?"), granted = false))
        assertNull(f.blocks("去支付", s, answered = listOf("这单要退票重订，退票手续费 34 元/人，还可能出票失败，继续吗?"), granted = false))
    }

    @Test fun ordinaryCheckoutAndNonCommitTapsPass() {
        val f = FeeCheck()
        assertNull(f.blocks("提交订单", screen("配送费 ¥3", "打包费 ¥1", "提交订单"), emptyList(), false))
        assertNull(f.blocks("查看详情", screen("退票手续费 34 元"), emptyList(), false))
        assertNull(f.blocks("去支付", screen("退票手续费 34 元"), emptyList(), granted = true))
    }
}
