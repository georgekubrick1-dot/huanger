package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.chat.ConversationSummary
import ai.xianhuang.agent.ui.theme.HuangerIcons
import androidx.compose.ui.draw.drawWithContent
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize

/** 历史记录里的一个话题:属于对话 [conversationId],从第 [start] 轮开始;[active] 是最后聊到它的时间。 */
data class TopicRow(
    val conversationId: String,
    val start: Int,
    val title: String,
    val active: Long,
    val pinned: Boolean,
    val running: Boolean,
    val current: Boolean,
    /** 归档的时间(整段对话的);没归档为 null。 */
    val archivedAt: Long? = null,
    /** 已经存进对话列表(有对话文件);还没说过话的草稿、刚开还没存的为 false,不能归档。 */
    val saved: Boolean = true,
) {
    val archived: Boolean get() = archivedAt != null
}

/**
 * 把对话拆成话题列出来:用户看到的是话题,不是对话。一个对话里每个话题一行,
 * 话题的「最后聊到」= 下一个话题开始的时间,最后一个话题是对话的最后改动时间。置顶的在前,其余按最后聊到排。
 */
fun topicRows(all: List<ConversationSummary>, store: ConversationStore, running: Set<String>, currentId: String?): List<TopicRow> =
    topicRows(all, { id -> runCatching { store.topics(id) }.getOrDefault(emptyList()) }, running, currentId,
        { id -> runCatching { store.topicActive(id) }.getOrDefault(emptyMap()) })

/**
 * 同上,话题由 [topicsOf] 给(历史记录在后台先读好,主线程上不碰存储)。
 * [activeOf] 是每个话题(起始轮号)最后一轮的时间(0.7.2.3:可以回到旧话题,按归属算);没有的按下一个话题开始的时间推。
 */
fun topicRows(
    all: List<ConversationSummary>, topicsOf: (String) -> List<ai.xianhuang.agent.chat.Topic>, running: Set<String>, currentId: String?,
    activeOf: (String) -> Map<Int, Long> = { emptyMap() },
): List<TopicRow> =
    all.flatMap { s ->
        val topics = topicsOf(s.id)
            .ifEmpty { listOf(ai.xianhuang.agent.chat.Topic(0, s.title, 0)) }
        val recorded = if (topics.size > 1) activeOf(s.id) else emptyMap()
        topics.mapIndexed { i, t ->
            val last = i == topics.lastIndex
            val inferred = if (last) s.updatedAt else topics[i + 1].at.takeIf { it > 0 } ?: s.updatedAt
            val active = recorded[t.start]?.takeIf { it > 0 } ?: inferred
            TopicRow(
                s.id, t.start, ChatCopy.plainTitle(t.title.ifBlank { s.title }), active,
                pinned = last && s.pinnedAt != null, running = last && (s.id in running || s.running), current = last && s.id == currentId,
                archivedAt = s.archivedAt, saved = s.updatedAt != 0L,
            )
        }
    }.sortedWith(compareByDescending<TopicRow> { it.running }.thenByDescending { it.pinned }.thenByDescending { it.active })

/**
 * 多选时列出的行:每个对话只留一行(它最后一个话题,和长按菜单管的是同一个对话),选的是整段对话。
 */
fun selectableRows(rows: List<TopicRow>): List<TopicRow> {
    val last = rows.groupBy { it.conversationId }.mapValues { (_, r) -> r.maxOf { it.start } }
    return rows.filter { it.start == last[it.conversationId] }
}

/** 多选里「全选」选得到的对话:在跑任务的不能选(先停掉任务再删)。 */
fun selectableIds(rows: List<TopicRow>): Set<String> = selectableRows(rows).filter { !it.running }.map { it.conversationId }.toSet()

// ---------- 对话归档(移植自上游 Mika 04ba127d3…615e4f8c9;我们的历史记录按话题列,归档按整段对话) ----------

/** 普通列表和归档视图各列哪些行:没归档的(和此刻在看的那段)在普通列表,其余归档的进归档视图。 */
fun splitArchived(rows: List<TopicRow>): Pair<List<TopicRow>, List<TopicRow>> =
    rows.partition { !it.archived || it.current }.let { (active, archived) ->
        active to archived.sortedByDescending { it.archivedAt ?: 0L }
    }

/** 能不能左滑归档:整段对话的最后一个话题那行,存过、没在跑、没归档的才行;草稿和正在跑任务的不能滑。 */
fun canSwipeArchive(row: TopicRow, lastStart: Int): Boolean =
    row.start == lastStart && row.saved && !row.running && !row.archived

