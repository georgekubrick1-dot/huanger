package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.trPlural
import androidx.compose.ui.res.stringResource
import android.content.ActivityNotFoundException
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import ai.xianhuang.agent.ui.theme.HuangerRadius
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.StepItem
import ai.xianhuang.agent.ui.components.StepState
import ai.xianhuang.agent.ui.components.TopBar
import ai.xianhuang.agent.ui.components.ValueTone
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 一次运行的时间线(只读):顶部是目标、标准、一行小结(点开看时间去向)和结局(模型调用次数这类细节收在「更多详情」里),
 * 下面是竖线步骤,每步一行,点有画面的步骤看当时的画面。
 */
/** 任务还在跑时,运行记录多久重读一次。 */
private const val LIVE_REFRESH_MS = 1_000L

@Composable
fun RunTimelineScreen(vm: RunTimelineViewModel, onBack: () -> Unit, points: String? = null) {
    BackHandler(onBack = onBack)
    // 还在跑就每秒再读一次运行记录(不自动滚到底:用户翻到哪就停在哪)
    val ui by produceState<TimelineUi>(TimelineUi.Loading, vm) {
        while (true) {
            val next = withContext(Dispatchers.IO) { vm.load() }
            value = next
            if ((next as? TimelineUi.Ready)?.header?.running != true) break
            delay(LIVE_REFRESH_MS)
        }
    }
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 上报问题的状态和协程放在页面这一层:列表里那一行滑出屏幕被回收时,上传照常进行(见 ConversationReportState)
    val reportState = rememberConversationReportState(vm.runId)
    val saveLog = rememberLauncherForActivityResult(CreateDocument("application/x-ndjson")) { uri ->
        if (uri != null) scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val log = vm.usageLog()
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(log) }
                }.isSuccess
            }
            Toast.makeText(context, if (saved) R.string.timeline_exported else R.string.timeline_export_failed, Toast.LENGTH_SHORT).show()
        }
    }

    PageBackground {
        Column(Modifier.fillMaxSize()) {
            TopBar(stringResource(R.string.timeline_title), left = HuangerIcons.Back, leftLabel = stringResource(R.string.back), onLeft = onBack)
            when (val u = ui) {
                TimelineUi.Loading -> Unit
                is TimelineUi.Expired -> EmptyNote(u.text, Modifier.padding(top = 80.dp))
                is TimelineUi.Ready -> Box(Modifier.fillMaxSize()) {
                    // 每一步单独一项、按步号作 key:新步骤进来时已展开的全文不收起;
                    // 列表按看着的那一项定位,看中间时新步骤加在上面也不跳,只有停在最顶上时才跟着新内容往下串
                    val list = rememberLazyListState()
                    val newestFirst = u.steps.asReversed()
                    // 编号列宽度按这一页最大的编号量,各步标题左边对齐(「第 9 步」「第 10 步」后面的标题起点一样)
                    val numberWidth = stepNumberWidth(R.string.step_number, u.steps.maxOfOrNull { it.step } ?: 1, HuangerType.Label)
                    LazyColumn(
                        Modifier.fillMaxSize().testTag("timeline-list"), state = list,
                        // 底部让出右下角两个跳转按钮的高度:滚到底时最早的第 1–2 步(右边的「生效」)不被按钮压住
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = TimelineJumpLayout.listBottomPadding(bottom)),
                    ) {
                        item("header") {
                            HeaderGroup(u.header, points) {
                                try {
                                    saveLog.launch("huanger-usage-${vm.runId}.jsonl")
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(context, R.string.timeline_export_failed, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        item("conversation-export") { ConversationExportRow(vm.runId, reportState) }
                        item("trace") { RunTraceSection(vm.runId) }
                        if (u.steps.isNotEmpty()) {
                            item("label") { GroupLabel(trPlural(R.plurals.timeline_total_steps, u.steps.size)) }
                            // 闲晃:时间倒序,最新的一步在最上面,越早的越靠下
                            itemsIndexed(newestFirst, key = { _, s -> "step-${s.step}" }) { i, s ->
                                val first = i == 0
                                val last = i == newestFirst.lastIndex
                                val r = HuangerRadius.Card
                                val shape = RoundedCornerShape(if (first) r else 0.dp, if (first) r else 0.dp, if (last) r else 0.dp, if (last) r else 0.dp)
                                Column(
                                    Modifier.fillMaxWidth().padding(bottom = if (last) 12.dp else 0.dp)
                                        .background(HuangerTheme.colors.surface, shape).clip(shape).padding(start = 16.dp),
                                ) {
                                    // 并进来的跟进那一段从这里开始(倒序显示,写在这一段第一步的下面)
                                    TimelineRow(s, first = first, last = last, vm, numberWidth)
                                    s.stageStartedAt?.let { at -> StageLine(at, s.stageByUser) }
                                }
                            }
                        }
                        // 最早那段的记录本机没有了(旧对话隔了很久接着说):倒序显示,写在最早一步的下面
                        u.earlierText?.let { note ->
                            item("earlier") {
                                Text(
                                    note, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp).testTag("timeline-earlier"),
                                    style = HuangerType.Label, color = HuangerTheme.colors.ink3,
                                )
                            }
                        }
                    }
                    TimelineJump(list, Modifier.align(Alignment.BottomEnd).padding(end = TimelineJumpLayout.End, bottom = bottom + TimelineJumpLayout.Bottom))
                }
            }
        }
    }
}

/**
 * 看中间时右下角的两个半透明按钮:回到顶部、回到底部。在顶部时回顶是灰的、点不了,在底部时回底是灰的;
 * 整页放得下(上下都滚不动)时不显示。
 */
@Composable
private fun TimelineJump(list: LazyListState, modifier: Modifier) {
    val c = HuangerTheme.colors
    val scope = rememberCoroutineScope()
    val canUp by remember { derivedStateOf { list.canScrollBackward } }
    val canDown by remember { derivedStateOf { list.canScrollForward } }
    if (!canUp && !canDown) return
    Column(modifier.testTag("timeline-jump"), verticalArrangement = Arrangement.spacedBy(TimelineJumpLayout.Gap)) {
        JumpButton(stringResource(R.string.timeline_to_top), 0f, canUp, "timeline-to-top") {
            scope.launch { list.animateScrollToItem(0) }
        }
        JumpButton(stringResource(R.string.timeline_to_bottom), 180f, canDown, "timeline-to-bottom") {
            scope.launch { list.animateScrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
        }
    }
}

/** 右下角跳转按钮的尺寸和位置;列表底部内边距按它算,两处改一处就对不上了。 */
internal object TimelineJumpLayout {
    val Button = 40.dp
    val Gap = 8.dp
    val End = 20.dp
    val Bottom = 20.dp
    /** 列表最后一项和按钮顶边之间再留的空。 */
    val Clearance = 12.dp

    /** 两个按钮叠起来的高度(不含离底边的距离)。 */
    val StackHeight: Dp get() = Button * 2 + Gap

    /** 列表底部内边距:导航栏 + 按钮离底边的距离 + 按钮高度 + 余量。 */
    fun listBottomPadding(navigationBar: Dp): Dp = navigationBar + Bottom + StackHeight + Clearance
}

@Composable
private fun JumpButton(label: String, rotation: Float, enabled: Boolean, tag: String, onClick: () -> Unit) {
    val c = HuangerTheme.colors
    Box(
        Modifier.size(TimelineJumpLayout.Button).alpha(if (enabled) 0.85f else 0.35f)
            .background(c.glass, CircleShape).border(0.5.dp, c.glassEdge, CircleShape).clip(CircleShape)
            .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(HuangerIcons.Up, label, Modifier.size(18.dp).graphicsLayer { rotationZ = rotation }, tint = if (enabled) c.ink else c.ink3)
    }
}

@Composable
private fun HeaderGroup(h: TimelineHeader, points: String? = null, onExport: () -> Unit) {
    val c = HuangerTheme.colors
    var more by rememberSaveable { mutableStateOf(false) }
    GroupCard {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp)) {
            Text(h.goal, style = HuangerType.Title, color = c.ink)
            if (h.criteria.isNotEmpty()) {
                Text(stringResource(R.string.timeline_criteria), Modifier.padding(top = 10.dp), style = HuangerType.Label, color = c.ink3)
                h.criteria.forEachIndexed { i, text ->
                    Text(
                        if (h.criteria.size > 1) "${i + 1}. $text" else text, Modifier.padding(top = 3.dp),
                        style = HuangerType.Caption, color = c.ink2,
                    )
                }
            }
        }
        h.metrics?.let { RunMetricsSummary(it, points) }
        h.stepLimit?.let { limit ->
            ListRow(null, stringResource(R.string.timeline_step_limit)) {
                RowValue(stringResource(R.string.timeline_step_limit_value, h.stepsUsed, limit))
            }
        }
        // 还没跑完:这里说「进行中」,下面这些小结(核查、结局)等结束了才有
        if (h.running) {
            ListRow(null, stringResource(R.string.timeline_outcome)) { RowValue(stringResource(R.string.timeline_running), ValueTone.Plain) }
        } else {
            ListRow(null, stringResource(R.string.timeline_outcome)) {
                RowValue(h.outcome, if (h.outcome == stringResource(R.string.outcome_succeeded)) ValueTone.Ok else ValueTone.Plain)
            }
        }
        // 别的设备同步来的记录:注明是哪台上跑的,本机没有执行
        h.elsewhere?.let { d ->
            val where = if (d.isBlank()) stringResource(R.string.timeline_elsewhere) else stringResource(R.string.timeline_elsewhere_on, d)
            ListRow(null, stringResource(R.string.timeline_origin)) { RowValue(where, ValueTone.Plain) }
        }
        if (h.verdict != stringResource(R.string.verify_none)) ListRow(null, stringResource(R.string.timeline_check)) { RowValue(h.verdict) }
        // 小结那一行已经写了用时
        if (h.metrics == null) h.duration?.let { d -> ListRow(null, stringResource(R.string.timeline_duration)) { RowValue(d) } }
        // 官方模型下用量按点数给用户看,导出记录这一行(给开发排查用的 Token 明细)不显示
        if (points == null) ListRow(null, stringResource(R.string.timeline_export), stringResource(R.string.timeline_export_hint), onClick = onExport) { RowChevron() }
        ListRow(null, stringResource(R.string.timeline_more), onClick = { more = !more }) {
            RowValue(if (more) stringResource(R.string.collapse) else stringResource(R.string.expand))
            RowChevron()
        }
        if (more) {
            ListRow(null, stringResource(R.string.timeline_model_calls)) { RowValue(trPlural(R.plurals.times, h.modelCalls)) }
            if (h.usedMemory.isNotEmpty()) {
                ListRow(null, stringResource(R.string.timeline_memory_used)) { RowValue(trPlural(R.plurals.items, h.usedMemory.size)) }
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                    h.usedMemory.forEach { memory ->
                        Text("· $memory", Modifier.padding(top = 3.dp), style = HuangerType.Hint, color = c.ink2)
                    }
                }
            }
            Text(
                stringResource(R.string.timeline_timing_note),
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
                style = HuangerType.Hint, color = c.ink3,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimelineRow(s: TimelineStep, first: Boolean, last: Boolean, vm: RunTimelineViewModel, numberWidth: androidx.compose.ui.unit.Dp) {
    val c = HuangerTheme.colors
    var open by rememberSaveable(s.step) { mutableStateOf(false) }
    // 被省略的文字(模型原话截到 80 字、标题两行、结果一行)点一下看全文,再点收起
    var more by rememberSaveable(s.step) { mutableStateOf(false) }
    var overflow by remember(s.step) { mutableStateOf(false) }
    val clipped = s.said != s.fullSaid || s.detail != s.fullDetail || overflow
    val toggleMore = Modifier.clickable(enabled = clipped || more, onClickLabel = if (more) "收起" else "展开") { more = !more }
    val shot = s.screenshotId
    val failed = s.failed
    StepItem(
        if (failed) StepState.Failed else StepState.Done, first, last,
        // 点这一步直接展开、收起当时的画面,不画按下的波纹(0.6.18.2)
        Modifier.then(if (shot != null) Modifier.clickable(interactionSource = null, indication = null) { open = !open } else Modifier),
        dotY = 20.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(end = 16.dp, top = 11.dp, bottom = 11.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    stringResource(R.string.step_number, s.step), Modifier.padding(top = 2.dp).width(numberWidth).testTag("timeline-no-${s.step}"),
                    style = HuangerType.Label.tnum(), color = c.ink3, maxLines = 1, softWrap = false,
                )
                // 这一步做了什么(「调用工具 · 保存路线」),每一行都有、同一字号;不再按有没有动作明细换写法(0.6.16 check_results 那一行字号不一致)
                Text(
                    listOfNotNull(s.title.ifBlank { null }, if (more) s.fullDetail else s.detail).joinToString(" · "),
                    Modifier.weight(1f).padding(start = 8.dp).then(toggleMore).testTag("timeline-title-${s.step}"),
                    style = HuangerType.Body, color = c.ink, maxLines = if (more) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (!more && it.hasVisualOverflow) overflow = true },
                )
                s.result?.let {
                    Text(
                        it, Modifier.padding(start = 8.dp).widthIn(max = 120.dp).then(toggleMore).testTag("timeline-result-${s.step}"), style = HuangerType.Caption,
                        maxLines = if (more) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
                        onTextLayout = { r -> if (!more && r.hasVisualOverflow) overflow = true },
                        color = when {
                            failed -> c.bad
                            it == stringResource(R.string.result_effective) -> c.ok
                            else -> c.ink3
                        },
                    )
                }
            }
            Text(RunTimelineViewModel.timingLine(s), Modifier.padding(top = 2.dp).testTag("timeline-timing-${s.step}"), style = HuangerType.Hint.tnum(), color = c.ink3)
            if (s.said.isNotEmpty()) {
                Text(if (more) s.fullSaid else s.said, Modifier.padding(top = 3.dp).then(toggleMore), style = HuangerType.Caption, color = c.ink2)
            }
            if (clipped || more) {
                Text(
                    if (more) "收起" else "展开全文", Modifier.padding(top = 4.dp).clickable { more = !more }.testTag("timeline-more-${s.step}"),
                    style = HuangerType.Label, color = c.accent,
                )
            }
            // 只有一件动作时,它就是上面那一行,结果在右边,不再重复列一行
            val listed = if (s.activities.size == 1 && s.activities[0].count == 1 && s.activities[0].text == s.title) emptyList() else s.activities
            listed.forEach { a ->
                val action = if (a.count > 1) a.text + " · " + trPlural(R.plurals.timeline_viewed_times, a.count) else a.text
                // 和对话里点开一步用的是同一份说法(错误码只对开发有意义,给人看的是具体情况:界面变了、没找到、没反应)
                val effect = ChatCopy.effectLabel(a.effect)
                Text(
                    listOfNotNull(action, effect.takeIf(String::isNotBlank)).joinToString(" · "),
                    Modifier.padding(top = 3.dp), style = HuangerType.Caption, color = c.ink2,
                )
            }
            if (s.tags.isNotEmpty()) {
                FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    s.tags.forEach { TagChip(it) }
                }
            }
            if (shot != null) {
                Text(
                    if (open) stringResource(R.string.timeline_hide_screen) else stringResource(R.string.timeline_show_screen), Modifier.padding(top = 6.dp),
                    style = HuangerType.Label, color = c.accent,
                )
                if (open) Shot(vm, shot, s.step, s.recordId)
            }
        }
    }
}

