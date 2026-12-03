package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.chat.ConversationHit
import ai.xianhuang.agent.chat.SearchCandidate
import ai.xianhuang.agent.ui.components.keepsKeyboard
import ai.xianhuang.agent.ui.xh.XhPage
import ai.xianhuang.agent.ui.xh.XhTabs
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 一次性的跳转请求:打开 [conversationId] 后滚到正文里的 [eventId] 那条并短暂高亮。[serial] 让连着两次跳同一处也算新请求。 */
data class ChatJump(val conversationId: String, val eventId: String, val serial: Long, val flash: Boolean = false)

/** 历史记录里的一条搜索结果:名字、命中片段、时间,和点了跳到哪条消息(只有名字命中时为 null)。 */
data class SearchRow(
    val conversationId: String,
    val title: String,
    val snippet: String,
    val time: String,
    val pinned: Boolean,
    val running: Boolean,
    val current: Boolean,
    val eventId: String?,
    /** 这段对话归档了:结果行标题前一个小盒子。 */
    val archived: Boolean = false,
)

/** 历史记录搜索按归档状态筛:全部(归档的也搜,结果行带归档标记)、只看未归档、只看已归档。移植自上游 Mika 3d90c2155。 */
enum class SearchArchiveFilter { All, Active, Archived }

/** 历史记录搜索的结果;还在扫正文时 [searching] 为真。 */
data class HistorySearch(val rows: List<SearchRow>, val searching: Boolean, val truncated: Boolean = false)

/**
 * 搜索的候选:每个对话一个,名字是对话标题加上它各个话题的名字(都和历史记录里显示的一样)。
 * 话题名是同一个对话里的,命中任何一个都只列这一个对话一次。
 */
internal fun searchCandidates(rows: List<TopicRow>, updatedAt: (String) -> Long = { 0L }): List<SearchCandidate> =
    rows.groupBy { it.conversationId }.map { (id, topics) ->
        // 最后一个话题(start 最大)在最前:它是历史记录里那段对话现在的名字
        val names = topics.sortedByDescending { it.start }.map { it.title }.filter(String::isNotBlank).distinct()
        SearchCandidate(id, names, pinned = topics.any { it.pinned }, updatedAt = updatedAt(id).takeIf { it > 0 } ?: topics.maxOf { it.active })
    }

/** 命中换成历史记录里的一行;对话已经不在候选里(刚删掉)的不列。 */
internal fun searchRows(
    hits: List<ConversationHit>,
    rows: List<TopicRow>,
    time: (Long) -> String,
): List<SearchRow> {
    val byId = rows.groupBy { it.conversationId }
    return hits.mapNotNull { hit ->
        val topics = byId[hit.id] ?: return@mapNotNull null
        val last = topics.maxBy { it.start }
        SearchRow(
            hit.id, hit.title.ifBlank { last.title }, hit.snippet.orEmpty(), time(topics.maxOf { it.active }),
            pinned = last.pinned, running = last.running, current = last.current, eventId = hit.eventId, archived = last.archived,
        )
    }
}

/** 搜索结果上面的筛选:全部 / 未归档 / 已归档(上游 3d90c2155)。 */
@Composable
internal fun SearchArchiveFilterRow(selected: SearchArchiveFilter, onSelect: (SearchArchiveFilter) -> Unit) {
    XhPage {
    XhTabs(
        options = listOf(
            stringResource(R.string.drawer_search_filter_all),
            stringResource(R.string.drawer_search_filter_active),
            stringResource(R.string.drawer_search_filter_archived),
        ),
        selected = SearchArchiveFilter.entries.indexOf(selected),
        onSelect = { onSelect(SearchArchiveFilter.entries[it]) },
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
        tags = listOf("history-search-filter-all", "history-search-filter-active", "history-search-filter-archived"),
    )
    }
}

/** 历史记录顶上的搜索框:38 高的浅底圆角条,聚焦时一圈强调色;键盘上是「搜索」。 */
@Composable
internal fun HistorySearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = HuangerTheme.colors
    val xh = ai.xianhuang.agent.ui.xh.XhTokens.current
    val clear = stringResource(R.string.history_search_clear)
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val shape = CircleShape
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.5.dp)
            .height(39.dp)
            .keepsKeyboard()
            .clip(shape)
            .background(xh.frostedSearch)
            .border(1.dp, if (focused) xh.brand else xh.card, shape)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SearchFieldIcon()
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(stringResource(R.string.history_search_hint), style = SearchText, color = xh.textTertiary, maxLines = 1)
            }
            BasicTextField(
                query, onQueryChange,
                Modifier.fillMaxWidth().testTag("history-search")
                    .onFocusChanged { focused = it.isFocused },
                singleLine = true,
                textStyle = SearchText.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            )
        }
        if (query.isNotEmpty()) {
            Box(
                Modifier.size(30.dp).clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = clear) { onQueryChange("") }
                    .testTag("history-search-clear"),
                contentAlignment = Alignment.Center,
            ) { SearchFieldClearIcon() }
        }
    }
}

