package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs

/**
 * 一次拖动前后,屏上带名字的块([ScreenBoxes])位置变了什么:谁从哪到了哪、谁新出现、谁不见了(并进了文件夹、去了别的页、被移除),
 * 什么都没变就明说没变。随 phone_drag 的结果给模型(ADR 0081 修复:落手后不核对,桌面被改了 8 处还报「没有被我改动」)。纯函数。
 *
 * 只说读到的事实,不判对错:是不是用户要的变动由模型对着任务判断。页码变了(拖动中翻了页)时两页的东西本来就不一样,
 * 只报页码变化和按下的那一块现在在哪,不逐个列。
 */
object LayoutChange {
    /** 中心挪了不到这么多(千分位)不算挪:读屏的取整、图标落位时的抖动。 */
    private const val SAME_SPOT = 12
    private const val LISTED = 8

    data class Move(val name: String, val fromX: Int, val fromY: Int, val toX: Int, val toY: Int)

    class Result(
        val moved: List<Move>, val appeared: List<ScreenBoxes.Box>, val gone: List<ScreenBoxes.Box>,
        val pageBefore: HomeGrid.Page?, val pageAfter: HomeGrid.Page?, val appChanged: Boolean,
    ) {
        val pageChanged get() = pageBefore != null && pageAfter != null && pageBefore != pageAfter
        val nothing get() = moved.isEmpty() && appeared.isEmpty() && gone.isEmpty() && !pageChanged && !appChanged
    }

    fun of(before: ScreenSnapshot, after: ScreenSnapshot): Result {
        val was = ScreenBoxes.of(before).filter { it.name.isNotEmpty() }
        val now = ScreenBoxes.of(after).filter { it.name.isNotEmpty() }
        val moved = ArrayList<Move>()
        val appeared = ArrayList<ScreenBoxes.Box>()
        val gone = ArrayList<ScreenBoxes.Box>()
        val left = now.toMutableList()
        // 同名的(两个一样的图标)按离得最近的配对:先配原地没动的,免得把两个互相认错
        val pending = ArrayList<ScreenBoxes.Box>()
        for (b in was) {
            val same = left.firstOrNull { it.name == b.name && dist(it, b) <= SAME_SPOT }
            if (same != null) left.remove(same) else pending += b
        }
        for (b in pending) {
            val match = left.filter { it.name == b.name }.minByOrNull { dist(it, b) }
            if (match == null) gone += b
            else { left.remove(match); moved += Move(b.name, b.centerX, b.centerY, match.centerX, match.centerY) }
        }
        appeared += left
        return Result(moved, appeared, gone, HomeGrid.page(before), HomeGrid.page(after), before.packageName != after.packageName)
    }

    private fun dist(a: ScreenBoxes.Box, b: ScreenBoxes.Box) = maxOf(abs(a.centerX - b.centerX), abs(a.centerY - b.centerY))

