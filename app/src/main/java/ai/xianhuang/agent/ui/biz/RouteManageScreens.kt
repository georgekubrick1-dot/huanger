package ai.xianhuang.agent.ui.biz

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/* 免费找搭子(需求 28)的人工入口页面:发布、报名管理、成员;以及详情页用的举报、取消、退出弹窗。 */

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoutePublishScreen(id: String, onBack: () -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember(id) { RoutePublishState(pages, scope, id) }
    LaunchedEffect(st) { st.load() }
    NoticeToast(st)
    val info by st.info.collectAsState()
    val input by st.input.collectAsState()
    val busy by st.busy.collectAsState()
    val published by st.published.collectAsState()
    LaunchedEffect(published) { if (published) onBack() }
    Column(Modifier.fillMaxSize()) {
        XhTopBar("发布路线", onBack)
        LoadableContent(info, { st.load() }) { d ->
            val r = d.route
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp).testTag("route-publish"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(r.title, style = XhType.Title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Field("人数上限（含你自己，${PublishRules.MIN}–${PublishRules.MAX}）", input.maxParticipants, KeyboardType.Number) { v -> st.edit { it.copy(maxParticipants = v.filter(Char::isDigit).take(1)) } }
                Text("集合地点", style = XhType.Body.copy(fontWeight = FontWeight.SemiBold))
                val stops = r.nodes.withIndex().filter { it.value.lat != null && it.value.lng != null }
                if (stops.isNotEmpty()) {
                    Text("从路线站点里选", style = XhType.Hint)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        stops.forEach { (i, n) -> XhChip("${i + 1}. ${n.title}", input.stopIndex == i, { st.edit { it.copy(stopIndex = if (it.stopIndex == i) null else i) } }) }
                    }
                }
                Field(if (stops.isEmpty()) "集合地点名称" else "或者手动填写（不选站点时用）", input.meetingName) { v ->
                    st.edit { it.copy(meetingName = v.take(PublishRules.NAME_MAX), stopIndex = if (v.isNotBlank()) null else it.stopIndex) }
                }
                Field("集合时间（如 2026-11-08 09:00）", input.meetingAt) { v -> st.edit { it.copy(meetingAt = v.take(16)) } }
                Field("报名截止（不晚于集合时间）", input.deadline) { v -> st.edit { it.copy(deadline = v.take(16)) } }
                OutlinedTextField(input.requirements, { v -> st.edit { it.copy(requirements = v.take(PublishRules.REQ_MAX)) } }, Modifier.fillMaxWidth(),
                    label = { Text("报名要求（可不填）") }, minLines = 2)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("报名需要我审核", style = XhType.Body)
                        Text(if (input.requiresApproval) "别人报名后你通过了才算加入" else "报名即加入，满员为止", style = XhType.Hint)
                    }
                    Switch(input.requiresApproval, { on -> st.edit { it.copy(requiresApproval = on) } })
                }
                Text("发布后所有人都能看到并报名；发布后不能再改路线内容。", style = XhType.Hint)
            }
            XhButton("确认发布", st::publish, Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), busy = busy)
        }
    }
}

@Composable
private fun Field(label: String, value: String, type: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = type))
}

@Composable
fun RouteApplicationsScreen(id: String, onBack: () -> Unit, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember(id) { RouteApplicationsState(pages, scope, id) }
    NoticeToast(st)
    val tab by st.tab.collectAsState()
    val pager by st.list.collectAsState()
    val state by pager.state.collectAsState()
    val busyId by st.busyId.collectAsState()
    LaunchedEffect(pager) { pager.loadMore() }
    var rejecting by remember { mutableStateOf<ApplicationItem?>(null) }
    val list = rememberLazyListState()
    PagerEffects(pager, list)
    Column(Modifier.fillMaxSize()) {
        XhTopBar("报名管理", onBack) {
            Text("成员", Modifier.clickable(role = Role.Button) { open(BizPage.RouteMembers(id)) }.padding(12.dp), style = XhType.Body.copy(color = XhColors.Brand))
        }
        XhTabs(ApplicationTab.entries, tab, { it.label }, st::select, Modifier.padding(horizontal = 16.dp))
        if (!PageStatus(state, if (tab == ApplicationTab.Pending) "还没有待审核的报名" else "这里还没有人", pager::retry, Modifier.weight(1f))) {
            LazyColumn(Modifier.weight(1f).testTag("route-applications"), list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(state.items, key = { it.id }) { a ->
                    XhCard {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(a.applicantName.ifBlank { "晃友" }, Modifier.clickable(role = Role.Button) { open(BizPage.User(a.applicantId)) },
                                style = XhType.Body.copy(fontWeight = FontWeight.SemiBold))
                            BizCopy.dateTime(a.createdAt)?.let { Text("$it 报名", style = XhType.Hint) }
                            a.message?.takeIf(String::isNotBlank)?.let { Text("留言：$it", style = XhType.Body) }
                            a.rejectReason?.takeIf(String::isNotBlank)?.let { Text("拒绝理由：$it", style = XhType.Hint) }
                            if (a.status == "PENDING") Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                XhButton("拒绝", { rejecting = a }, Modifier.weight(1f), primary = false, enabled = busyId == null)
                                XhButton("通过", { st.approve(a) }, Modifier.weight(1f), busy = busyId == a.id, enabled = busyId == null)
                            }
                        }
                    }
                }
                item { PagerFooter(state, pager::retry) }
            }
        }
    }
    rejecting?.let { a ->
        ReasonDialog("拒绝「${a.applicantName}」的报名？", "理由（可不填，对方能看到）", "拒绝", onDismiss = { rejecting = null }) { reason -> rejecting = null; st.reject(a, reason) }
    }
}