/** 一次批量归档的结果:归档了几个、几个因为在跑任务或是当前对话没动。 */
data class ArchiveBatch(val archived: Int, val skipped: Int)

/** 刚归档的那一条:底部给几秒钟的「撤销」。 */
data class ArchiveUndo(val id: String, val title: String)

/** 归档视图里的时间段:本周归档的、本月早些时候的、更早的。 */
enum class ArchivePeriod { ThisWeek, ThisMonth, Earlier }

/** 归档的时间落在哪一段:本周(周一起算)、本月早些时候、更早。 */
fun archivePeriod(at: Long, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): ArchivePeriod {
    val day = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val weekStart = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
    return when {
        !day.isBefore(weekStart) -> ArchivePeriod.ThisWeek
        day.year == today.year && day.month == today.month -> ArchivePeriod.ThisMonth
        else -> ArchivePeriod.Earlier
    }
}

/** 归档视图按时间段分组(每段对话只列最后一个话题那一行);没记归档时间的归到「更早」。空组不出现。 */
fun archiveGroups(rows: List<TopicRow>, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): List<Pair<ArchivePeriod, List<TopicRow>>> {
    val list = selectableRows(rows)
    return ArchivePeriod.entries.mapNotNull { period ->
        val group = list.filter { (it.archivedAt?.let { at -> archivePeriod(at, now, zone) } ?: ArchivePeriod.Earlier) == period }
        if (group.isEmpty()) null else period to group
    }
}

/** 「归档于 3 天前」;当天归档的说「今天归档」。 */
fun archivedAgo(at: Long, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    val day = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val days = (today.toEpochDay() - day.toEpochDay()).coerceAtLeast(0L).toInt()
    return if (days == 0) ai.xianhuang.agent.i18n.tr(R.string.drawer_archived_today)
    else ai.xianhuang.agent.i18n.trPlural(R.plurals.drawer_archived_days_ago, days, days)
}

/** 搜索按归档状态筛的候选行:全部时普通的和归档的都搜。 */
fun searchPool(active: List<TopicRow>, archived: List<TopicRow>, filter: SearchArchiveFilter): List<TopicRow> = when (filter) {
    SearchArchiveFilter.All -> active + archived
    SearchArchiveFilter.Active -> active.filter { !it.archived }
    SearchArchiveFilter.Archived -> archived + active.filter { it.archived }
}

