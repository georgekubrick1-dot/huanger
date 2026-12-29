package ai.xianhuang.agent.core.uistate

import kotlin.math.abs

/**
 * 布局保真日历 / 密集网格行分组(0.7.3 Wave 2-A):
 * 解决日历/价目格/经期日历中「日期数字与下方状态标签/圆点/价格分散在不同子节点、扁平序列化后错位」的问题。
 * - 检测密集网格(星期表头或 >=2 行且每行 >=4 列的紧凑格子);
 * - 将同一列紧贴在日期/主格子下方的副标签(如 "经期"/"排卵日"/"¥399"/"今天"/"休")合并为 `18(经期)` / `12(¥399)`;
 * - 按空间从上到下、从左到右输出紧凑行 `14 | 15(排卵日) | 16 | 17 | 18(经期) | 19(经期) | 20`。
 */
internal object GridRowGrouper {
    private const val MAX_CELL_WIDTH = 260
    private const val MAX_CELL_HEIGHT = 170
    private const val MIN_COLUMNS_PER_ROW = 4
    private const val MIN_GRID_ROWS = 2
    private const val STACK_MAX_GAP = 55
    private const val MAX_OUTPUT_ROWS = 24
    private const val MAX_OUTPUT_CHARS = 1_500

    private val WEEKDAY_TOKENS = setOf(
        "一", "二", "三", "四", "五", "六", "日",
        "周一", "周二", "周三", "周四", "周五", "周六", "周日",
        "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日",
        "mon", "tue", "wed", "thu", "fri", "sat", "sun",
    )
    private val DAY_NUMBER = Regex("^(?:[1-9]|[12]\\d|3[01])日?$")
    private val SUB_LABEL = Regex("^(?:经期|预测经期|排卵期|排卵日|易孕期|安全期|今天|今日|休|班|假|有票|无票|候补|已记录|开始|结束|[¥￥]\\s*\\d+(?:\\.\\d+)?|·|•|●)$")

    internal data class Cell(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
    }

    /** 从屏幕快照中提取密集网格/日历的空间分组行；非网格页面返回空列表。 */
    fun formatRows(s: ScreenSnapshot, ocr: List<VisibleTextLine> = emptyList()): List<String> {
        if (s.protected) return emptyList()
        val cells = collectCells(s, ocr)
        return groupCells(cells)
    }

    /** 纯函数入口，便于直接单元测试。 */
    internal fun groupCells(rawCells: List<Cell>): List<String> {
        // 过滤空 bounds、超大容器(非格子)及完全重复的同位置文本
        val dedup = LinkedHashMap<String, Cell>()
        for (c in rawCells) {
            val clean = c.text.replace('\n', ' ').replace('\r', ' ').trim()
            if (clean.isEmpty() || c.width <= 0 || c.height <= 0) continue
            if (c.width > MAX_CELL_WIDTH || c.height > MAX_CELL_HEIGHT) continue
            val key = "$clean|${c.left / 8}|${c.top / 8}"
            dedup.putIfAbsent(key, c.copy(text = clean))
        }
        val cells = dedup.values.toList()
        if (cells.size < MIN_COLUMNS_PER_ROW * MIN_GRID_ROWS) return emptyList()

        // 按水平 y 重叠把格子聚成初始水平带
        val sorted = cells.sortedWith(compareBy<Cell> { it.centerY }.thenBy { it.centerX })
        val bands = mutableListOf<MutableList<Cell>>()
        for (cell in sorted) {
            val band = bands.firstOrNull { b -> sameHorizontalBand(b, cell) }
            if (band != null) band += cell else bands += mutableListOf(cell)
        }
        bands.sortBy { b -> b.minOf { it.top } }

        // 合并同一格内紧贴的垂直堆叠副标签(如日期 "18" 下方的 "经期" 或 "¥399")
        val mergedBands = mergeStackedSubLabels(bands)

        // 判断哪些行属于密集网格/日历区(星期表头行 或 >=4 个不同 x 列的紧凑行)
        val gridRows = mergedBands.filter { row ->
            isWeekdayRow(row) || distinctColumns(row) >= MIN_COLUMNS_PER_ROW
        }
        val hasCalendarHeader = gridRows.any(::isWeekdayRow)
        val denseRowCount = gridRows.count { distinctColumns(it) >= MIN_COLUMNS_PER_ROW }
        if (!hasCalendarHeader && denseRowCount < MIN_GRID_ROWS) return emptyList()
        if (denseRowCount == 0) return emptyList()

        val out = mutableListOf<String>()
        var chars = 0
        for (row in gridRows.take(MAX_OUTPUT_ROWS)) {
            val line = formatSingleRow(row)
            if (line.isEmpty()) continue
            val cost = line.length + if (out.isEmpty()) 0 else 1
            if (chars + cost > MAX_OUTPUT_CHARS && out.isNotEmpty()) break
            out += line
            chars += cost
        }
        return out
    }

