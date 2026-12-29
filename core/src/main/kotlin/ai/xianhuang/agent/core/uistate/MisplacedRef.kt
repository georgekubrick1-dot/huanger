package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.tool.argStr
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 编号参数放错了地方或漏了一半,但指的是哪个控件认得准时补齐照做(0.7.3.20)。12-24、12-25 两天 1059 次运行里 44 次被当参数错退回,
 * 模型下一步都是原样补上再发一遍:
 * - 有 ref 没有 snapshotId(32 次),或 snapshotId 不是这块屏发出过的:补上有它的那一屏;
 * - 编号写进了 target(「target:@e1034」);
 * - 不收编号的动作带了 snapshotId(滚动、滑动):只是说看的哪一屏,去掉;滚动带了 ref:在那个控件的中心滚。
 *
 * 纯函数;[find] 按编号找有它的那一屏和元素:稳定编号开着时找最近一次有它的那一屏,关着时编号会重复,只看模型刚看到的那一屏
 * (12-23 到 12-25 能对上的 36 次,模型下一步补的都是最近那一屏)。补不了返回 null,照旧按参数错退回。
 */
internal object MisplacedRef {
    /** 结果里写明替它补了什么的字段。 */
    const val FILLED = "filledArgs"

    class Fixed(val args: JsonObject, val note: JsonObject?)

    fun fix(allowed: Set<String>, args: JsonObject, issued: (String) -> Boolean, find: (String) -> Pair<ScreenSnapshot, UiElement>?): Fixed? {
        val takesRef = "ref" in allowed && "snapshotId" in allowed
        val moved = args.argStr("target")?.trim()?.takeIf { takesRef && MODEL_REF.matches(it) && POINTERS.none(args::containsKey) }
        val given = if (moved == null) args else JsonObject(args - "target" + ("ref" to JsonPrimitive(moved)))
        val ref = given.argStr("ref")
        val sid = given.argStr("snapshotId")
        if (takesRef) {
            if (ref == null || !MODEL_REF.matches(ref) || (sid != null && issued(sid))) return moved?.let { Fixed(given, null) }
            val at = find(ref)?.first?.snapshotId ?: return null
            return Fixed(JsonObject(given + ("snapshotId" to JsonPrimitive(at))), JsonObject(mapOf(FILLED to JsonObject(mapOf("snapshotId" to JsonPrimitive(at))))))
        }
        if ("ref" in args && "ref" !in allowed) {
            // 只有收坐标的动作(滚动)能照编号落在哪儿来做;另给了坐标的说不清以哪个为准
            if (ref == null || "x" !in allowed || "y" !in allowed || "x" in args || "y" in args) return null
            val e = find(ref)?.second ?: return null
            val x = e.midX ?: return null; val y = e.midY ?: return null
            return Fixed(JsonObject(args - "ref" - "snapshotId" + mapOf("x" to JsonPrimitive(x), "y" to JsonPrimitive(y))),
                JsonObject(mapOf(FILLED to JsonObject(mapOf("x" to JsonPrimitive(x), "y" to JsonPrimitive(y))))))
        }
        return if (sid != null && "snapshotId" !in allowed) Fixed(JsonObject(args - "snapshotId"), null) else null
    }

    private val MODEL_REF = Regex("^@e[1-9]\\d*$")
    private val POINTERS = listOf("ref", "x", "y", DESCRIBED_ELEMENT)
}