/**
 * 右边的历史记录:按话题列,标题栏右侧是「新对话」(不带之前的聊天内容重新开始;摆法见 [NewChatLook])。
 * 点一个话题回到那段对话;长按最后一个话题对整段对话置顶、改名、删除,或进入多选。
 * [selected] 不为 null 时是多选:每个对话一行带勾选框,点一行勾选 / 取消;顶上「全选」「取消」,底下「删除(N)」。
 * 在跑任务的对话不能勾(灰掉,写着先停掉任务)。「新对话」只在普通模式出现,多选模式隐藏。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HistoryPanel(
    rows: List<TopicRow>,
    canSwitch: Boolean,
    onNew: () -> Unit,
    onOpen: (TopicRow) -> Unit,
    onActions: (TopicRow, Rect) -> Unit,
    modifier: Modifier = Modifier,
    selected: Set<String>? = null,
    onToggle: (String) -> Unit = {},
    onSelectAll: () -> Unit = {},
    onExitSelect: () -> Unit = {},
    onDeleteSelected: () -> Unit = {},
    /** 搜索框里的字;非空时列表换成搜索结果。 */
    query: String = "",
    onQueryChange: (String) -> Unit = {},
    /** 当前查询的结果;还没开始搜为 null。 */
    search: HistorySearch? = null,
    /** 点一条搜索结果:打开那个对话,正文命中时跳到那条消息。 */
    onOpenResult: (SearchRow) -> Unit = {},
    newChatLook: NewChatLook = NewChatLook.Header,
    /** 归档了的对话(见 [splitArchived]);有的时候列表末尾出「已归档 N」入口。 */
    archivedRows: List<TopicRow> = emptyList(),
    /** 归档视图:列表换成归档了的对话。 */
    archivedView: Boolean = false,
    onOpenArchive: () -> Unit = {},
    onExitArchive: () -> Unit = {},
    /** 往左滑一行归档整段对话。 */
    onArchiveSwipe: (TopicRow) -> Unit = {},
    /** 多选后批量归档(普通列表)/ 取消归档(归档视图)。 */
    onArchiveSelected: () -> Unit = {},
    onUnarchiveSelected: () -> Unit = {},
    archiveUndo: ArchiveUndo? = null,
    onUndoArchive: () -> Unit = {},
    archiveBatch: ArchiveBatch? = null,
    searchFilter: SearchArchiveFilter = SearchArchiveFilter.All,
    onSearchFilterChange: (SearchArchiveFilter) -> Unit = {},
) {
    // 和左边侧栏同一套配色、宽度、圆角(0.6.18):里面的搜索框、行、底栏都从换过的主题色取
    val pal = drawerPalette()
    val themed = HuangerTheme.colors.inDrawer(pal)
    androidx.compose.runtime.CompositionLocalProvider(ai.xianhuang.agent.ui.theme.LocalHuangerColors provides themed) {
    val c = HuangerTheme.colors
    val shape = DrawerSheet.EndShape
    val pool = if (archivedView) archivedRows else rows
    Column(
        modifier.fillMaxHeight().widthIn(max = DrawerSheet.Width).fillMaxWidth()
            .clip(shape).background(c.bg, shape)
            .drawBehind { drawHuangDecor(pal.brand) }
            .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.navigationBars))
            .testTag("history-drawer"),
    ) {
        if (selected != null) {
            androidx.activity.compose.BackHandler(onBack = onExitSelect)
            val all = selectableIds(pool)
            val allOn = all.isNotEmpty() && selected.containsAll(all)
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp).testTag("history-select-bar"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.history_selected, selected.size), Modifier.weight(1f).testTag("history-selected-count"),
                    style = HuangerType.Title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                androidx.compose.material3.TextButton(onClick = onSelectAll, Modifier.testTag("history-select-all"), enabled = all.isNotEmpty()) {
                    Text(stringResource(if (allOn) R.string.history_select_none else R.string.history_select_all), color = c.accent)
                }
                androidx.compose.material3.TextButton(onClick = onExitSelect, Modifier.testTag("history-select-exit")) {
                    Text(stringResource(R.string.cancel), color = c.ink2)
                }
            }
            val now = remember(pool) { System.currentTimeMillis() }
            val list = remember(pool) { selectableRows(pool) }
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(list, key = { it.conversationId }) { row ->
                    val on = row.conversationId in selected
                    Row(
                        Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(NavShape)
                            .then(if (on) Modifier.background(c.accentSoft, NavShape) else Modifier)
                            .combinedClickable(enabled = !row.running, role = Role.Checkbox, onClick = { onToggle(row.conversationId) })
                            .alpha(if (row.running) 0.45f else 1f)
                            .padding(horizontal = 12.dp, vertical = 11.dp)
                            .testTag("history-select-row"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier.size(20.dp).clip(CircleShape)
                                .background(if (on) c.accent else c.greySoft, CircleShape).testTag("history-check"),
                            contentAlignment = Alignment.Center,
                        ) { if (on) Icon(HuangerIcons.Check, null, Modifier.size(14.dp), tint = c.onAccent) }
                        if (row.pinned) Icon(HuangerIcons.Pin, null, Modifier.size(14.dp), tint = c.ink3)
                        Column(Modifier.weight(1f)) {
                            Text(row.title, style = HuangerType.Body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (row.running) Text(stringResource(R.string.history_select_running), style = HuangerType.Hint, color = c.ink3, maxLines = 1)
                        }
                        Text(conversationTime(row.active, now), style = HuangerType.Hint, color = c.ink3, maxLines = 1)
                    }
                }
                item("end") { Box(Modifier.height(12.dp)) }
            }
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // 普通列表多一个「归档」,归档视图里换成「取消归档」
                androidx.compose.material3.TextButton(
                    onClick = if (archivedView) onUnarchiveSelected else onArchiveSelected, enabled = selected.isNotEmpty(),
                    modifier = Modifier.weight(1f).testTag(if (archivedView) "history-unarchive-selected" else "history-archive-selected"),
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                        containerColor = c.greySoft, contentColor = c.ink, disabledContainerColor = c.greySoft, disabledContentColor = c.ink3,
                    ),
                ) { Text(stringResource(if (archivedView) R.string.drawer_unarchive else R.string.drawer_archive), maxLines = 1) }
                androidx.compose.material3.TextButton(
                    onClick = onDeleteSelected, enabled = selected.isNotEmpty(),
                    modifier = Modifier.weight(1f).testTag("history-delete-selected"),
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                        containerColor = c.bad, contentColor = c.onAccent, disabledContainerColor = c.greySoft, disabledContentColor = c.ink3,
                    ),
                ) { Text(stringResource(R.string.history_delete_selected, selected.size), maxLines = 1) }
            }
            return@Column
        }
        if (archivedView) {
            androidx.activity.compose.BackHandler(onBack = onExitArchive)
            ArchiveHeader(selectableRows(archivedRows).size, onExitArchive)
            val now = remember(archivedRows) { System.currentTimeMillis() }
            val groups = remember(archivedRows) { archiveGroups(archivedRows, now) }
            val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
            LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("history-archive-list")) {
                if (groups.isEmpty()) item("archive-empty") {
                    Text(stringResource(R.string.drawer_archive_empty), Modifier.fillMaxWidth().padding(24.dp), style = HuangerType.Hint, color = c.ink3)
                }
                groups.forEach { (period, list) ->
                    item("h-archive-${period.name}") {
                        Text(archivePeriodLabel(period), Modifier.padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 4.dp), style = HuangerType.Hint, color = c.ink3)
                    }
                    items(list, key = { "a-${it.conversationId}" }) { row ->
                        val bounds = remember { androidx.compose.runtime.mutableStateOf(Rect.Zero) }
                        Row(
                            Modifier.padding(horizontal = 12.dp).fillMaxWidth()
                                .onGloballyPositioned { bounds.value = Rect(it.positionInWindow(), it.size.toSize()) }
                                .clip(NavShape)
                                .combinedClickable(
                                    onClick = { if (canSwitch) onOpen(row) },
                                    onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onActions(row, bounds.value) },
                                )
                                .alpha(if (canSwitch) 1f else 0.45f)
                                .padding(horizontal = 12.dp, vertical = 11.dp)
                                .testTag("archived-row"),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Text(row.title, Modifier.weight(1f), style = HuangerType.Body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(row.archivedAt?.let { archivedAgo(it, now) } ?: conversationTime(row.active, now), style = HuangerType.Hint, color = c.ink3, maxLines = 1)
                        }
                    }
                }
                item("end") { Box(Modifier.height(12.dp)) }
            }
            return@Column
        }
        if (newChatLook == NewChatLook.Header) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.history_title), Modifier.weight(1f), style = HuangerType.Title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                NewChatButton(canSwitch, onNew, NewChatLook.Header)
            }
        } else {
            Text(stringResource(R.string.history_title), Modifier.padding(start = 20.dp, top = 18.dp, bottom = 10.dp), style = HuangerType.Title, color = c.ink)
        }
        // 有对话可搜时才显示搜索框(移植自上游 Mika #459:搜标题、话题名和对话页上显示的正文)
        if (rows.isNotEmpty() || archivedRows.isNotEmpty() || query.isNotEmpty()) HistorySearchField(query, onQueryChange, Modifier.padding(bottom = 6.dp))
        if (query.isNotBlank()) {
            // 有归档的对话时才给筛选:全部 / 未归档 / 已归档
            if (archivedRows.isNotEmpty() || searchFilter != SearchArchiveFilter.All) SearchArchiveFilterRow(searchFilter, onSearchFilterChange)
            val terms = remember(query) { ai.xianhuang.agent.chat.ConversationSearch.termsOf(query) }
            LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("history-search-results")) {
                item("h-search") {
                    Text(
                        stringResource(R.string.history_search_results), Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 6.dp),
                        style = HuangerType.Hint, color = c.ink3,
                    )
                }
                if (!canSwitch) item("search-busy") { SearchHint(stringResource(R.string.drawer_busy)) }
                // 扫正文期间一直提示;名字命中已经列出来时也提示,表示结果还会补全
                if (search?.searching != false) item("searching") { SearchHint(stringResource(R.string.history_searching)) }
                items(search?.rows.orEmpty(), key = { "s-${it.conversationId}" }) { row ->
                    SearchResultRow(row, terms, enabled = canSwitch || row.current || row.running, onOpenResult)
                }
                if (search != null && !search.searching && search.rows.isEmpty()) item("search-empty") { SearchEmpty(query.trim()) }
                if (search?.truncated == true) {
                    item("search-more") { SearchHint(stringResource(R.string.history_search_truncated, ai.xianhuang.agent.chat.ConversationSearch.MAX_HITS)) }
                }
                item("end") { Box(Modifier.height(12.dp)) }
            }
            return@Column
        }
        if (rows.isEmpty() && archivedRows.isEmpty()) {
            Text(stringResource(R.string.history_empty), Modifier.padding(24.dp), style = HuangerType.Hint, color = c.ink3)
        }
        val lastStart = remember(rows) { rows.groupBy { it.conversationId }.mapValues { (_, r) -> r.maxOf { it.start } } }
        val now = remember(rows) { System.currentTimeMillis() }
        val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
        // 新话题排在最上面:列表默认按第一个可见行的 key 保持位置,新行会被挤到屏幕外;最上面一行变了就回到顶部
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        val top = rows.firstOrNull()?.let { "${it.conversationId}#${it.start}" }
        androidx.compose.runtime.LaunchedEffect(top) { listState.scrollToItem(0) }
        Box(Modifier.fillMaxWidth().weight(1f)) {
        // 底部悬浮的样式:列表底部留出按钮高度 + 上下边距,最后一行不被挡;按钮放在标题栏时不留
        val floating = newChatLook != NewChatLook.Header
        LazyColumn(
            Modifier.fillMaxSize(), state = listState,
            contentPadding = PaddingValues(bottom = if (floating) NewButtonHeight + NewButtonMargin * 2 else 0.dp),
        ) {
            items(rows, key = { "${it.conversationId}#${it.start}" }) { row ->
                // 归档一行后下面的话题明显地往上补位(0.7.0.3);减少动画时直接到位
                val motion = if (HuangerTheme.reduceMotion) Modifier else Modifier.animateItem(
                    fadeInSpec = tween(ArchiveSwipe.SETTLE_MS),
                    placementSpec = androidx.compose.animation.core.spring(
                        dampingRatio = androidx.compose.animation.core.Spring.DampingRatioLowBouncy,
                        stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                    ),
                    fadeOutSpec = tween(ArchiveSwipe.SETTLE_MS),
                )
                SwipeToArchive(enabled = canSwipeArchive(row, lastStart[row.conversationId] ?: row.start), onArchive = { onArchiveSwipe(row) }, modifier = motion) {
                val bounds = remember { androidx.compose.runtime.mutableStateOf(Rect.Zero) }
                val enabled = canSwitch || row.current
                Row(
                    Modifier.padding(horizontal = 12.dp).fillMaxWidth()
                        .onGloballyPositioned { bounds.value = Rect(it.positionInWindow(), it.size.toSize()) }
                        // 侧滑时前景要遮住底下的归档按钮,不能让它透过标题和时间(上游 615e4f8c9)
                        .background(c.bg, NavShape)
                        .clip(NavShape)
                        .then(if (row.current) Modifier.background(c.greySoft, NavShape) else Modifier)
                        .combinedClickable(
                            onClick = { if (enabled) onOpen(row) },
                            // 识别出长按的那一刻就振一下、出菜单(不等松手)
                            onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onActions(row, bounds.value) },
                        )
                        .alpha(if (enabled) 1f else 0.45f)
                        .padding(horizontal = 12.dp, vertical = 11.dp)
                        .testTag("topic-row"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    if (row.running) Box(Modifier.size(7.dp).background(c.accent, CircleShape))
                    if (row.pinned) Icon(HuangerIcons.Pin, null, Modifier.size(14.dp), tint = c.ink3)
                    Text(row.title, Modifier.weight(1f), style = HuangerType.Body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // 进行中的写明「进行中」(新对话里第一个任务还在跑时也在这里,0.6.14 S12)
                    if (row.running) Text(stringResource(R.string.drawer_running), Modifier.testTag("topic-running"), style = HuangerType.Hint, color = c.accent, maxLines = 1)
                    else Text(conversationTime(row.active, now), style = HuangerType.Hint, color = c.ink3, maxLines = 1)
                }
                }
            }
            if (archivedRows.isNotEmpty()) item("archive-entry") { ArchiveEntry(selectableRows(archivedRows).size, onOpenArchive) }
            item("end") { Box(Modifier.height(12.dp)) }
        }
        if (floating) {
            // 列表底部渐隐到页面底色,按钮下面不透出半行字(0.6.16)
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(NewButtonHeight + NewButtonMargin * 2 + NewFadeExtra)
                    .background(Brush.verticalGradient(0f to c.bg.copy(alpha = 0f), 0.45f to c.bg.copy(alpha = 0.92f), 1f to c.bg)),
            )
            NewChatButton(
                canSwitch, onNew, newChatLook,
                Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = NewButtonMargin),
            )
        }
        }
        archiveBatch?.let { ArchiveStatusBar(it) }
        archiveUndo?.let { ArchiveUndoBar(it, onUndoArchive) }
    }
    }
}