@Composable
fun RouteMembersScreen(id: String, onBack: () -> Unit, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember(id) { RouteMembersState(pages, scope, id) }
    LaunchedEffect(st) { st.load() }
    NoticeToast(st)
    val members by st.members.collectAsState()
    val busy by st.busy.collectAsState()
    var removing by remember { mutableStateOf<MemberItem?>(null) }
    Column(Modifier.fillMaxSize()) {
        XhTopBar("成员", onBack)
        LoadableContent(members, { st.load() }) { list ->
            val owner = st.iAmOwner(list)
            LazyColumn(Modifier.weight(1f).testTag("route-members"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(list, key = { it.accountId }) { m ->
                    XhCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clickable(role = Role.Button) { open(BizPage.User(m.accountId)) }) {
                                Text(m.displayName.ifBlank { "晃友" }, style = XhType.Body.copy(fontWeight = FontWeight.SemiBold))
                                Text(if (m.role == "OWNER") "发起人" else BizCopy.dateTime(m.joinedAt)?.let { "$it 加入" } ?: "成员", style = XhType.Hint)
                            }
                            if (owner && m.role != "OWNER") TextButton({ removing = m }, enabled = !busy) { Text("移出", color = XhColors.Danger) }
                        }
                    }
                }
            }
        }
    }
    removing?.let { m ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("移出「${m.displayName}」？") },
            text = { Text("移出后对方不再是这条路线的成员，名额会空出来。") },
            confirmButton = { TextButton({ removing = null; st.remove(m) }) { Text("移出", color = XhColors.Danger) } },
            dismissButton = { TextButton({ removing = null }) { Text("取消") } },
        )
    }
}

/** 带一个可选理由输入框的确认弹窗(拒绝报名、取消招募)。 */
@Composable
internal fun ReasonDialog(title: String, hint: String, confirm: String, onDismiss: () -> Unit, text: String? = null, onConfirm: (String) -> Unit) {
    var reason by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                text?.let { Text(it) }
                OutlinedTextField(reason, { reason = it.take(200) }, placeholder = { Text(hint) }, minLines = 2)
            }
        },
        confirmButton = { TextButton({ onConfirm(reason) }) { Text(confirm, color = XhColors.Danger) } },
        dismissButton = { TextButton(onDismiss) { Text("再想想") } },
    )
}

/** 举报:选理由,可补充说明。 */
@Composable
internal fun ReportDialog(onDismiss: () -> Unit, onReport: (ReportReason, String) -> Unit) {
    var reason by remember { mutableStateOf<ReportReason?>(null) }
    var desc by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("举报这条路线") },
        text = {
            Column {
                ReportReason.entries.forEach { r ->
                    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { reason = r }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(reason == r, { reason = r })
                        Text(r.label)
                    }
                }
                OutlinedTextField(desc, { desc = it.take(500) }, placeholder = { Text("补充说明（可不填）") }, minLines = 2)
            }
        },
        confirmButton = { TextButton({ reason?.let { onReport(it, desc) } }, enabled = reason != null) { Text("提交", color = XhColors.Brand) } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}

/** 详情页右上角「更多」里的一项。 */
internal data class MoreItem(val label: String, val danger: Boolean = false, val onClick: () -> Unit)

@Composable
internal fun MoreMenu(items: List<MoreItem>) {
    if (items.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Text("更多", Modifier.clickable(role = Role.Button, onClickLabel = "更多操作") { open = true }.padding(horizontal = 10.dp, vertical = 8.dp).testTag("route-more"),
        style = XhType.Body.copy(color = XhColors.Text2))
    androidx.compose.material3.DropdownMenu(open, { open = false }, Modifier.background(XhColors.Surface)) {
        items.forEach { m ->
            androidx.compose.material3.DropdownMenuItem(
                text = { Text(m.label, color = if (m.danger) XhColors.Danger else XhColors.Text) },
                onClick = { open = false; m.onClick() },
            )
        }
    }
}
