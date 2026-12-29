package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回放 0.6.18 用户正式包那次「高德点不动」(会话 de0385e4,第三次运行 20261115-175309):
 * 按记录里模型真实下发的按编号点按顺序重放,元素一律带可点祖先(记录里都是可点的 ViewGroup/View)。
 * 记录显示高德对 ACTION_CLICK 不响应(按编号点 20 次 18 次无变化),同一处按坐标落指立即有反应
 * (「路线」918,192、「查看未来用时」500,965、「确定」500,951)。名字、地址已去掉,只留顺序和结果。
 */
class NodeClickPolicyReplayTest {
    private val amap = "com.autonavi.minimap"

    /** 记录里第三次运行在高德里的按编号点:(模型点的元素, 当时 ACTION_CLICK 后界面变没变);全部来自真实 tool result。 */
    private val recordedRefTaps = listOf(
        "@e74 导航" to false, "@e256 查路线" to false, "@e3 搜索框" to true, "@e389 历史行·路线" to false,
        "@e380 历史行" to false, "@e1283 结果行" to false, "@e1738 路线" to false, "@e2197 出发时间" to true,
        "@e2773 出发时间" to false, "@e3895 查看未来用时" to false, "@e3925 出发时间" to false, "@e4184 出发时间行" to false,
        "@e4658 更多" to false, "@e5029 出发时间" to false, "@e5620 查看未来用时" to false, "@e5491 查看未来用时" to false,
        "@e7311 查看未来用时" to false, "@e7506 确定" to false, "@e8145 时刻行" to false, "@e8159 时刻行" to false,
    )

    private fun replay(policy: NodeClickPolicy?): Int {
        var noEffect = 0
        for ((_, nodeClickWorked) in recordedRefTaps) {
            val mode = policy?.choose(amap, hasClickableNode = true) ?: NodeClickPolicy.Mode.NODE_ACTION
            // 控件点击照记录;落指按记录里同一处坐标点的结果视为起作用
            val changed = if (mode == NodeClickPolicy.Mode.NODE_ACTION) nodeClickWorked else true
            policy?.record(amap, mode, changed)
            if (!changed) noEffect++
        }
        return noEffect
    }

    @Test fun beforeFixMostRefTapsInAmapAreNoOps() {
        // 修复前的行为(总是先发 ACTION_CLICK):20 次里 18 次点不动,和记录一致
        assertEquals(18, replay(policy = null))
    }

    @Test fun afterOneNoOpNodeClickAmapRefTapsUseAGesture() {
        // 修复后:只有第一下控件点击没反应,之后按编号点都在元素上落指
        assertEquals(1, replay(NodeClickPolicy()))
    }

    @Test fun theNoOpClickIsNotResent() {
        // 没反应的那一下只改之后的点法,不在同一次里补一个坐标点击(可能重复提交)
        val p = NodeClickPolicy()
        assertEquals(NodeClickPolicy.Mode.NODE_ACTION, p.choose(amap, true))
        p.record(amap, NodeClickPolicy.Mode.NODE_ACTION, changed = false)
        assertEquals(NodeClickPolicy.Mode.GESTURE, p.choose(amap, true))
    }

    @Test fun appsWhoseNodeClicksWorkKeepUsingThem() {
        val p = NodeClickPolicy()
        repeat(5) { p.record("com.example.ok", NodeClickPolicy.Mode.NODE_ACTION, changed = true) }
        assertEquals(NodeClickPolicy.Mode.NODE_ACTION, p.choose("com.example.ok", true))
        assertFalse(p.prefersGesture("com.example.ok"))
    }

    @Test fun learnedPerAppOnly() {
        val p = NodeClickPolicy()
        p.record(amap, NodeClickPolicy.Mode.NODE_ACTION, changed = false)
        assertTrue(p.prefersGesture(amap))
        assertEquals(NodeClickPolicy.Mode.NODE_ACTION, p.choose("com.taobao.taobao", true))
    }

    @Test fun refusedNodeClickCountsAsNoEffect() {
        val p = NodeClickPolicy()
        p.record(amap, NodeClickPolicy.Mode.NODE_ACTION, changed = null)
        assertTrue(p.prefersGesture(amap))
    }

    @Test fun gestureNoEffectDoesNotFlipAnything() {
        val p = NodeClickPolicy()
        p.record(amap, NodeClickPolicy.Mode.GESTURE, changed = false)
        assertFalse(p.prefersGesture(amap))
        assertEquals(NodeClickPolicy.Mode.GESTURE, p.choose(amap, hasClickableNode = false))
    }
}