/** 分组标题:本周 / 本月 / 更早。 */
@Composable
private fun archivePeriodLabel(period: ArchivePeriod): String = stringResource(
    when (period) {
        ArchivePeriod.ThisWeek -> R.string.drawer_archive_this_week
        ArchivePeriod.ThisMonth -> R.string.drawer_archive_this_month
        ArchivePeriod.Earlier -> R.string.drawer_archive_earlier
    },
)

/**
 * 往开始边(LTR 往左)滑归档,判法见 [ArchiveSwipe]:滑过行宽约 40%(或快甩且过了 25%)松手才归档,越过那条线振一下;没到就弹回。
 * 往结束边(LTR 往右)这一行不接,交给抽屉的跟手关:抽屉开着时在行上右滑也是收起。
 * 归档时这一行滑出去,列表拿走它、下面的补位(见 animateItem);归档没成(比如刚开始跑任务)过一会儿弹回。[enabled] 为假时就是普通一行。
 */
@Composable
private fun SwipeToArchive(enabled: Boolean, onArchive: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (!enabled) { Box(modifier) { content() }; return }
    val c = HuangerTheme.colors
    val reduceMotion = HuangerTheme.reduceMotion
    val latest = androidx.compose.runtime.rememberUpdatedState(onArchive)
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // 往归档方向滑了多少像素(≥ 0)
    val shift = remember { androidx.compose.animation.core.Animatable(0f) }
    val width = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    fun settle(to: Float, then: (suspend () -> Unit)? = null) = scope.launch {
        if (reduceMotion) shift.snapTo(to) else shift.animateTo(to, tween(ArchiveSwipe.SETTLE_MS, easing = ai.xianhuang.agent.ui.theme.HuangerMotion.Decelerate))
        then?.invoke()
    }
    Box(
        modifier.fillMaxWidth()
            .onSizeChanged { width.floatValue = it.width.toFloat() }
            .pointerInput(rtl, reduceMotion) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val slop = viewConfiguration.touchSlop
                    var tx = 0f
                    var ty = 0f
                    var claimed = false
                    var pos = shift.value
                    val vt = FlingTracker()
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        val d = ch.positionChange()
                        if (!claimed) {
                            // 别人(列表上下滚)先吃了这一下,不归这一行
                            if (ch.isConsumed) return@awaitEachGesture
                            tx += d.x; ty += d.y
                            if (abs(tx) > slop && abs(tx) >= abs(ty)) {
                                // 往结束边(LTR 往右)是收起抽屉:不吃,交给抽屉的跟手关
                                if (!ArchiveSwipe.claims(tx, rtl)) return@awaitEachGesture
                                claimed = true
                                vt.add(ch.previousUptimeMillis, pos)
                            } else if (abs(ty) > slop) return@awaitEachGesture
                            else continue
                        }
                        ch.consume()
                        val w = width.floatValue
                        val before = ArchiveSwipe.fraction(pos, w)
                        pos = (pos + ArchiveSwipe.towardStart(d.x, rtl)).coerceIn(0f, w.coerceAtLeast(0f))
                        if (ArchiveSwipe.crossed(before, ArchiveSwipe.fraction(pos, w))) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        vt.add(ch.uptimeMillis, pos)
                        val now = pos
                        scope.launch { shift.snapTo(now) }
                    }
                    if (!claimed) return@awaitEachGesture
                    val w = width.floatValue
                    val v = if (w > 0f) vt.velocity(vt.lastTime) / w else 0f
                    if (ArchiveSwipe.archives(ArchiveSwipe.fraction(pos, w), v)) settle(w) {
                        latest.value()
                        // 列表会拿走这一行(协程跟着取消);还在(归档没成)就弹回
                        kotlinx.coroutines.delay(ARCHIVE_BOUNCE_BACK_MS)
                        settle(0f)
                    } else settle(0f)
                }
            },
    ) {
        val armed = ArchiveSwipe.armed(ArchiveSwipe.fraction(shift.value, width.floatValue))
        if (shift.value > 0f) {
            Box(
                Modifier.matchParentSize().padding(horizontal = 12.dp).clip(NavShape).background(if (armed) c.accent.copy(alpha = 0.22f) else c.accentSoft)
                    .padding(horizontal = 20.dp).testTag("topic-archive-swipe"),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(HuangerIcons.Archive, null, Modifier.size(16.dp), tint = c.accent)
                    Text(stringResource(R.string.drawer_archive), style = HuangerType.Hint, color = c.accent)
                }
            }
        }
        Box(Modifier.graphicsLayer { translationX = if (rtl) shift.value else -shift.value }) { content() }
    }
}