/** 并进这一个运行过程的那一段的分隔:「晃儿帮你主动跟进 · 15:47」,用户接着说的那一段是「你接着说 · 15:47」。 */
@Composable
private fun StageLine(at: Long, byUser: Boolean = false) {
    val c = HuangerTheme.colors
    Text(
        stringResource(if (byUser) R.string.timeline_user_continued else R.string.followup_by_huanger) + " · " + ChatTime.label(at),
        Modifier.fillMaxWidth().padding(end = 16.dp, top = 4.dp, bottom = 8.dp).testTag("timeline-stage"),
        style = HuangerType.Label, color = c.ink3,
    )
}

@Composable
private fun TagChip(t: Tag) {
    val c = HuangerTheme.colors
    val (bg, fg) = when (t.tone) {
        TagTone.Ok -> c.okSoft to c.ok
        TagTone.Warn -> c.warnSoft to c.warn
        TagTone.Bad -> c.badSoft to c.bad
    }
    Text(
        t.text, Modifier.background(bg, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 2.dp),
        style = HuangerType.Hint, fontWeight = FontWeight.SemiBold, color = fg,
    )
}

/** 当时的画面:在后台线程解码;文件已被清理时只说一句。点一下全屏看大图(双指缩放、双击放大,点一下或返回关闭)。 */
@Composable
private fun Shot(vm: RunTimelineViewModel, id: Int, step: Int, recordId: String? = null) {
    val image by produceState<ImageBitmap?>(null, id, recordId) {
        value = withContext(Dispatchers.IO) { vm.screen(id, recordId)?.let { BitmapFactory.decodeFile(it.path) }?.asImageBitmap() }
    }
    var big by remember(id, recordId) { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    val label = stringResource(R.string.timeline_step_screen, step)
    image?.let {
        Image(
            it, label,
            Modifier.padding(top = 8.dp).widthIn(max = 220.dp).clip(shape).background(HuangerTheme.colors.fill, shape)
                .clickable(onClickLabel = label, role = androidx.compose.ui.semantics.Role.Image) { big = true }
                .testTag("timeline-shot-$step"),
            contentScale = ContentScale.FillWidth,
        )
        if (big) ShotViewer(it, label) { big = false }
    }
}

/** 当时的画面看大图:黑底全屏,双指缩放、放大后单指拖、双击放大或还原;点一下、点右上角关闭或按返回收起。 */
@Composable
internal fun ShotViewer(image: ImageBitmap, label: String, onClose: () -> Unit) {
    ai.xianhuang.agent.ui.components.Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // 0.7.3.10:窗口按整屏放,Android 15+ 上不再下移一个状态栏高、底部被裁(见 EdgeToEdgeDialogWindow)
        ai.xianhuang.agent.ui.components.EdgeToEdgeDialogWindow(lightSystemBars = false)
        val zoom = remember { ai.xianhuang.agent.ui.viewer.Zoom() }
        Box(
            Modifier.fillMaxSize().background(Color.Black).testTag("timeline-shot-viewer")
                .pointerInput(zoom) { detectTapGestures(onTap = { onClose() }, onDoubleTap = { zoom.toggle() }) },
            contentAlignment = Alignment.Center,
        ) {
            Image(
                image, label,
                with(ai.xianhuang.agent.ui.viewer.ZoomModifiers) { Modifier.fillMaxSize().zoom(zoom) },
                contentScale = ContentScale.Fit,
            )
            Box(
                Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.statusBars).padding(4.dp).size(44.dp).clip(CircleShape)
                    .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "关闭", onClick = onClose)
                    .testTag("timeline-shot-close"),
                contentAlignment = Alignment.Center,
            ) { Icon(HuangerIcons.Close, "关闭", Modifier.size(22.dp), tint = Color.White) }
        }
    }
}
