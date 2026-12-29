package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.tool.ToolStatus
import ai.xianhuang.agent.core.tool.ToolStatusKind
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-7 回归测试:消除 LaunchApp/OpenLink 已在前台与慢页 treeHash 超时的伪 effective=false,
 * 以及视觉定位/窗口树节点已命中时的噪音 gate_unresolved(不削弱任何安全闸)。
 */
class ActionExecutorEffectiveTest {
    private fun elem(ref: String, name: String) = UiElement(
        ref = ref, role = "button", name = name, centerX = 500, centerY = 500,
        bounds = listOf(100, 100, 900, 200), resourceId = null, clickable = true, editable = false, scrollable = false,
    )

    @Test fun launchAppAlreadyInForegroundIsEffectiveEvenWhenChangedFalse() {
        val args = buildJsonObject { put("package", "com.autonavi.minimap") }
        val result = buildJsonObject {
            put("ok", true)
            put("changed", false)
            put("screen", buildJsonObject { put("currentApp", "com.autonavi.minimap") })
        }
        assertTrue(ActionExecutor.isEffectiveAction(Verb.LaunchApp, args, result, before = null, after = null))
        // 反例:执行失败(ok=false)绝不算生效
        val failed = buildJsonObject {
            put("ok", false)
            put("changed", false)
            put(ToolStatus.EXECUTED, false)
        }
        assertFalse(ActionExecutor.isEffectiveAction(Verb.LaunchApp, args, failed, before = null, after = null))
    }

    @Test fun slowPageHashTimeoutWithScreenDiffOrSnapshotDeltaIsEffective() {
        val before = ScreenSnapshot("p1", "com.shop", listOf(elem("@e1", "首页")), 1080, 2400)
        val after = ScreenSnapshot("p2", "com.shop", listOf(elem("@e1", "搜索结果"), elem("@e2", "价格 ¥29")), 1080, 2400)
        val withDiff = buildJsonObject {
            put("ok", true)
            put("changed", false)
            put("screen", buildJsonObject {
                put("added", JsonArray(listOf(buildJsonObject { put("ref", "@e2"); put("name", "价格 ¥29") })))
            })
        }
        assertTrue(ActionExecutor.isEffectiveAction(Verb.Tap, JsonObject(emptyMap()), withDiff, before, after = null))

        val withoutInlineDiff = buildJsonObject { put("ok", true); put("changed", false) }
        assertTrue(ActionExecutor.isEffectiveAction(Verb.Tap, JsonObject(emptyMap()), withoutInlineDiff, before, after))

        // 反例:确实无任何变化的点击仍为 effective=false
        val same = ScreenSnapshot("p2", "com.shop", listOf(elem("@e1", "首页")), 1080, 2400)
        assertFalse(ActionExecutor.isEffectiveAction(Verb.Tap, JsonObject(emptyMap()), withoutInlineDiff, before, same))
    }

    @Test fun openLinkVerifiedStatusCountsAsEffective() {
        val result = buildJsonObject {
            put("ok", true)
            put("changed", false)
            put(ToolStatus.STATUS, ToolStatusKind.DoneVerified.wire)
        }
        assertTrue(ActionExecutor.isEffectiveAction(Verb.OpenLink, JsonObject(emptyMap()), result, null, null))
    }

    @Test fun visualLocatedOrWindowTreeNodeSuppressesNoisyGateUnresolved() {
        val located = buildJsonObject { put("label", "搜索"); put("seen", "顶部搜索栏") }
        assertTrue(ActionExecutor.resolvedByVisualOrTreeNode(Verb.Tap, JsonObject(emptyMap()), located, before = null))

        val textNode = UiTreeNode(
            role = "TextView", bounds = listOf(100, 200, 400, 300), ref = null,
            text = "更多筛选", description = null, hintText = null, resourceId = null,
            clickable = false, editable = false, scrollable = false, checkable = false,
            checked = false, selected = false, enabled = true, focused = false, secret = false,
        )
        val snap = ScreenSnapshot("p1", "com.app", emptyList(), 1080, 2400, windows = listOf(
            UiWindowTree(1, "application", 0, "页", "com.app", true, true, listOf(textNode)),
        ))
        val emptyLocated = JsonObject(emptyMap())
        assertTrue(ActionExecutor.resolvedByVisualOrTreeNode(Verb.Tap, buildJsonObject { put("x", 250); put("y", 250) }, emptyLocated, snap))
        // 反例:点在空白处或密码节点仍保留 gate_unresolved
        assertFalse(ActionExecutor.resolvedByVisualOrTreeNode(Verb.Tap, buildJsonObject { put("x", 900); put("y", 900) }, emptyLocated, snap))
        val secretSnap = ScreenSnapshot("p2", "com.pay", emptyList(), 1080, 2400, windows = listOf(
            UiWindowTree(1, "application", 0, "付", "com.pay", true, true, listOf(textNode.copy(secret = true))),
        ))
        assertFalse(ActionExecutor.resolvedByVisualOrTreeNode(Verb.Tap, buildJsonObject { put("x", 250); put("y", 250) }, emptyLocated, secretSnap))
    }
}