/** 搜索结果里的一行:名字(命中的词标强调色)、时间,下面一行命中的正文片段。 */
@Composable
internal fun SearchResultRow(row: SearchRow, terms: List<String>, enabled: Boolean, onOpen: (SearchRow) -> Unit) {
    val c = HuangerTheme.colors
    val title = remember(row.title, terms, c.accent) { highlighted(row.title, terms, c.accent) }
    val archivedLabel = stringResource(R.string.drawer_archived)
    Column(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(NavShape)
            .then(if (row.current) Modifier.background(c.greySoft, NavShape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button) { onOpen(row) }
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("search-row"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (row.running) Box(Modifier.size(7.dp).background(c.accent, CircleShape))
            if (row.pinned) Icon(HuangerIcons.Pin, null, Modifier.size(14.dp), tint = c.ink3)
            if (row.archived) ai.xianhuang.agent.ui.xh.XhIconImage(ai.xianhuang.agent.ui.xh.XhIcon.Archive,
                Modifier.semantics { contentDescription = archivedLabel }.testTag("search-archived"), size = 16.dp)
            Text(title, Modifier.weight(1f), style = ai.xianhuang.agent.ui.xh.XhType.Body14, color = if (enabled) c.ink else c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(row.time, style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = c.ink3, maxLines = 1)
        }
        if (row.snippet.isNotEmpty()) {
            val styled = remember(row.snippet, terms, c.accent) { highlighted(row.snippet, terms, c.accent) }
            Text(styled, Modifier.padding(top = 2.dp).testTag("search-snippet"), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = c.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 搜索结果里的一行提示:正在搜索、结果太多只显示前若干条、任务进行中换不了对话。 */
@Composable
internal fun SearchHint(text: String) {
    Text(
        text, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 4.dp),
        style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = HuangerTheme.colors.ink3,
    )
}

/** 一个都没搜到:说清楚搜了哪儿,别让人以为是功能坏了。 */
@Composable
internal fun SearchEmpty(query: String) {
    val c = HuangerTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 16.dp).testTag("history-search-empty"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(HuangerIcons.Search, null, Modifier.size(22.dp), tint = c.ink3)
        Text(stringResource(R.string.history_search_empty, query), style = ai.xianhuang.agent.ui.xh.XhType.Body14, color = c.ink2, textAlign = TextAlign.Center)
        Text(stringResource(R.string.history_search_empty_hint), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = c.ink3, textAlign = TextAlign.Center)
    }
}

/**
 * 跳转目标那一行的短暂高亮:[active] 变假时渐隐。0.7.0.1 起所有定位(搜索跳转、从晃儿通知或安排点进来)都用同一种样子:
 * 一条左右顶到屏幕边、没有圆角和描边的通栏色带。列表左右各有 [bleed] 的内边距,色带往两边各伸出这么多。
 * 上下:色带不按这一行的外边距画,而是按里面气泡可见部分(用 [jumpBubble] 标出来的那块)上下各伸出 [JumpBand.GAP]。
 * 各种消息的外边距不对称(用户气泡上下各 6,晃儿回答只有下面 4,跟进行上下各 8),这样超出的两截总是一样高,也不用按消息类型逐个补。
 * 色带只在绘制阶段画(drawBehind),不改排版;伸出这一行的部分画在上一行之上、下一行之下,GAP 小于最紧的相邻间距,不盖到相邻消息。
 * 里面没有标出气泡时(不该出现)退回整行。
 * [flash] 时脉冲 [FLASH_PULSES] 次(共约 [FLASH_MS] 毫秒)再停在淡底上;搜索跳转不脉冲,直接停在淡底上。
 * 关了动画([reduceMotion])时不闪,只静态高亮。
 */
@Composable
internal fun JumpHighlight(
    active: Boolean,
    reduceMotion: Boolean,
    flash: Boolean = false,
    bleed: Dp = 16.dp,
    content: @Composable () -> Unit,
) {
    val c = HuangerTheme.colors
    val alpha by animateFloatAsState(if (active) 1f else 0f, if (reduceMotion) snap() else tween(260), label = "jump-highlight")
    val pulse = remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(active, flash, reduceMotion) {
        if (!active || !flash || reduceMotion) { pulse.snapTo(0f); return@LaunchedEffect }
        repeat(FLASH_PULSES) {
            pulse.animateTo(1f, tween(FLASH_MS / FLASH_PULSES / 2))
            pulse.animateTo(0f, tween(FLASH_MS / FLASH_PULSES / 2))
        }
    }
    val p = pulse.value
    val band = c.accent.copy(alpha = (0.14f + 0.26f * p) * alpha)
    val sink = remember { JumpBubbleSink() }
    Box(
        Modifier.fillMaxWidth()
            .onGloballyPositioned { sink.row = it; sink.update() }
            .drawBehind {
                if (alpha <= 0f) return@drawBehind
                val side = bleed.toPx()
                val (t, b) = JumpBand.span(sink.bubble, size.height, JumpBand.GAP.toPx())
                drawRect(band, topLeft = Offset(-side, t), size = Size(size.width + side * 2, b - t))
            }
            .then(if (active) Modifier.testTag(if (flash) "jump-flash" else "jump-highlight") else Modifier),
    ) { CompositionLocalProvider(LocalJumpBubble provides sink) { content() } }
}

/** [JumpHighlight] 里气泡可见部分的位置(相对这一行),由 [jumpBubble] 报上来。 */
internal class JumpBubbleSink {
    var row: LayoutCoordinates? = null
    var me: LayoutCoordinates? = null
    var bubble by mutableStateOf<ClosedFloatingPointRange<Float>?>(null)

    /** 行和气泡谁先报位置都不一定,两边报上来时都算一遍。 */
    fun update() {
        val r = row?.takeIf { it.isAttached } ?: return
        val m = me?.takeIf { it.isAttached } ?: return
        val box = r.localBoundingBoxOf(m, clipBounds = false)
        val span = box.top..box.bottom
        if (bubble != span) bubble = span
    }
}

internal val LocalJumpBubble = compositionLocalOf<JumpBubbleSink?> { null }

/**
 * 标出消息气泡的可见部分(底色、描边那一块,不含外边距),给 [JumpHighlight] 定色带的上下沿;要放在气泡的底和内边距之前。
 * 不在 [JumpHighlight] 里时什么都不做。测试用语义属性 [JumpBubbleKey] 找它(不占 testTag,气泡自己的 testTag 照旧)。
 */
@Composable
internal fun Modifier.jumpBubble(): Modifier {
    val sink = LocalJumpBubble.current ?: return this
    return semantics { this[JumpBubbleKey] = Unit }.onGloballyPositioned { sink.me = it; sink.update() }
}

internal val JumpBubbleKey = androidx.compose.ui.semantics.SemanticsPropertyKey<Unit>("JumpBubble")

/**
 * 定位色带的上下沿:气泡可见部分上下各伸出 [GAP]。
 * GAP 取 3:量下来最紧的相邻间距是晃儿回答接晃儿回答(或接一块卡片气泡)的 4(见 FlashBandShotTest),3 留出 1 不贴上下一条。
 */
internal object JumpBand {
    val GAP = 3.dp

    /** 色带在这一行里的上下沿(像素,取整对齐像素,直角不发虚);[bubble] 为空时退回整行。 */
    fun span(bubble: ClosedFloatingPointRange<Float>?, rowHeight: Float, gap: Float): Pair<Float, Float> {
        val top = bubble?.start ?: 0f
        val bottom = bubble?.endInclusive ?: rowHeight
        val g = kotlin.math.round(gap)
        return (kotlin.math.round(top) - g) to (kotlin.math.round(bottom) + g)
    }
}

/** 定位闪烁:脉冲几次、一共多久(毫秒)。 */
internal const val FLASH_PULSES = 3
internal const val FLASH_MS = 1_200

/** 把 [text] 里出现在 [terms] 中的部分标成强调色;没有命中时原样返回。 */
internal fun highlighted(text: String, terms: List<String>, color: Color): AnnotatedString {
    val ranges = matchRanges(text, terms)
    if (ranges.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        ranges.forEach { addStyle(SpanStyle(color = color, fontWeight = FontWeight.Medium), it.first, it.last + 1) }
    }
}

/** [terms] 在 [text] 里所有出现的位置(不区分大小写),重叠或相接的合并。 */
internal fun matchRanges(text: String, terms: List<String>): List<IntRange> {
    if (text.isEmpty() || terms.isEmpty()) return emptyList()
    val found = ArrayList<IntRange>()
    for (term in terms) {
        if (term.isEmpty()) continue
        var from = 0
        while (from <= text.length - term.length) {
            val i = text.indexOf(term, from, ignoreCase = true)
            if (i < 0) break
            found += i until i + term.length
            from = i + term.length
        }
    }
    if (found.isEmpty()) return emptyList()
    found.sortBy { it.first }
    val merged = ArrayList<IntRange>(found.size)
    for (range in found) {
        val last = merged.lastOrNull()
        if (last != null && range.first <= last.last + 1) {
            merged[merged.lastIndex] = last.first..maxOf(last.last, range.last)
        } else {
            merged += range
        }
    }
    return merged
}

/**
 * 对话页里要高亮的那一行的 key:正文是 `body-<eventId>`(用户的话、晃儿的话、跟进那一行、带卡片的气泡都是这一种);
 * [ChatFocus.ROW] 开头的是正文以外的行(一轮的结果/卡片那一行),在 [rowKeys] 里才算数。不在了为 null。
 */
internal fun jumpKey(shownEventIds: Collection<String>, jump: ChatJump?, rowKeys: Collection<Any?> = emptyList()): String? {
    val id = jump?.eventId ?: return null
    if (id.startsWith(ChatFocus.ROW)) return id.removePrefix(ChatFocus.ROW).takeIf { it in rowKeys }
    return id.takeIf { it in shownEventIds }?.let { "body-$it" }
}

/**
 * 定位后让那一行居中要再滚多少(像素,正数往下):行中心对到视口中线;行比视口高时顶边对齐(返回让顶边到视口上沿的量)。
 * [offset] 是行顶相对视口起点的位置(LazyListItemInfo.offset),视口为 [start, end)。
 */
internal fun jumpCenterShift(offset: Int, size: Int, start: Int, end: Int): Int {
    val viewport = end - start
    if (viewport <= 0) return 0
    if (size >= viewport) return offset - start
    return offset + size / 2 - (start + viewport / 2)
}

/** 对话页此刻要高亮的行 key、闪不闪、关没关动画;正文以外的行(一轮的结果那一行)用 [JumpRow] 读它。 */
internal data class JumpTarget(val key: String?, val flash: Boolean, val reduceMotion: Boolean)
internal val LocalJumpTarget = compositionLocalOf { JumpTarget(null, false, false) }

/** 正文以外的一行(key = [key])套上同一种定位高亮;不是目标时原样画。 */
@Composable
internal fun JumpRow(key: String, content: @Composable () -> Unit) {
    val t = LocalJumpTarget.current
    JumpHighlight(t.key == key, t.reduceMotion, flash = t.flash, content = content)
}

/** 跳转目标行高亮停留多久(毫秒)。 */
internal const val JUMP_HIGHLIGHT_MS = 1_800L

/**
 * 对话页这一次排出来的行 key,按 LazyColumn 里的顺序。行是按时间合起来的几种(正文、提问卡、每轮剩下的卡),
 * 另数一遍很容易和真画出来的对不上,所以直接在排的时候记下来(见 [recording]),跳转按它找下标。
 */
internal class RowKeyLog {
    @Volatile var keys: List<Any?> = emptyList()
        private set

    /** 包一层 [scope]:每加一行就记下它的 key;[block] 排完后整份换上。 */
    fun recording(scope: androidx.compose.foundation.lazy.LazyListScope, block: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
        val log = ArrayList<Any?>()
        Recording(scope, log).block()
        keys = log
    }

    private class Recording(
        private val d: androidx.compose.foundation.lazy.LazyListScope,
        private val log: MutableList<Any?>,
    ) : androidx.compose.foundation.lazy.LazyListScope by d {
        override fun item(key: Any?, contentType: Any?, content: @Composable androidx.compose.foundation.lazy.LazyItemScope.() -> Unit) {
            log += key
            d.item(key, contentType, content)
        }

        override fun items(
            count: Int,
            key: ((index: Int) -> Any)?,
            contentType: (index: Int) -> Any?,
            itemContent: @Composable androidx.compose.foundation.lazy.LazyItemScope.(index: Int) -> Unit,
        ) {
            repeat(count) { log += key?.invoke(it) }
            d.items(count, key, contentType, itemContent)
        }
    }
}

private val SearchText = ai.xianhuang.agent.ui.xh.XhType.Body13