/** 滑出去归档后这么久这一行还在(归档没成),弹回原位。 */
private const val ARCHIVE_BOUNCE_BACK_MS = 800L

/** 归档视图顶上的一行:返回普通列表,右边写着收起来了几条。 */
@Composable
private fun ArchiveHeader(count: Int, onBack: () -> Unit) {
    val c = HuangerTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(NavShape).clickable(role = Role.Button, onClick = onBack)
            .padding(start = 8.dp, end = 12.dp, top = 10.dp, bottom = 6.dp).testTag("history-archive-back"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(HuangerIcons.Back, null, Modifier.size(16.dp), tint = c.ink2)
        Text(stringResource(R.string.drawer_archived), Modifier.weight(1f), style = HuangerType.Body, color = c.ink2)
        if (count > 0) Text(stringResource(R.string.drawer_archived_count, count), style = HuangerType.Hint, color = c.ink3, maxLines = 1)
    }
}

/** 列表末尾的「已归档」入口:进去看收起来的对话。 */
@Composable
private fun ArchiveEntry(count: Int, onClick: () -> Unit) {
    val c = HuangerTheme.colors
    Row(
        Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp).fillMaxWidth().clip(NavShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp).testTag("history-archive"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(HuangerIcons.Archive, null, Modifier.size(16.dp), tint = c.ink3)
        Text(stringResource(R.string.drawer_archived), Modifier.weight(1f), style = HuangerType.Body, color = c.ink2, maxLines = 1)
        Text("$count", Modifier.testTag("history-archive-count"), style = HuangerType.Hint, color = c.ink3, maxLines = 1)
    }
}

