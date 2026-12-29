package ai.xianhuang.agent.core.uistate

/**
 * 跨翻页/跨压缩结构化工作记忆条目(entity -> attributes):
 * 仅在读屏层维护轻量事实表，绝不改写历史消息；仅在历史压缩后提供摘要钩子，保持 KV 前缀缓存 100% 不可变。
 */
data class WorkingFact(
    val entity: String,
    val attributes: Map<String, String>,
    val sourceApp: String?,
    val snapshotId: String,
    val seenCount: Int = 1,
) {
    /** 渲染为单行紧凑事实，如 `G1234: time=08:15→12:30, seat=二等座有票, price=¥328`。 */
    fun formatLine(): String {
        val attrs = attributes.entries.joinToString(", ") { (k, v) -> "$k=$v" }
        return if (attrs.isEmpty()) entity else "$entity: $attrs"
    }
}

/**
 * 读屏层结构化工作记忆 / 证据表(0.7.3 Wave 2-A):
 * - 从列表卡片、车次/航班行、商品/酒店/店铺项提取 `(entity, attributes)` 事实；
 * - 跨翻页增量合并同一实体的属性，不丢失前几页看过的低价/高分/车次信息；
 * - 零逐轮历史改写；仅在 [markCompacted] 后由 [consumeCompactionSummary] 供新屏一次性带回。
 */
