package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.tool.LOCATED_REF
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.argStr
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToInt

/**
 * 点按、打字时同一个目标给了两种指法(0.7.3.8 C8,上轮 TL-2;0.7.3.7 J §6-7):描述(element)和编号(ref)、坐标(x/y)
 * 同时给,或给了 snapshotId 没给编号。以前一律 invalid_arguments 退回,农场里 phone_tap 参数错一半以上是这类。
 *
 * 两种指法指的是同一个控件、能无歧义地认出来时,去掉多余的那一份照常做,结果里用 [IGNORED] 列出没用的参数,
 * 运行记录记一条 [EVENT];指向不同控件、或认不出来(编号过期、那一屏不在了、@vN)时返回 null,照旧按参数错退回。
 * - 描述 + 编号:编号那一屏里的那个元素对得上描述(名字、提示语按开头或包含,和按描述找同一套比法)才用编号;
 *   另给的坐标要落在它的边框里。
 * - 描述 + 坐标:去掉坐标照描述找,找到的元素边框要包住这个点([Result.within],由按描述找的那一步核);
 *   描述对上好几个时,只有一个包住这个点就是它。
 * - 编号 + 坐标:点落在编号那个元素的边框里才用编号。
 * - 只给 snapshotId:另有描述(照描述找)或坐标(按坐标点)时去掉它;什么都没给的照旧退回(打字时没给编号是打进焦点框,不替它猜)。
 * 边框和坐标同为 0–999 的千分位。坐标点按缺 target、只给 x 没给 y 这类不在这里管。纯函数,编号对应的元素由调用方查。
 */
internal object ArgReconcile {
    const val EVENT = "args_reconciled"
    /** 结果里列出没用的参数的字段。 */
    const val IGNORED = "ignoredArgs"

    /**
     * [args] 是消解后的参数;[ignored] 是去掉的参数名;[kind] 是哪两种指法撞在一起(记进运行记录);
     * [within] 不为 null 时,按描述找到的元素边框要包住这个点(千分位)。
     */
    class Result(val args: JsonObject, val ignored: List<String>, val kind: String, val within: Pair<Int, Int>? = null)

    /** [refElement] 按参数里的 ref + snapshotId 找那一屏里的元素,找不到为 null。 */
    fun reconcile(verb: Verb?, args: JsonObject, refElement: (JsonObject) -> UiElement?): Result? {
        if (verb != Verb.Tap && verb != Verb.TypeText) return null
        val element = args.argStr(DESCRIBED_ELEMENT)
        val ref = args.argStr("ref")
        val snapshotId = args.argStr("snapshotId")
        val hasX = "x" in args; val hasY = "y" in args
        if (hasX != hasY) return null
        val point = if (hasX) (coord(args["x"]) ?: return null) to (coord(args["y"]) ?: return null) else null
        if (ref != null && LOCATED_REF.matches(ref)) return null
        if (element != null) {
            if (ref != null) {
                if (snapshotId == null) return null
                val e = refElement(args) ?: return null
                val q = ElementQuery(element, args.argStr(DESCRIBED_ROLE)?.trim()?.ifEmpty { null }, field = verb == Verb.TypeText)
                if (DescribedTarget.match(listOf(e), q) !is DescribedMatch.Found) return null
                if (point != null && !inside(e, point)) return null
                return drop(args, listOf(DESCRIBED_ELEMENT, DESCRIBED_ROLE, "x", "y"), if (point != null) "element+ref+point" else "element+ref")
            }
            if (point == null && snapshotId == null) return null
            val kind = listOfNotNull("element", "snapshotId".takeIf { snapshotId != null }, "point".takeIf { point != null }).joinToString("+")
            return drop(args, listOf("snapshotId", "x", "y"), kind, within = point)
        }
        if (DESCRIBED_ROLE in args || point == null) return null
        if (ref != null) {
            if (snapshotId == null) return null
            val e = refElement(args) ?: return null
            if (!inside(e, point)) return null
            return drop(args, listOf("x", "y"), "ref+point")
        }
        if (snapshotId == null) return null
        return drop(args, listOf("snapshotId"), "snapshotId+point")
    }

    /** 点([p],千分位)落在元素边框里(含边上)。没有边框的元素认不出,不算。 */
    fun inside(e: UiElement, p: Pair<Int, Int>): Boolean =
        e.bounds.size == 4 && p.first in e.bounds[0]..e.bounds[2] && p.second in e.bounds[1]..e.bounds[3]

    private fun drop(args: JsonObject, keys: List<String>, kind: String, within: Pair<Int, Int>? = null): Result {
        val gone = keys.filter { it in args }
        return Result(JsonObject(args.filterKeys { it !in gone }), gone, kind, within)
    }

    /** 和 Args.coord 同一个口径:0–999 的数,或 [a,b] 取中点;不合规为 null(照旧交给工具退回)。 */
    private fun coord(v: kotlinx.serialization.json.JsonElement?): Int? {
        val n = when {
            v is JsonArray && v.size == 2 -> {
                val a = (v[0] as? JsonPrimitive)?.content?.toDoubleOrNull()
                val b = (v[1] as? JsonPrimitive)?.content?.toDoubleOrNull()
                if (a == null || b == null) return null
                ((a + b) / 2).roundToInt()
            }
            v is JsonPrimitive -> v.content.trim().toDoubleOrNull()?.takeIf { it == Math.floor(it) }?.toInt() ?: return null
            else -> return null
        }
        return n.takeIf { it in 0..999 }
    }
}