    private fun collectCells(s: ScreenSnapshot, ocr: List<VisibleTextLine>): List<Cell> {
        val out = mutableListOf<Cell>()
        for (e in s.elements) {
            if (e.secret || e.name.isBlank() || e.bounds.size != 4) continue
            out += Cell(e.name, e.bounds[0], e.bounds[1], e.bounds[2], e.bounds[3])
        }
        fun walk(n: UiTreeNode) {
            if (n.secret) return
            if (n.bounds.size == 4) {
                val label = n.text?.takeIf { it.isNotBlank() }
                    ?: n.description?.takeUnless { it.isBlank() || DevNames.matches(it) }
                if (label != null) {
                    out += Cell(label, n.bounds[0], n.bounds[1], n.bounds[2], n.bounds[3])
                }
            }
            for (c in n.children) walk(c)
        }
        for (w in s.windows) for (n in w.nodes) walk(n)
        for (line in ocr) {
            if (line.bounds.size == 4 && line.text.isNotBlank()) {
                out += Cell(line.text, line.bounds[0], line.bounds[1], line.bounds[2], line.bounds[3])
            }
        }
        return out
    }

    private fun sameHorizontalBand(band: List<Cell>, candidate: Cell): Boolean {
        val avgCy = band.map { it.centerY }.average()
        val avgH = band.map { it.height }.average().coerceAtLeast(16.0)
        if (abs(candidate.centerY - avgCy) <= avgH * 0.55) return true
        val bandTop = band.minOf { it.top }
        val bandBottom = band.maxOf { it.bottom }
        val overlap = (minOf(bandBottom, candidate.bottom) - maxOf(bandTop, candidate.top)).coerceAtLeast(0)
        val minH = minOf(bandBottom - bandTop, candidate.height).coerceAtLeast(1)
        return overlap * 10 >= minH * 4
    }

    /**
     * 若紧接在某一行下方存在副标签行(如日期行下的 "经期"/"排卵日"/"¥399" 散列)，把每个副标签绑定到同列主格子中。
     */
    private fun mergeStackedSubLabels(bands: List<MutableList<Cell>>): List<List<Cell>> {
        if (bands.size < 2) return bands
        val consumed = BooleanArray(bands.size)
        val result = mutableListOf<List<Cell>>()
        for (i in bands.indices) {
            if (consumed[i]) continue
            var current = bands[i].toMutableList()
            val nextIdx = i + 1
            if (nextIdx < bands.size && !consumed[nextIdx] && looksLikePrimaryGridRow(current) && looksLikeSubLabelRow(current, bands[nextIdx])) {
                val attached = attachSubRow(current, bands[nextIdx])
                if (attached != null) {
                    current = attached.toMutableList()
                    consumed[nextIdx] = true
                }
            }
            result += current
        }
        return result
    }