/** 批量归档的结果:归档了几个;有因为在跑任务或是当前对话没动的,照实说几个没归档。 */
@Composable
private fun ArchiveStatusBar(batch: ArchiveBatch) {
    val c = HuangerTheme.colors
    val text = when {
        batch.archived <= 0 -> ai.xianhuang.agent.i18n.trPlural(R.plurals.drawer_archive_many_skipped, batch.skipped, batch.skipped)
        batch.skipped <= 0 -> ai.xianhuang.agent.i18n.trPlural(R.plurals.drawer_archive_many_done, batch.archived, batch.archived)
        else -> ai.xianhuang.agent.i18n.trPlural(R.plurals.drawer_archive_many_done, batch.archived, batch.archived) + " · " +
            ai.xianhuang.agent.i18n.trPlural(R.plurals.drawer_archive_many_skipped, batch.skipped, batch.skipped)
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp).testTag("history-archive-status"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(HuangerIcons.Archive, null, Modifier.size(14.dp), tint = if (batch.archived > 0) c.ok else c.ink3)
        Text(text, style = HuangerType.Hint, color = c.ink2, maxLines = 2)
    }
}

/** 刚归档一条:底部写清收起了哪个对话,几秒内可以撤销。 */
@Composable
private fun ArchiveUndoBar(undo: ArchiveUndo, onUndo: () -> Unit) {
    val c = HuangerTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 2.dp, bottom = 2.dp).testTag("history-archive-undo"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(HuangerIcons.Archive, null, Modifier.size(14.dp), tint = c.ink3)
        Text(stringResource(R.string.drawer_archive_done, undo.title), Modifier.weight(1f), style = HuangerType.Hint, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        androidx.compose.material3.TextButton(onClick = onUndo, modifier = Modifier.testTag("history-archive-undo-action")) {
            Text(stringResource(R.string.undo), color = c.accent)
        }
    }
}

