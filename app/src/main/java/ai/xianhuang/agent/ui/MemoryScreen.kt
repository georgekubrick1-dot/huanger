package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.trPlural
import androidx.compose.ui.res.stringResource
import ai.xianhuang.agent.ui.components.keepsKeyboard
import ai.xianhuang.agent.ui.components.KeyboardDismissArea
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.core.memory.MemoryKind
import ai.xianhuang.agent.ui.components.ActionSheet
import ai.xianhuang.agent.ui.components.BarIconButton
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerSwitch
import ai.xianhuang.agent.ui.components.RowActions
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.SearchField
import ai.xianhuang.agent.ui.xh.XhTabs as SegmentedControl
import ai.xianhuang.agent.ui.components.SheetAction
import ai.xianhuang.agent.ui.components.SubPage
import ai.xianhuang.agent.ui.components.TileTone
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType

private val SEGMENT_TAGS = Segment.entries.map { "segment-${it.name}" }

/** 记忆按类别分组的顺序和小标题。 */
private val KIND_GROUPS get() = listOf(MemoryKind.fact to tr(R.string.memory_about_you), MemoryKind.preference to tr(R.string.memory_preferences), MemoryKind.procedure to tr(R.string.memory_procedures))
private val KIND_NAMES get() = listOf(tr(R.string.memory_fact), tr(R.string.memory_preferences), tr(R.string.memory_procedures))

private enum class MemoryDataPage { Home, WebSites }

/** 记忆(侧栏「记忆」):记忆 / 待确认主页,网站登录从这里进一层。技能另有一页([SkillsScreen])。 */
@Composable
fun MemoryDataScreen(
    vm: MemoryViewModel,
    webSites: WebSitesState,
    onBack: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(MemoryDataPage.Home) }
    val toHome = { page = MemoryDataPage.Home }
    if (page != MemoryDataPage.Home) BackHandler(onBack = toHome)
    ai.xianhuang.agent.ui.components.SubPageStates(MemoryDataPage.Home, page) { when (page) {
        MemoryDataPage.Home -> MemoryScreen(
            vm, onBack,
            webSitesCount = webSites.sites.size, onOpenWebSites = { page = MemoryDataPage.WebSites },
        )
        MemoryDataPage.WebSites -> WebSitesScreen(webSites, onBack = toHome)
    } }
}