    private fun looksLikePrimaryGridRow(row: List<Cell>): Boolean =
        distinctColumns(row) >= MIN_COLUMNS_PER_ROW && !isWeekdayRow(row)

    private fun looksLikeSubLabelRow(primary: List<Cell>, sub: List<Cell>): Boolean {
        if (sub.isEmpty() || isWeekdayRow(sub)) return false
        val primaryBottom = primary.maxOf { it.bottom }
        val subTop = sub.minOf { it.top }
        if (subTop < primary.minOf { it.top } || subTop - primaryBottom > STACK_MAX_GAP) return false
        // 副标签行不能是一行新的日期数字行
        val dayCount = sub.count { DAY_NUMBER.matches(it.text) }
        if (dayCount >= 2) return false
        // 至少半数副标签匹配常见状态/价格，或副标签列数显著少于主行且每个都能对齐到主行某列
        val subMatch = sub.count { SUB_LABEL.matches(it.text) || it.text.length <= 6 }
        return subMatch * 2 >= sub.size
    }

    private fun attachSubRow(primary: List<Cell>, sub: List<Cell>): List<Cell>? {
        val sortedPrimary = primary.sortedBy { it.centerX }
        val colTol = estimateColumnTolerance(sortedPrimary)
        val extras = Array(sortedPrimary.size) { mutableListOf<String>() }
        var matched = 0
        for (s in sub) {
            val idx = sortedPrimary.indices.minByOrNull { j -> abs(sortedPrimary[j].centerX - s.centerX) } ?: continue
            val target = sortedPrimary[idx]
            val xOverlap = (minOf(target.right, s.right) - maxOf(target.left, s.left)).coerceAtLeast(0)
            if (xOverlap > 0 || abs(target.centerX - s.centerX) <= colTol) {
                if (s.text != target.text && s.text !in extras[idx]) extras[idx] += s.text
                matched++
            }
        }
        if (matched == 0 || matched * 2 < sub.size) return null
        return sortedPrimary.mapIndexed { j, c ->
            if (extras[j].isEmpty()) c else c.copy(text = "${c.text}(${extras[j].joinToString(",")})")
        }
    }

    private fun estimateColumnTolerance(sortedRow: List<Cell>): Int {
        if (sortedRow.size < 2) return 70
        val gaps = (0 until sortedRow.size - 1).map { sortedRow[it + 1].centerX - sortedRow[it].centerX }.filter { it > 10 }
        val medianGap = gaps.sorted().getOrNull(gaps.size / 2) ?: 120
        return (medianGap / 2).coerceIn(35, 90)
    }

    private fun formatSingleRow(row: List<Cell>): String {
        val sorted = row.sortedWith(compareBy<Cell> { it.centerX }.thenBy { it.top })
        // 同一列内若原本就被聚在同一水平带(如父子/紧凑叠放)，合并为 `主(副)`
        val merged = mutableListOf<Pair<Cell, MutableList<String>>>()
        for (c in sorted) {
            val last = merged.lastOrNull()
            if (last != null && abs(last.first.centerX - c.centerX) <= minOf(last.first.width, c.width).coerceAtLeast(24) / 2) {
                if (c.text != last.first.text && c.text !in last.second) last.second += c.text
            } else {
                merged += c to mutableListOf()
            }
        }
        return merged.joinToString(" | ") { (c, extra) ->
            if (extra.isEmpty()) c.text else "${c.text}(${extra.joinToString(",")})"
        }
    }

    private fun isWeekdayRow(row: List<Cell>): Boolean =
        row.count { it.text.lowercase() in WEEKDAY_TOKENS } >= 5

    private fun distinctColumns(row: List<Cell>): Int {
        val xs = row.map { it.centerX }.sorted()
        if (xs.isEmpty()) return 0
        var count = 1
        var last = xs[0]
        for (x in xs.drop(1)) {
            if (x - last >= 45) {
                count++
                last = x
            }
        }
        return count
    }
}