/**
 * 「新对话」入口的三种摆法(0.6.16 重做)。App 里用 [Header];
 * 另外两种只留给截图对比用例出图。
 */
enum class NewChatLook {
    /** 标题栏右侧的小按钮(Figma 02 · Components「按钮 / 主要 / 中」:浅 #FBEBE2 底 + 白边 + #714020 字,深 #4B3329 底 + #795B49 边)。 */
    Header,
    /** 底部居中的白卡胶囊:细描边 + 中性软阴影,主色只用在加号上。 */
    Pill,
    /** 底部整条,但用设计稿的主要按钮(实色、无渐变、无彩色投影),列表底部渐隐。 */
    Solid,
}

/** 底部两种摆法的按钮高度;列表底部按它加上下边距留空。 */
private val NewButtonHeight = 44.dp
private val NewButtonMargin = 12.dp
/** 渐隐带比按钮区再往上多盖的一段。 */
private val NewFadeExtra = 20.dp

/** 设计稿主要按钮的取色(和对话页 [ChatPalette] 的 primaryButton 同一套)。 */
private data class NewChatColors(val fill: Color, val edge: Color, val label: Color, val icon: Color)

@Composable
private fun newChatColors(look: NewChatLook): NewChatColors {
    val dark = HuangerTheme.colors.isDark
    val chat = ChatPalette.current
    val drawer = drawerPalette()
    return when (look) {
        NewChatLook.Header, NewChatLook.Solid -> NewChatColors(chat.primaryButton, chat.primaryButtonEdge, chat.primaryButtonText, chat.primaryButtonText)
        NewChatLook.Pill -> NewChatColors(
            fill = if (dark) drawer.card else Color.White,
            edge = if (dark) Color(0xFF555555) else drawer.divider,
            label = drawer.textPrimary,
            icon = drawer.brand,
        )
    }
}