internal class WorkingMemory(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {
    private val store = LinkedHashMap<String, WorkingFact>()
    private var pendingAfterCompaction = false

    val size: Int get() = store.size

    fun facts(): List<WorkingFact> = store.values.toList()

    fun hasPendingCompactionSummary(): Boolean = pendingAfterCompaction && store.isNotEmpty()

    /** 历史压缩钩子(compaction-only): 标记压缩后下一屏需带出保留的工作记忆摘要，不清空已积累的跨页事实。 */
    fun markCompacted() {
        if (store.isNotEmpty()) pendingAfterCompaction = true
    }

    /** 一次性取出压缩后待注入新屏的结构化事实行，并清除待发送标记。 */
    fun consumeCompactionSummary(maxChars: Int = DEFAULT_SUMMARY_CHARS): List<String> {
        if (!pendingAfterCompaction || store.isEmpty()) return emptyList()
        pendingAfterCompaction = false
        return renderLines(maxChars)
    }

    /** 渲染当前工作记忆摘要文本(不清除待发送标记)，无事实时返回 null。 */
    fun summary(maxChars: Int = DEFAULT_SUMMARY_CHARS): String? {
        val lines = renderLines(maxChars)
        return if (lines.isEmpty()) null else lines.joinToString("\n")
    }

    fun clear() {
        store.clear()
        pendingAfterCompaction = false
    }

    /** 记录单条结构化事实，按规范化实体名合并属性并保序。 */
    fun put(entity: String, attributes: Map<String, String>, sourceApp: String?, snapshotId: String) {
        val cleanEntity = normalizeSpace(entity).take(MAX_ENTITY_CHARS)
        if (cleanEntity.isEmpty() || attributes.isEmpty()) return
        val cleanAttrs = LinkedHashMap<String, String>()
        for ((k, v) in attributes) {
            val ck = normalizeSpace(k)
            val cv = normalizeSpace(v).take(MAX_ATTR_CHARS)
            if (ck.isNotEmpty() && cv.isNotEmpty()) cleanAttrs[ck] = cv
        }
        if (cleanAttrs.isEmpty()) return
        val key = entityKey(cleanEntity)
        val existing = store[key]
        if (existing != null) {
            val merged = LinkedHashMap(existing.attributes)
            merged.putAll(cleanAttrs)
            store[key] = existing.copy(
                entity = if (cleanEntity.length > existing.entity.length) cleanEntity else existing.entity,
                attributes = merged,
                sourceApp = sourceApp ?: existing.sourceApp,
                snapshotId = snapshotId,
                seenCount = existing.seenCount + 1,
            )
        } else {
            if (store.size >= maxEntries) {
                val eldest = store.keys.firstOrNull()
                if (eldest != null) store.remove(eldest)
            }
            store[key] = WorkingFact(cleanEntity, cleanAttrs, sourceApp, snapshotId)
        }
    }

    /** 从当前屏幕快照(无障碍窗口树 / 元素 / OCR / 只读文本)提取并合并结构化事实；受保护页面和密码节点跳过。 */
    fun record(s: ScreenSnapshot, ocr: List<VisibleTextLine> = emptyList()): Int {
        if (s.protected) return 0
        var added = 0
        // 1. 优先从窗口树的列表/卡片容器提取 (保持同一项的实体与属性绑定)
        if (s.windows.isNotEmpty()) {
            fun walk(n: UiTreeNode) {
                if (n.secret) return
                val texts = collectContainerTexts(n)
                if (texts != null) {
                    val extracted = extractFromTexts(texts)
                    if (extracted != null) {
                        put(extracted.first, extracted.second, s.packageName, s.snapshotId)
                        added++
                        return
                    }
                }
                for (c in n.children) walk(c)
            }
            for (w in s.windows) for (n in w.nodes) walk(n)
        }
        // 2. 若树为空或未提取到卡片，按空间行把元素 / OCR 聚成行级项再提取
        if (added == 0) {
            val rows = groupIntoFactRows(s, ocr)
            for (row in rows) {
                val extracted = extractFromTexts(row) ?: continue
                put(extracted.first, extracted.second, s.packageName, s.snapshotId)
                added++
            }
        }
        return added
    }

    private fun renderLines(maxChars: Int): List<String> {
        val out = mutableListOf<String>()
        var used = 0
        // 保留全部事实，超预算时优先留最新看到的条目(与最新翻页结果一致)
        val items = store.values.toList()
        for (fact in items) {
            val line = fact.formatLine()
            val cost = line.length + if (out.isEmpty()) 0 else 1
            if (used + cost > maxChars) break
            out += line
            used += cost
        }
        return out
    }

    /** 只对可能是一张列表项/卡片的节点收集子文本: 不超过 16 个非空文本片段、不含输入框/密码框。 */
    private fun collectContainerTexts(n: UiTreeNode): List<String>? {
        if (n.children.isEmpty() && n.text == null && n.description == null) return null
        // 容器太大(如整页 RecyclerView/ScrollView)不当作单个条目，继续往下找子项
        if (n.scrollable || n.role.endsWith("RecyclerView") || n.role.endsWith("ListView") || n.role.endsWith("ScrollView")) {
            return null
        }
        if (n.bounds.size == 4) {
            val h = n.bounds[3] - n.bounds[1]
            if (h > 480) return null
        }
        val texts = LinkedHashSet<String>()
        var hasInputOrSecret = false
        var nodesVisited = 0
        fun collect(x: UiTreeNode) {
            if (hasInputOrSecret || nodesVisited > 40) return
            nodesVisited++
            if (x.secret || x.editable) {
                hasInputOrSecret = true
                return
            }
            x.text?.let(::normalizeSpace)?.takeIf { it.isNotEmpty() }?.let(texts::add)
            x.description?.takeUnless(DevNames::matches)?.let(::normalizeSpace)?.takeIf { it.isNotEmpty() }?.let(texts::add)
            for (c in x.children) collect(c)
        }
        collect(n)
        if (hasInputOrSecret || texts.size !in 2..16) return null
        // 若子节点本身又包含多个不同价格或车次，说明这是父容器而非单条卡片，下钻到子节点
        val list = texts.toList()
        val distinctPrices = list.mapNotNull { PRICE.find(it)?.value }.distinct()
        val distinctTrains = list.mapNotNull { TRAIN_OR_FLIGHT.find(it)?.value }.distinct()
        if (distinctPrices.size > 2 || distinctTrains.size > 1) return null
        return list
    }

    private fun groupIntoFactRows(s: ScreenSnapshot, ocr: List<VisibleTextLine>): List<List<String>> {
        data class Item(val text: String, val top: Int, val bottom: Int, val left: Int)
        val items = mutableListOf<Item>()
        for (e in s.elements) {
            if (e.secret || e.editable || e.name.isBlank() || e.bounds.size != 4) continue
            val clean = normalizeSpace(e.name)
            if (clean.isNotEmpty()) items += Item(clean, e.bounds[1], e.bounds[3], e.bounds[0])
        }
        for (line in ocr) {
            if (line.bounds.size != 4) continue
            val clean = normalizeSpace(line.text)
            if (clean.isNotEmpty()) items += Item(clean, line.bounds[1], line.bounds[3], line.bounds[0])
        }
        if (items.isEmpty()) return emptyList()
        items.sortWith(compareBy<Item> { it.top }.thenBy { it.left })
        val bands = mutableListOf<MutableList<Item>>()
        for (it in items) {
            val band = bands.lastOrNull()
            if (band != null) {
                val bandTop = band.minOf { x -> x.top }
                val bandBottom = band.maxOf { x -> x.bottom }
                if (it.top <= bandBottom + ROW_GAP && it.bottom - bandTop <= MAX_ROW_HEIGHT) {
                    band += it
                    continue
                }
            }
            bands += mutableListOf(it)
        }
        return bands.map { b -> b.sortedBy { it.left }.map { it.text }.distinct() }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 48
        const val DEFAULT_SUMMARY_CHARS = 1_200
        private const val MAX_ENTITY_CHARS = 40
        private const val MAX_ATTR_CHARS = 32
        private const val ROW_GAP = 18
        private const val MAX_ROW_HEIGHT = 120

        private val PRICE = Regex("[¥￥]\\s*\\d+(?:\\.\\d+)?(?:起|/晚|/份|/人)?|\\d+(?:\\.\\d+)?\\s*元(?:起|/晚|/份|/人)?")
        private val TRAIN_OR_FLIGHT = Regex("\\b(?:[GDCZTK]\\d{1,4}|[A-Z]{2}\\d{3,4})\\b")
        private val TIME = Regex("\\b\\d{1,2}:\\d{2}\\b")
        private val DURATION = Regex("\\d+小时\\d*分?|\\d+分钟")
        private val SEAT = Regex("(?:二等座|一等座|商务座|硬卧|软卧|硬座|无座)(?:有票|无票|候补|余\\d+张)?|(?:有票|候补|余\\d+张)")
        private val RATING = Regex("\\d\\.\\d\\s*分")
        private val SALES = Regex("(?:月售|已售|销量)\\s*\\d+(?:\\.\\d+)?[万+]*")
        private val DISTANCE = Regex("(?:距您|距离)?\\s*\\d+(?:\\.\\d+)?\\s*(?:km|公里|米|m)(?![A-Za-z])")

        /**
         * 从一组同项文本片段中提取 `(entity, attributes)`。
         * 必须至少命中一项强结构化事实(价格/车次航班/评分/销量/距离/余票)才入表，避免收集无意义导航文案。
         */
        internal fun extractFromTexts(texts: List<String>): Pair<String, Map<String, String>>? {
            if (texts.isEmpty()) return null
            val attrs = LinkedHashMap<String, String>()
            val times = mutableListOf<String>()
            var code: String? = null

            for (raw in texts) {
                val t = normalizeSpace(raw)
                if (t.isEmpty()) continue
                if (code == null) TRAIN_OR_FLIGHT.find(t)?.let { code = it.value }
                if ("price" !in attrs) PRICE.find(t)?.let { attrs["price"] = it.value.filterNot(Char::isWhitespace) }
                for (m in TIME.findAll(t)) if (m.value !in times && times.size < 2) times += m.value
                if ("duration" !in attrs) DURATION.find(t)?.let { attrs["duration"] = it.value }
                if ("seat" !in attrs) SEAT.find(t)?.let { attrs["seat"] = it.value }
                if ("rating" !in attrs) RATING.find(t)?.let { attrs["rating"] = it.value.filterNot(Char::isWhitespace) }
                if ("sales" !in attrs) SALES.find(t)?.let { attrs["sales"] = it.value.filterNot(Char::isWhitespace) }
                if ("distance" !in attrs) DISTANCE.find(t)?.let { attrs["distance"] = it.value.filterNot(Char::isWhitespace) }
            }
            if (times.isNotEmpty()) attrs["time"] = times.joinToString("->")

            // 必须至少包含价格、车次/航班、评分、销量或余票中的一项
            val hasCoreFact = code != null || "price" in attrs || "rating" in attrs || "sales" in attrs || "seat" in attrs
            if (!hasCoreFact || attrs.isEmpty()) return null

            val entity = code ?: texts
                .map(::normalizeSpace)
                .filter { it.length >= 2 && !isPureAttribute(it) }
                .maxByOrNull { it.length }
                ?: return null

            return entity.take(MAX_ENTITY_CHARS) to attrs
        }

        private fun isPureAttribute(t: String): Boolean {
            val stripped = t
                .replace(PRICE, "")
                .replace(TIME, "")
                .replace(DURATION, "")
                .replace(SEAT, "")
                .replace(RATING, "")
                .replace(SALES, "")
                .replace(DISTANCE, "")
                .replace(Regex("[\\s·|/\\-—:：,，()（）]+"), "")
            return stripped.length < 2
        }

        private fun normalizeSpace(raw: String): String =
            raw.replace('\n', ' ').replace('\r', ' ').replace(Regex("\\s+"), " ").trim()

        private fun entityKey(entity: String): String =
            entity.lowercase().filter { it.isLetterOrDigit() || it.code > 127 }
    }
}