/** 侧栏「记忆」:看得见、改得了、删得掉。分两段:记忆、待确认(等你批准的记忆)。技能在 [SkillsScreen]。 */
@Composable
fun MemoryScreen(
    vm: MemoryViewModel,
    onBack: () -> Unit,
    webSitesCount: Int? = null,
    onOpenWebSites: () -> Unit = {},
) = ai.xianhuang.agent.ui.xh.XhPage {
    BackHandler(onBack = onBack)
    val ui by vm.ui.collectAsState()
    var editing by remember { mutableStateOf<Row?>(null) }
    var acting by remember { mutableStateOf<Row?>(null) }
    var adding by remember { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val searchable = true

    SubPage(
        stringResource(R.string.memory_memory), onBack,
        right = if (searchable) ({
            BarIconButton(HuangerIcons.Search, stringResource(R.string.search), { searching = !searching; if (!searching) vm.search("") })
        }) else null,
    ) {
        ui.brokenNotice?.let {
            GroupCard { Text(stringResource(R.string.memory_unreadable), Modifier.padding(16.dp), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = HuangerTheme.colors.warn) }
        }

        val pendingLabel = if (ui.pendingCount > 0) stringResource(R.string.memory_pending_n, ui.pendingCount) else stringResource(R.string.memory_pending)
        SegmentedControl(
            listOf(stringResource(R.string.memory_memory), pendingLabel, stringResource(R.string.dream_tab)), Segment.entries.indexOf(ui.segment), { vm.select(Segment.entries[it]) },
            tags = SEGMENT_TAGS,
        )
        if (searchable && ui.segment != Segment.Understand && (searching || ui.query.isNotEmpty())) {
            SearchField(ui.query, vm::search, stringResource(R.string.search), Modifier.testTag("memory-search"))
        }

        when (ui.segment) {
            Segment.Memories -> {
                if (ui.rows.isEmpty()) {
                    GroupLabel("")
                    EmptyNote(if (ui.query.isBlank()) stringResource(R.string.memory_empty) else stringResource(R.string.not_found))
                }
                KIND_GROUPS.forEach { (kind, label) ->
                    val rows = ui.rows.filter { it.kind == kind }
                    if (rows.isNotEmpty()) {
                        GroupLabel(label)
                        GroupCard {
                            rows.forEachIndexed { i, r ->
                                MemoryRow(r, first = i == 0, onClick = { acting = r })
                            }
                        }
                    }
                }
                GroupLabel("")
                GroupCard {
                    ListRow(
                        null, stringResource(R.string.memory_add), first = true,
                        titleColor = HuangerTheme.colors.accent, onClick = { adding = true },
                        leading = { ai.xianhuang.agent.ui.xh.MemoryActionIcon() },
                        leadingWidth = 28.dp,
                    )
                }
            }
            Segment.Pending -> {
                if (ui.pendingCount == 0) {
                    GroupLabel("")
                    EmptyNote(stringResource(R.string.memory_nothing_pending))
                }
                if (ui.pending.isNotEmpty()) {
                    GroupLabel(stringResource(R.string.memory_pending_title))
                    GroupCard {
                        ui.pending.forEachIndexed { i, r ->
                            Column {
                                MemoryRow(r, first = i == 0, onClick = null)
                                RowActions {
                                    HuangerButton(stringResource(R.string.ok_yes), { vm.approve(r.id) }, size = ButtonSize.Small)
                                    HuangerButton(stringResource(R.string.no_thanks), { vm.reject(r.id) }, kind = ButtonKind.Tonal, size = ButtonSize.Small)
                                }
                            }
                        }
                    }
                }
            }
            Segment.Understand -> UnderstandSection(vm)
        }
        // 开关都在「设置 › 记忆」;这里只看、改、删
        if (ui.segment != Segment.Understand) {
            TaskMemoriesSection(vm, ui.switches)
            webSitesCount?.let {
                GroupLabel(stringResource(R.string.settings_saved_data))
                GroupCard {
                    ListRow(null, stringResource(R.string.settings_web_logins), first = true, leading = { BrowserIcon28() }, leadingWidth = 28.dp, onClick = onOpenWebSites) {
                        RowValue(trPlural(R.plurals.settings_count_sites, it))
                        RowChevron()
                    }
                }
            }
            GroupCard {
                ListRow(
                    null, stringResource(R.string.memory_clear_all),
                    stringResource(R.string.memory_clear_sub), first = true,
                    titleColor = HuangerTheme.colors.bad, onClick = vm::requestClear,
                    leading = { ai.xianhuang.agent.ui.xh.MemoryActionIcon(destructive = true) },
                    leadingWidth = 28.dp,
                )
            }
        }
    }

    acting?.let { r ->
        ActionSheet(
            r.content,
            listOf(
                SheetAction(stringResource(R.string.edit_it)) { editing = r },
                SheetAction(if (r.pinned) stringResource(R.string.unpin) else stringResource(R.string.pin)) { vm.setPinned(r.id, !r.pinned) },
                SheetAction(stringResource(R.string.confirm_delete), destructive = true) { vm.delete(r.id) },
            ),
            onDismiss = { acting = null },
        )
    }
    editing?.let { r ->
        EditDialog(stringResource(R.string.edit_it), r.content, r.keywords, onDismiss = { editing = null }) { content, keywords, _ -> vm.edit(r.id, content, keywords); editing = null }
    }
    if (adding) {
        EditDialog(stringResource(R.string.memory_add), "", emptyList(), onDismiss = { adding = false }, withKind = true) { content, keywords, kind -> vm.add(kind, content, keywords); adding = false }
    }
    ui.message?.let { m ->
        AlertDialog(onDismissRequest = vm::dismissMessage, text = { Text(m) }, confirmButton = { TextButton(vm::dismissMessage) { Text(stringResource(R.string.ok_got_it)) } })
    }
    if (ui.clearStage > 0) {
        AlertDialog(
            onDismissRequest = vm::cancelClear,
            title = { Text(if (ui.clearStage == 1) stringResource(R.string.memory_clear_q) else stringResource(R.string.memory_clear_sure)) },
            text = { Text(if (ui.clearStage == 1) stringResource(R.string.memory_clear_body) else stringResource(R.string.memory_clear_final)) },
            confirmButton = { TextButton(vm::confirmClear, Modifier.testTag("confirm-clear")) { Text(if (ui.clearStage == 1) stringResource(R.string.chat_continue) else stringResource(R.string.memory_clear_all)) } },
            dismissButton = { TextButton(vm::cancelClear) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * 「做过的事」:跨对话的任务摘要。开关 + 逐条看、删 + 全部清掉。账号没开云端同步时开关下面说明要先开它(不记、不查);
 * 已有的摘要照样列出来,能删。
 */
@Composable
private fun TaskMemoriesSection(vm: MemoryViewModel, switches: ai.xianhuang.agent.settings.MemorySwitches) {
    val t by vm.tasks.collectAsState()
    if (!t.shown) return
    var acting by remember { mutableStateOf<ai.xianhuang.agent.core.memory.TaskMemory?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val sub = when {
        !t.cloudSync -> stringResource(R.string.memory_tasks_needs_sync)
        !switches.useMemory -> stringResource(R.string.memory_tasks_memory_off)
        else -> stringResource(R.string.memory_tasks_sub)
    }
    if (t.items.isEmpty()) return
    GroupLabel(stringResource(R.string.memory_tasks_title))
    if (!t.cloudSync || !switches.useMemory || !switches.rememberTasks) EmptyNote(if (!switches.rememberTasks) stringResource(R.string.memory_tasks_off_in_settings) else sub)
    GroupCard {
        val fmt = remember { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", ai.xianhuang.agent.i18n.uiLocale()) }
        t.items.forEach { m ->
            val line = listOfNotNull(fmt.format(java.util.Date(m.createdAt)), m.conclusion.takeIf { it.isNotBlank() }).joinToString(" · ")
            ListRow(null, m.goal, line, first = m == t.items.first(), onClick = { acting = m })
        }
        if (t.items.isNotEmpty()) {
            ListRow(null, stringResource(R.string.memory_tasks_clear), titleColor = HuangerTheme.colors.bad, onClick = { confirmClear = true })
        }
    }
    acting?.let { m ->
        ActionSheet(
            m.goal,
            listOf(SheetAction(stringResource(R.string.confirm_delete), destructive = true) { vm.deleteTask(m.id); acting = null }),
            onDismiss = { acting = null },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            text = { Text(stringResource(R.string.memory_tasks_clear_q)) },
            confirmButton = { TextButton({ vm.clearTasks(); confirmClear = false }, Modifier.testTag("task-memory-clear-confirm")) { Text(stringResource(R.string.memory_tasks_clear)) } },
            dismissButton = { TextButton({ confirmClear = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
internal fun SwitchRow(title: String, subtitle: String, on: Boolean, first: Boolean = false, onChange: (Boolean) -> Unit) {
    ListRow(null, title, subtitle, first = first) { HuangerSwitch(on, onChange) }
}

@Composable
private fun MemoryRow(r: Row, first: Boolean, onClick: (() -> Unit)?) {
    val subtitle = listOfNotNull(
        (if (r.pinned) stringResource(R.string.memory_pinned_prefix) else "") + r.source,
        r.replaces?.let { stringResource(R.string.memory_was, it) },
    ).joinToString("\n")
    androidx.compose.foundation.layout.Box(Modifier.testTag("memory-row")) {
        // 长按和点一下一样出操作菜单,长按认出的那一刻就出,不等手指抬起
        ListRow(null, r.content, subtitle, first = first, onClick = onClick, onLongClick = onClick)
    }
}

@Composable
internal fun Link(text: String, onClick: () -> Unit) {
    Text(text, Modifier.clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 2.dp), style = HuangerType.Hint, fontWeight = FontWeight.Medium, color = HuangerTheme.colors.accent)
}

@Composable
private fun EditDialog(
    title: String, content: String, keywords: List<String>, onDismiss: () -> Unit,
    withKind: Boolean = false, onSave: (String, List<String>, MemoryKind) -> Unit,
) {
    var kind by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf(content) }
    var words by remember { mutableStateOf(keywords.joinToString(" ")) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            KeyboardDismissArea { Column {
                if (withKind) SegmentedControl(KIND_NAMES, kind, { kind = it }, Modifier.padding(bottom = 8.dp), tags = listOf("memory-kind-fact", "memory-kind-preference", "memory-kind-procedure"))
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().keepsKeyboard().testTag("memory-content"), label = { Text(stringResource(R.string.memory_content)) })
                OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth().padding(top = 8.dp).keepsKeyboard().testTag("memory-keywords"), label = { Text(stringResource(R.string.memory_keywords)) })
            } }
        },
        confirmButton = { TextButton({ onSave(text, words.split(Regex("\\s+")).filter { it.isNotBlank() }, KIND_GROUPS[kind].first) }, Modifier.testTag("memory-save")) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** 「懂你」:定期整理写的画像(带依据)、每次整理的记录(点数、改了什么、明细),整体或逐条撤销,手动「立即整理一次」。 */
@Composable
private fun UnderstandSection(vm: MemoryViewModel) {
    val u by vm.understand.collectAsState()
    val fmt = remember { java.text.SimpleDateFormat(tr(R.string.date_pattern_md) + " HH:mm", ai.xianhuang.agent.i18n.uiLocale()) }
    var undoing by remember { mutableStateOf<ai.xianhuang.agent.core.memory.DreamRecord?>(null) }
    var openRecord by rememberSaveable { mutableStateOf<String?>(null) }

    Text(stringResource(R.string.dream_intro), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = HuangerTheme.colors.ink3)
    if (!u.enabled) EmptyNote(stringResource(R.string.dream_off))
    if (u.records.firstOrNull()?.reason == "no_points") {
        GroupCard { Text(stringResource(R.string.dream_no_points), Modifier.padding(16.dp).testTag("dream-no-points"), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = HuangerTheme.colors.warn) }
    }

    GroupLabel(stringResource(R.string.dream_profile_title))
    if (u.profile.isEmpty()) EmptyNote(stringResource(R.string.dream_profile_empty))
    else GroupCard {
        u.profile.forEachIndexed { i, p ->
            Box(Modifier.testTag("dream-profile-row")) {
                ListRow(null, p.text, p.evidence?.let { stringResource(R.string.dream_evidence, it) } ?: stringResource(R.string.dream_profile_by_you), first = i == 0) {
                    Link(stringResource(R.string.confirm_delete)) { vm.deleteProfile(p.id) }
                }
            }
        }
    }

    GroupLabel("")
    GroupCard {
        ListRow(HuangerIcons.Spark, if (u.running) stringResource(R.string.dream_running) else stringResource(R.string.dream_now), stringResource(R.string.dream_now_sub),
            first = true, titleColor = HuangerTheme.colors.accent, tone = TileTone.Accent, onClick = if (u.running) null else vm::dreamNow)
    }

    GroupLabel(stringResource(R.string.dream_records_title))
    if (u.records.isEmpty()) EmptyNote(stringResource(R.string.dream_records_empty))
    u.records.forEach { r ->
        GroupCard {
            Column(Modifier.testTag("dream-record").padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(fmt.format(java.util.Date(r.startedAt)) + " · " + triggerLabel(r.trigger), style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
                Text(summaryOf(r), Modifier.padding(top = 4.dp), fontWeight = FontWeight.Medium)
                Text(pointsOf(r), Modifier.padding(top = 2.dp).testTag("dream-points"), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = HuangerTheme.colors.ink2)
                if (r.filtered > 0 || r.droppedNoEvidence > 0) {
                    Text(stringResource(R.string.dream_dropped, r.droppedNoEvidence, r.filtered), Modifier.padding(top = 2.dp), style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
                }
                if (r.changes.isNotEmpty()) {
                    androidx.compose.foundation.layout.Row(Modifier.padding(top = 6.dp)) {
                        Link(if (openRecord == r.id) stringResource(R.string.dream_hide_detail) else stringResource(R.string.dream_show_detail)) { openRecord = if (openRecord == r.id) null else r.id }
                        if (!r.allUndone) Link(stringResource(R.string.dream_undo_all)) { undoing = r }
                        else Text(stringResource(R.string.dream_undone_all), Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
                    }
                }
                if (openRecord == r.id) r.changes.forEach { c ->
                    Column(Modifier.padding(top = 8.dp).testTag("dream-change")) {
                        Text(changeTitle(c), style = ai.xianhuang.agent.ui.xh.XhType.Body12, fontWeight = FontWeight.Medium,
                            color = if (c.undone) HuangerTheme.colors.ink3 else HuangerTheme.colors.ink)
                        changeDetail(c)?.let { Text(it, style = HuangerType.Hint, color = HuangerTheme.colors.ink3) }
                        if (c.undone) Text(stringResource(R.string.dream_undone), style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
                        else Link(stringResource(R.string.undo)) { vm.undoDreamChange(r.id, c.id) }
                    }
                }
            }
        }
    }
    undoing?.let { r ->
        AlertDialog(
            onDismissRequest = { undoing = null },
            text = { Text(stringResource(R.string.dream_undo_all_q)) },
            confirmButton = { TextButton({ vm.undoDream(r.id); undoing = null }, Modifier.testTag("dream-undo-confirm")) { Text(stringResource(R.string.dream_undo_all)) } },
            dismissButton = { TextButton({ undoing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun triggerLabel(t: String) = if (t == "manual") stringResource(R.string.dream_trigger_manual) else stringResource(R.string.dream_trigger_auto)

@Composable
private fun summaryOf(r: ai.xianhuang.agent.core.memory.DreamRecord): String = when (r.status) {
    ai.xianhuang.agent.core.memory.DreamStatus.done -> stringResource(R.string.dream_summary, r.profileCount, r.mergeCount, r.cleanupCount)
    ai.xianhuang.agent.core.memory.DreamStatus.skipped -> when (r.reason) {
        "no_points" -> stringResource(R.string.dream_skipped_points)
        "no_material" -> stringResource(R.string.dream_skipped_material)
        "no_model" -> stringResource(R.string.dream_skipped_model)
        else -> stringResource(R.string.dream_failed)
    }
    else -> stringResource(R.string.dream_failed)
}

@Composable
private fun pointsOf(r: ai.xianhuang.agent.core.memory.DreamRecord): String = when {
    r.session == null && r.status == ai.xianhuang.agent.core.memory.DreamStatus.done -> stringResource(R.string.dream_points_own)
    r.status != ai.xianhuang.agent.core.memory.DreamStatus.done -> stringResource(R.string.dream_points_none)
    r.points == null -> stringResource(R.string.dream_points_pending)
    else -> stringResource(R.string.dream_points, String.format(java.util.Locale.ROOT, "%.2f", r.points))
}

@Composable
private fun changeTitle(c: ai.xianhuang.agent.core.memory.DreamChange): String = when (c.kind) {
    ai.xianhuang.agent.core.memory.DreamChangeKind.profile -> stringResource(R.string.dream_change_profile, c.text)
    ai.xianhuang.agent.core.memory.DreamChangeKind.merge -> stringResource(R.string.dream_change_merge, c.snapshot.size, c.text)
    ai.xianhuang.agent.core.memory.DreamChangeKind.cleanup -> stringResource(R.string.dream_change_cleanup, c.text)
}

@Composable
private fun changeDetail(c: ai.xianhuang.agent.core.memory.DreamChange): String? = when (c.kind) {
    ai.xianhuang.agent.core.memory.DreamChangeKind.profile -> c.evidence?.let { stringResource(R.string.dream_evidence, it) }
    ai.xianhuang.agent.core.memory.DreamChangeKind.merge -> c.snapshot.joinToString("\n") { "· " + it.content }
    ai.xianhuang.agent.core.memory.DreamChangeKind.cleanup -> c.snapshot.firstOrNull()?.let { m ->
        val last = m.lastUsedAt?.let { java.text.SimpleDateFormat(tr(R.string.date_pattern_md), ai.xianhuang.agent.i18n.uiLocale()).format(java.util.Date(it)) }
        if (last == null) tr(R.string.dream_cleanup_never, m.useCount) else tr(R.string.dream_cleanup_detail, last, m.useCount)
    }
}
