package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object ScreenText {
    /** 一行一个元素:`@e3 button "搜索" (500,50)`,中心点与点按坐标同为 0–999;超预算时截断并在末尾说明剩余数量。 */
    fun render(s: ScreenSnapshot, maxChars: Int = 6000): String {
        val lines = s.elements.filter { it.meaningful && DevNames.keep(it) }.map { line(it, s) }
        val out = StringBuilder()
        var shown = 0
        for (l in lines) {
            val remaining = lines.size - shown - 1
            // 预留页脚空间,保证整体不超预算
            val reserve = if (remaining > 0) footer(remaining).length + 1 else 0
            if (out.length + l.length + 1 + reserve > maxChars) break
            out.append(l).append('\n')
            shown++
        }
        val hidden = lines.size - shown
        if (hidden > 0) out.append(footer(hidden))
        return out.toString().trimEnd('\n').let { if (it.length > maxChars) it.take(maxChars) else it }
    }

    private fun footer(n: Int) = "…$n more nodes not shown; scroll or narrow the range"

    private fun line(e: UiElement, s: ScreenSnapshot): String {
        val shown = DevNames.shown(e.name)
        val name = if (shown.isBlank()) "" else " \"${shown.replace('\n', ' ')}\""
        return "${e.ref} ${e.role}$name${if (e.hint) " hint" else ""} (${normalize(e.centerX, s.width)},${normalize(e.centerY, s.height)})"
    }
}

object ScreenJson {
    /** 瘦身的元素表附的一句说明:元素只有编号和点按中心,角色、文字在窗口树里同一编号的节点上。 */
    const val SLIM_FORMAT = "ref+center only; role/text are on the tree node with the same ref"

    /**
     * observe 的元素数组;center 换成与 tap 坐标相同的 0–999(像素只在端口内部用);返回数组与被截掉的元素数。
     * 手机带窗口树时不再给元素写 bounds:点按用 center,位置和层级看 tree(实测改签任务里 bounds 占读屏 token 约 15%)。
     * 状态位(states、editable、scrollable、focused、secret)平时由窗口树([UiTreeJson])带着;快照没有窗口树时(网页)写在元素上,
     * 否则模型分不清勾没勾、能不能点、哪块能滚。链接目标 href 只有网页有,一直写。
     */
    fun elements(s: ScreenSnapshot, maxElements: Int, slim: Boolean = false): Pair<JsonArray, Int> {
        // 埋点名(见 DevNames)不给模型:不可交互的整个不进列表,可交互的只去掉名字
        val all = s.elements.filter { it.meaningful && DevNames.keep(it) }
        val withBounds = s.windows.isEmpty()
        // 新屏瘦身(实验开关 screenSlim):有窗口树时元素表只留编号和点按中心,角色、名字、资源 ID 在树里同一编号的节点上看,
        // 不再两边各发一遍
        val thin = slim && !withBounds
        val arr = buildJsonArray {
            for (e in all.take(maxElements)) add(buildJsonObject {
                put("ref", e.ref)
                if (!thin) {
                    put("role", e.role)
                    put("name", DevNames.shown(e.name))
                }
                put("center", buildJsonObject { put("x", normalize(e.centerX, s.width)); put("y", normalize(e.centerY, s.height)) })
                if (withBounds) put("bounds", JsonArray(e.bounds.map { JsonPrimitive(it) }))
                if (!thin) e.resourceId?.let { put("resourceId", it) }
                if (e.hint) put("hint", true)
                if (withBounds) {
                    val states = UiStates.ALL.filter { it in e.states }
                    if (states.isNotEmpty()) put("states", JsonArray(states.map(::JsonPrimitive)))
                    if (e.editable) put("editable", true)
                    if (e.scrollable) put("scrollable", true)
                    if (e.focused) put("focused", true)
                    if (e.secret) put("secret", true)
                }
                e.href?.let { put("href", it) }
            })
        }
        return arr to (all.size - arr.size).coerceAtLeast(0)
    }
}