/**
 * 「新对话」:三种摆法共用的按钮。按下缩到 0.97、压暗一点并轻振一下(系统关了动画时直接到位);
 * 不能切换时按设计稿不可点击态半透明(48%),下面先垫一层页面底色,不透出列表的字。
 * 标题栏那种看上去 30 高(大字号时跟着长高),点按区域不小于 44。
 */
@Composable
private fun NewChatButton(canSwitch: Boolean, onNew: () -> Unit, look: NewChatLook, modifier: Modifier = Modifier) {
    val c = HuangerTheme.colors
    val col = newChatColors(look)
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    androidx.compose.runtime.LaunchedEffect(pressed) {
        if (pressed && canSwitch) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
    }
    val spec: AnimationSpec<Float> = if (HuangerTheme.reduceMotion) snap() else tween(120)
    val down = pressed && canSwitch
    val scale by animateFloatAsState(if (down) 0.97f else 1f, spec, label = "newScale")
    val dim by animateFloatAsState(if (down) 0.06f else 0f, spec, label = "newDim")
    val header = look == NewChatLook.Header
    val shape: androidx.compose.ui.graphics.Shape = if (look == NewChatLook.Pill) CircleShape else ChatShapes.Button
    val face = Modifier
        .then(if (canSwitch) Modifier else Modifier.background(c.bg, shape))
        .graphicsLayer { scaleX = scale; scaleY = scale; alpha = if (canSwitch) 1f else 0.48f }
        .then(
            if (look == NewChatLook.Pill && !c.isDark) {
                Modifier.shadow(6.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = 0.10f), spotColor = Color.Black.copy(alpha = 0.12f))
            } else Modifier,
        )
        .clip(shape).background(col.fill, shape)
        .border(if (look == NewChatLook.Pill) 0.5.dp else 0.65.dp, col.edge, shape)
        .drawWithContent { drawContent(); if (dim > 0f) drawRect(Color.Black.copy(alpha = dim)) }
    val click = Modifier
        .clickable(interactionSource = press, indication = null, enabled = canSwitch, role = Role.Button, onClick = onNew)
        .testTag("history-new")
    if (header) {
        Box(modifier.then(click).heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
            Row(
                face.heightIn(min = 30.dp).padding(start = 10.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(HuangerIcons.Plus, null, Modifier.size(16.dp), tint = col.icon)
                Text(stringResource(R.string.history_new_topic), style = ChatText.Button.copy(fontSize = 13.sp, lineHeight = 1.5.em), color = col.label, maxLines = 1)
            }
        }
        return
    }
    Row(
        modifier.then(if (look == NewChatLook.Solid) Modifier.fillMaxWidth() else Modifier)
            .heightIn(min = NewButtonHeight).then(face).then(click)
            .padding(horizontal = if (look == NewChatLook.Pill) 22.dp else 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        Icon(HuangerIcons.Plus, null, Modifier.size(18.dp), tint = col.icon)
        Text(
            stringResource(R.string.history_new_topic), style = HuangerType.Label.copy(fontSize = 15.sp, lineHeight = 1.45.em),
            color = col.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