    /**
     * 给模型看的那一份。[pressed] 是按下处的那一块(动手前读到的;按在空白上为 null):单独说它现在在哪,这是这一下最要紧的一条。
     * 位置在桌面上带格子(r 行 c 列),其余只有坐标。
     */
    fun json(before: ScreenSnapshot, after: ScreenSnapshot, pressed: ScreenBoxes.Box? = null, released: ScreenBoxes.Box? = null,
        /** 这一下带着东西翻了几页(活的拖动自己数的):读不到页码的桌面(荣耀)靠它知道换了页,不把两页的东西当成出现 / 不见逐个列。 */
        turns: Int = 0,
    ): JsonObject {
        val r = of(before, after)
        val pageChanged = r.pageChanged || turns > 0
        val gridBefore = HomeGrid.of(before)
        val gridAfter = HomeGrid.of(after)
        fun at(grid: HomeGrid.Grid?, x: Int, y: Int) = grid?.where(x, y) ?: "[$x,$y]"
        fun names(boxes: List<ScreenBoxes.Box>, grid: HomeGrid.Grid?) = JsonArray(
            boxes.take(LISTED).map { JsonPrimitive("${HomeGrid.shown(it.name)} at ${at(grid, it.centerX, it.centerY)}") } +
                listOfNotNull(JsonPrimitive("+${boxes.size - LISTED} more").takeIf { boxes.size > LISTED }))
        return buildJsonObject {
            if (r.appChanged) put("app", "${before.packageName} -> ${after.packageName}")
            if (r.pageChanged) put("page", "${r.pageBefore!!.number}/${r.pageBefore.total} -> ${r.pageAfter!!.number}/${r.pageAfter.total}")
            else if (turns > 0) put("page", "carried across $turns page turn(s)")
            if (pressed != null && pressed.name.isNotEmpty()) {
                val now = ScreenBoxes.of(after).filter { it.name == pressed.name }.minByOrNull { dist(it, pressed) }
                put("pressedItem", when {
                    now == null -> "${HomeGrid.shown(pressed.name)}: no longer on this screen (was at ${at(gridBefore, pressed.centerX, pressed.centerY)})"
                    !pageChanged && !r.appChanged && dist(now, pressed) <= SAME_SPOT -> "${HomeGrid.shown(pressed.name)}: did not move, still at ${at(gridAfter, now.centerX, now.centerY)}"
                    else -> "${HomeGrid.shown(pressed.name)}: now at ${at(gridAfter, now.centerX, now.centerY)}"
                })
            }
            if (!r.appChanged && !pageChanged) folder(before, after, pressed, released, gridAfter)?.let { put("folder", it) }
            if (!r.appChanged && !pageChanged && gridBefore == null && pressed != null) HomeFolder.dissolved(before, after, pressed.name)?.let { (title, rest) ->
                put("folder", "「${title.take(40)}」 had only ${HomeGrid.shown(rest.name)} left, so the home screen removed that folder and put ${HomeGrid.shown(rest.name)} " +
                    "on the page at ${at(gridAfter, rest.centerX, rest.centerY)}. This is what the launcher does; there is no folder to look for.")
            }
            // 换了页、换了 App:两边的东西本来就不一样,不逐个列
            if (pageChanged || r.appChanged) return@buildJsonObject
            if (r.nothing) { put("nothingMoved", true); return@buildJsonObject }
            if (r.moved.isNotEmpty()) put("moved", JsonArray(
                r.moved.take(LISTED).map { JsonPrimitive("${HomeGrid.shown(it.name)}: ${at(gridBefore, it.fromX, it.fromY)} -> ${at(gridAfter, it.toX, it.toY)}") } +
                    listOfNotNull(JsonPrimitive("+${r.moved.size - LISTED} more").takeIf { r.moved.size > LISTED })))
            if (r.appeared.isNotEmpty()) put("appeared", names(r.appeared, gridAfter))
            if (r.gone.isNotEmpty()) put("gone", names(r.gone, gridBefore))
        }
    }

    /**
     * 这一下是不是把按下的那一块并进了文件夹(复验 S23:第一下把「提示」落在「三星钱包」上并成了文件夹,结果里只列了一串出现 / 不见的名字,
     * 模型没看出来,之后 14 次都在按文件夹)。按下的 [pressed] 落在另一块 [released] 上之后:
     * - 屏上变成打开着的文件夹(原来推得出桌面网格、现在推不出,两块都还在屏上):三星建完自动打开;
     * - 按下的那块不见了、松手处换了个名字:并成了新文件夹(vivo、荣耀、小米建完是关着的);
     * - 按下的那块不见了、松手处的名字没变:进了那个文件夹(它本来就是文件夹时)。
     * 认不出为 null。只说读到的,怎么拿出来也顺带说一句。
     */
    internal fun folder(before: ScreenSnapshot, after: ScreenSnapshot, pressed: ScreenBoxes.Box?, released: ScreenBoxes.Box?, gridAfter: HomeGrid.Grid?): String? {
        val p = pressed?.name?.takeIf { it.isNotEmpty() } ?: return null
        val r = released?.name?.takeIf { it.isNotEmpty() && it != p } ?: return null
        val now = ScreenBoxes.of(after).filter { it.name.isNotEmpty() }
        val ps = HomeGrid.shown(p); val rs = HomeGrid.shown(r)
        if (HomeGrid.of(before) != null && gridAfter == null && now.any { it.name == p } && now.any { it.name == r })
            return "$ps was dropped on $rs: the two are now in one folder, and that folder is open on screen. $TAKE_OUT"
        if (now.any { it.name == p }) return null
        val there = ScreenBoxes.at(now, released.centerX, released.centerY) ?: return null
        val at = gridAfter?.where(there.centerX, there.centerY) ?: "[${there.centerX},${there.centerY}]"
        return if (there.name != r) "$ps and $rs are now one folder, shown as ${HomeGrid.shown(there.name)} at $at. $TAKE_OUT"
        else "$ps is no longer on this page and $rs is still at $at: if $rs is a folder, $ps went into it. $TAKE_OUT"
    }

    private const val TAKE_OUT = "To take an item out: open the folder, then phone_drag the item with `to` set to a home cell like \"r6c1\" or \"empty\"."

    /** phone_drag 结果里放这一份的字段名。 */
    const val FIELD = "layoutChange"
}
