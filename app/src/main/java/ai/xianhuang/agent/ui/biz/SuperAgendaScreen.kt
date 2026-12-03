package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaStatus
import ai.xianhuang.agent.core.agenda.AgendaSyncState
import ai.xianhuang.agent.core.agenda.CycleCareState
import ai.xianhuang.agent.core.agenda.CyclePhaseKind
import ai.xianhuang.agent.core.agenda.CyclePrivacyMode
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.NoticeScheduleExtractor
import ai.xianhuang.agent.core.agenda.ProposalState
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 闲晃超级日程(原生 Jetpack Compose 全屏沉浸实现,严格遵循 Figma `闲晃 App 2.0` `199:313` / `07 · 安排` / `13 · 安排·深色`):
 * - 页面水平基准留白统一为 `12dp` (375dp 画板下 `351dp` 宽);
 * - 极简无干扰顶部导航 `TopNav` (`44dp` 高): 居中标题 `18sp Bold`「日程」,左侧仅显示年月与跨日「回今天」,零手填表单按钮;
 * - 顶部 `16dp` 毛玻璃日历舱 (`AgendaGlassPod`): 纯净周/月历网格与连续生理节律细带(移除顶部三栏统计数字模块);
 * - 筛选栏 `FilterBar` (`44dp` 触控高, `32dp` `#FFE8DA`/`#4B3329` 胶囊 + `#FD6715` `13sp Bold`);
 * - 日期事项组 `DateGroup`: `DateHeader` (`28sp Black` 日期大数字 + `13sp Bold` 相对日期) + `12dp` 间距纯色 `ScheduleCard` 列表;
 * - 底部中央晃儿轻巧对话气泡: 无悬浮输入框遮挡,直接在底栏中央晃儿头顶冒出带向下小尖角的 `QueryBubble` AI 毛玻璃气泡,跑通「日程 → 晃儿 → 创建一条日程」闭环后永久收起。
 */
@Composable
internal fun SuperAgendaScreen(
    scheduleController: ScheduleController,
    open: (BizPage) -> Unit,
    onOpenConversation: (String) -> Unit,
    onOpenConversationAt: (String, String?) -> Unit,
    onAskHuanger: (String) -> Unit,
    onSendToHuanger: (String) -> Unit,
    view: PlanView,
    onView: (PlanView) -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as HuangerApp
    val p = SuperAgendaPalette.current
    val zone = ZoneId.systemDefault()
    val scope = rememberCoroutineScope()

    val pages = LocalBizPages.current
    val tripsPager = remember(pages) { TripsState(pages, scope).trips }
    val tripsState by tripsPager.state.collectAsState()
    val listState = rememberLazyListState()
    PagerEffects(tripsPager, listState)

    val agendaStore = app.agenda
    val agendaVersion by agendaStore.changes.collectAsState()
    val superStore = app.superAgenda
    val superSnap by superStore.state.collectAsState()

    val askHuangerFromSchedule: (String) -> Unit = { prompt ->
        superStore.markHuangerLoopStarted()
        onAskHuanger(prompt)
    }
    val sendToHuangerFromSchedule: (String) -> Unit = { prompt ->
        superStore.markHuangerLoopStarted()
        onSendToHuanger(prompt)
    }

    // 监听本机通知收件箱(钉钉/飞书/企微/微信等),端侧纯函数零延迟提炼含明确时间的候选事项
    val noticeSnap by app.proactive.inbox.state.collectAsState()
    LaunchedEffect(noticeSnap.records, superSnap.handledDedupKeys) {
        if (noticeSnap.records.isNotEmpty()) {
            val extracted = withContext(Dispatchers.Default) {
                NoticeScheduleExtractor.extract(noticeSnap.records, superSnap.handledDedupKeys, zone)
            }
            if (extracted.isNotEmpty()) superStore.mergeProposals(extracted)
        }
    }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val today = remember(nowMs, zone) { Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate() }
    var selectedEpochDay by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    val selectedDate = LocalDate.ofEpochDay(selectedEpochDay)

    var monthExpanded by rememberSaveable { mutableStateOf(false) }
    val calendarTransition = updateTransition(monthExpanded, label = "calendar")
    val calendarProgress = calendarTransition.animateFloat(
        transitionSpec = { tween(300, easing = FastOutSlowInEasing) }, label = "calendar viewport",
    ) { if (it) 1f else 0f }
    val renderMonth = monthExpanded || calendarTransition.currentState || calendarTransition.isRunning
    var activeLayerName by rememberSaveable { mutableStateOf(SuperAgendaLayer.All.name) }
    val activeLayer = SuperAgendaLayer.entries.firstOrNull { it.name == activeLayerName } ?: SuperAgendaLayer.All

    // 系统日历权限与窗口查询(前后各 60 天,足够覆盖周/月网格与近期切换)
    var calendarReloadTick by remember { mutableIntStateOf(0) }
    var hasCalendarPerm by remember { mutableStateOf(SystemCalendarReader.hasReadPermission(context)) }
    var systemEvents by remember { mutableStateOf<List<SystemCalendarEvent>>(emptyList()) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        hasCalendarPerm = grants[Manifest.permission.READ_CALENDAR] == true || SystemCalendarReader.hasReadPermission(context)
        calendarReloadTick++
    }

    var pendingWriteItem by remember { mutableStateOf<AgendaItem?>(null) }
    val writePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        val item = pendingWriteItem
        pendingWriteItem = null
        val startMs = item?.atMs
        if (item != null && startMs != null) {
            val res = SystemCalendarWriter.insertEvent(context, item.title, startMs, item.endMs, false, item.place, item.note)
            if (res is SystemCalendarWriter.WriteResult.Saved) {
                Toast.makeText(context, "已写入手机系统日历", Toast.LENGTH_SHORT).show()
                calendarReloadTick++
            } else {
                Toast.makeText(context, "需要日历读写权限才能写入系统日历", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val allAgenda = remember(agendaVersion) { agendaStore.all() }

    // 兜底核对「日程 → 晃儿 → 创建一条日程」闭环
    LaunchedEffect(allAgenda, superSnap.huangerBubblePendingSinceMs, superSnap.huangerLoopCompleted) {
        if (!superSnap.huangerLoopCompleted && superSnap.huangerBubblePendingSinceMs != null) {
            superStore.reconcileHuangerLoopWithAgenda(allAgenda)
        }
    }

    LifecycleResumeEffect(Unit) {
        nowMs = System.currentTimeMillis()
        hasCalendarPerm = SystemCalendarReader.hasReadPermission(context)
        calendarReloadTick++
        onPauseOrDispose {}
    }

    val anchorMonth = YearMonth.from(selectedDate)
    LaunchedEffect(hasCalendarPerm, anchorMonth, calendarReloadTick) {
        if (!hasCalendarPerm) {
            systemEvents = emptyList()
        } else {
            val winStart = anchorMonth.minusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val winEnd = anchorMonth.plusMonths(2).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val read = withContext(Dispatchers.IO) { SystemCalendarReader.queryWindow(context, winStart, winEnd) }
            hasCalendarPerm = read.granted
            systemEvents = read.events
        }
    }

    val calendarCells = remember(
        selectedDate, today, renderMonth, activeLayer,
        scheduleController.snapshot, allAgenda, tripsState.items,
        systemEvents, superSnap.hiddenSystemEventKeys, superSnap.cycle, zone,
    ) {
        SuperAgendaModel.calendarGrid(
            selected = selectedDate,
            today = today,
            monthExpanded = renderMonth,
            layer = activeLayer,
            triggers = scheduleController.snapshot.triggers,
            windows = scheduleController.snapshot.windows,
            agenda = allAgenda,
            trips = tripsState.items,
            systemEvents = systemEvents,
            hiddenSystemKeys = superSnap.hiddenSystemEventKeys,
            cycleProfile = superSnap.cycle,
            zone = zone,
        )
    }

    val dayProjection = remember(
        selectedDate, nowMs, activeLayer,
        scheduleController.snapshot, allAgenda, tripsState.items,
        systemEvents, superSnap.hiddenSystemEventKeys, superSnap.cycle, zone,
    ) {
        SuperAgendaModel.projectDay(
            selectedDate = selectedDate,
            nowMs = nowMs,
            layer = activeLayer,
            triggers = scheduleController.snapshot.triggers,
            windows = scheduleController.snapshot.windows,
            agenda = allAgenda,
            trips = tripsState.items,
            systemEvents = systemEvents,
            hiddenSystemKeys = superSnap.hiddenSystemEventKeys,
            cycleProfile = superSnap.cycle,
            zone = zone,
        )
    }

    var inspectingNode by remember { mutableStateOf<SuperTimelineNode?>(null) }
    var deletingAgenda by remember { mutableStateOf<AgendaItem?>(null) }

    SuperAgendaBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars),
        ) {
            // 1. Figma `TopNav` 44dp 极简无干扰顶部导航栏
            SuperAgendaTopBar(
                selectedDate = selectedDate,
                today = today,
                view = view,
                onJumpToday = { selectedEpochDay = today.toEpochDay() },
                onBackToTimeline = { onView(PlanView.Timeline) },
            )

            if (view == PlanView.Repeating) {
                Box(modifier = Modifier.weight(1f).padding(bottom = 64.dp)) {
                    RepeatingSchedules(scheduleController)
                }
            } else {
                // 2. 主滚动区 (左右留白严格对齐 Figma 12dp, 事项组间距 12dp)
                val bottomPad = if (!superSnap.huangerLoopCompleted) 124.dp else 94.dp
                Box(modifier = Modifier.weight(1f)) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().testTag("plan-timeline"),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = bottomPad),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // A. 16dp 毛玻璃可折叠周/月历舱
                        item(key = "calendar-pod") {
                            CollapsibleCalendarPod(
                                cells = calendarCells,
                                expansion = { calendarProgress.value },
                                selectedDate = selectedDate,
                                monthExpanded = monthExpanded,
                                privacy = superSnap.cycle.privacy,
                                onSelectDate = { d -> selectedEpochDay = d.toEpochDay() },
                                onToggleExpand = { monthExpanded = !monthExpanded },
                                onSwipeStep = { delta ->
                                    val next = if (monthExpanded) selectedDate.plusMonths(delta.toLong()) else selectedDate.plusWeeks(delta.toLong())
                                    selectedEpochDay = next.toEpochDay()
                                },
                            )
                        }

                        // B. Figma `FilterBar` 图层分段胶囊栏
                        item(key = "layer-filter") {
                            LayerFilterStrip(
                                selected = activeLayer,
                                onSelect = { layer -> activeLayerName = layer.name },
                            )
                        }

                        // C. 准时闹钟权限提示
                        if (!scheduleController.exact && scheduleController.snapshot.triggers.isNotEmpty()) {
                            item(key = "exact-alarm") {
                                AlarmCard(scheduleController::openAlarmSettings)
                            }
                        }

                        // D. 手机与钉钉/飞书系统日历未授权引导卡
                        if (!hasCalendarPerm && activeLayer != SuperAgendaLayer.Cycle && activeLayer != SuperAgendaLayer.HuangerAuto) {
                            item(key = "cal-perm") {
                                CalendarPermissionCard(
                                    onGrantClick = {
                                        permissionLauncher.launch(
                                            arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR),
                                        )
                                    },
                                )
                            }
                        }

                        // E. 待确认收件箱卡(钉钉/飞书/企微/微信通知提炼候选)
                        if (superSnap.proposals.isNotEmpty() && activeLayer in setOf(SuperAgendaLayer.All, SuperAgendaLayer.Work, SuperAgendaLayer.Personal)) {
                            item(key = "inbox-proposals") {
                                InboxProposalsBanner(
                                    proposals = superSnap.proposals,
                                    zone = zone,
                                    onAccept = { prop ->
                                        superStore.markProposalState(prop.id, ProposalState.Accepted)
                                        val now = System.currentTimeMillis()
                                        val newItem = AgendaItem(
                                            id = "inbox_${UUID.randomUUID()}",
                                            threadId = "local-inbox",
                                            title = prop.title.take(118),
                                            atMs = prop.startAtMs,
                                            endMs = prop.endAtMs,
                                            place = prop.place,
                                            kind = prop.kind,
                                            note = listOfNotNull(prop.groupOrSender, prop.quote).joinToString(" · ").take(280).ifEmpty { null },
                                            sourceApp = NoticeScheduleExtractor.sourceAppName(prop.channel),
                                            createdAtMs = now,
                                        )
                                        runCatching { agendaStore.add(newItem) }
                                        prop.startAtMs?.let { ms ->
                                            selectedEpochDay = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay()
                                        }
                                        Toast.makeText(context, "已加入日程", Toast.LENGTH_SHORT).show()
                                    },
                                    onDismiss = { prop ->
                                        superStore.markProposalState(prop.id, ProposalState.Dismissed)
                                    },
                                )
                            }
                        }

                        // F. 当日生理节律与晃儿关怀联动卡
                        val cyc = dayProjection.cycleState
                        if (cyc != null && activeLayer in setOf(SuperAgendaLayer.All, SuperAgendaLayer.Personal, SuperAgendaLayer.Cycle)) {
                            item(key = "cycle-banner") {
                                DayCycleBannerCard(
                                    state = cyc,
                                    privacy = superSnap.cycle.privacy,
                                    onAskHuangerCare = askHuangerFromSchedule,
                                )
                            }
                        }

                        // G. 切换到「生理节律」图层时的晃儿经期关怀与美柚同步卡(零手填日期面板)
                        if (activeLayer == SuperAgendaLayer.Cycle) {
                            item(key = "cycle-overview") {
                                CycleLayerOverviewCard(
                                    profile = superSnap.cycle,
                                    careState = superSnap.cycleCare,
                                    onSetupCareWithHuanger = {
                                        askHuangerFromSchedule(
                                            SuperAgendaPrompts.cycleCare(superSnap.cycleCare.active),
                                        )
                                    },
                                    onSyncMeiyou = {
                                        sendToHuangerFromSchedule(SuperAgendaPrompts.SYNC_MEIYOU)
                                    },
                                )
                            }
                        } else {
                            // H. Figma `DateHeader` 选中日期分组标题 (`28sp Black` + `13sp Bold`)
                            item(key = "day-header") {
                                SelectedDaySectionHeader(
                                    date = selectedDate,
                                    today = today,
                                    activeCount = dayProjection.activeCount,
                                    pastCount = dayProjection.pastCount,
                                )
                            }

                            // 全天事项卡
                            if (dayProjection.allDayItems.isNotEmpty()) {
                                item(key = "all-day") {
                                    AllDayCapsulesRow(
                                        items = dayProjection.allDayItems,
                                        onNodeClick = { node -> handleNodeClick(node, scheduleController, open) { inspectingNode = it } },
                                    )
                                }
                            }

                            // 事项列表 (`DateGroup` 12dp 间距 `ScheduleCard`)
                            if (dayProjection.slots.isEmpty() && dayProjection.allDayItems.isEmpty()) {
                                item(key = "day-empty") {
                                    ElegantDayEmptyState(
                                        date = selectedDate,
                                        today = today,
                                        layer = activeLayer,
                                        onAskHuanger = askHuangerFromSchedule,
                                    )
                                }
                            } else {
                                val visibleSlots = if (canHandOffDay(selectedDate, today)) dayProjection.slots
                                    else dayProjection.slots.filterNot { it is SuperDaySlot.FreeGap }
                                items(visibleSlots, key = { it.key }) { slot ->
                                    when (slot) {
                                        is SuperDaySlot.FreeGap -> FreeGapBreathingRow(
                                            gap = slot,
                                            onSuggestClick = {
                                                askHuangerFromSchedule(SuperAgendaPrompts.freeGap(selectedDate, slot.fromHm, slot.toHm))
                                            },
                                        )
                                        is SuperDaySlot.Item -> SuperTimelineItemRow(
                                            node = slot.node,
                                            zone = zone,
                                            scheduleController = scheduleController,
                                            onNodeClick = { node -> handleNodeClick(node, scheduleController, open) { inspectingNode = it } },
                                            onToggleAgendaDone = { item ->
                                                runCatching {
                                                    ai.xianhuang.agent.task.AgendaReminders.cancel(context, item)
                                                    agendaStore.update(item.id) {
                                                        it.copy(done = true, status = AgendaStatus.DONE, syncState = AgendaSyncState.PENDING)
                                                    }
                                                }
                                            },
                                            onOpenRoute = { routeId -> open(BizPage.Route(routeId)) },
                                        )
                                    }
                                }
                            }

                            // 待定事项区(仅今天展示)
                            if (dayProjection.undecidedItems.isNotEmpty()) {
                                item(key = "undecided-header") {
                                    Text(
                                        text = "时间待定 (${dayProjection.undecidedItems.size})",
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        style = SuperAgendaType.Title13,
                                        color = p.ink2,
                                    )
                                }
                                items(dayProjection.undecidedItems, key = { "u:${it.key}" }) { node ->
                                    SuperTimelineItemRow(
                                        node = node,
                                        zone = zone,
                                        scheduleController = scheduleController,
                                        onNodeClick = { n -> handleNodeClick(n, scheduleController, open) { inspectingNode = it } },
                                        onToggleAgendaDone = { item ->
                                            runCatching {
                                                ai.xianhuang.agent.task.AgendaReminders.cancel(context, item)
                                                agendaStore.update(item.id) {
                                                    it.copy(done = true, status = AgendaStatus.DONE, syncState = AgendaSyncState.PENDING)
                                                }
                                            }
                                        },
                                        onOpenRoute = { routeId -> open(BizPage.Route(routeId)) },
                                    )
                                }
                            }
                        }
                    }

                    // 3. 底部中央晃儿说话小气泡: 从晃儿头顶弹性冒出(不铺满整行、实心不透明、立体阴影、两行文案),闭环完成后永久收起
                    if (!superSnap.huangerLoopCompleted) {
                        HuangerOnboardingBubble(
                            // 只打开一个空的新对话,输入框不预填任何话(预填的「帮我记…」会被当成记忆提醒误触发)
                            onClick = {
                                askHuangerFromSchedule("")
                            },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(bottom = 58.dp),
                        )
                    }
                }
            }
        }
    }

    // 详情与删除弹层
    inspectingNode?.let { node ->
        EventDetailSheet(
            node = node,
            zone = zone,
            onDismiss = { inspectingNode = null },
            onOpenConversationAt = onOpenConversationAt,
            onAskHuanger = askHuangerFromSchedule,
            onSendToHuanger = sendToHuangerFromSchedule,
            onMarkAgendaDone = { item ->
                runCatching {
                    ai.xianhuang.agent.task.AgendaReminders.cancel(context, item)
                    agendaStore.update(item.id) {
                        it.copy(done = true, status = AgendaStatus.DONE, syncState = AgendaSyncState.PENDING)
                    }
                }
            },
            onDeleteAgenda = { item -> deletingAgenda = item },
            onWriteToSystemCalendar = { item ->
                val at = item.atMs ?: return@EventDetailSheet
                if (SystemCalendarWriter.hasWritePermission(context)) {
                    val res = SystemCalendarWriter.insertEvent(context, item.title, at, item.endMs, false, item.place, item.note)
                    if (res is SystemCalendarWriter.WriteResult.Saved) {
                        Toast.makeText(context, "已写入手机系统日历", Toast.LENGTH_SHORT).show()
                        calendarReloadTick++
                    } else {
                        Toast.makeText(context, "未找到可写入的系统日历账户", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    pendingWriteItem = item
                    writePermLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                }
            },
            onHideSystemEvent = { ev ->
                superStore.hideSystemEvent(ev.instanceKey)
                Toast.makeText(context, "已从本页隐藏", Toast.LENGTH_SHORT).show()
            },
        )
    }

    deletingAgenda?.let { item ->
        AlertDialog(
            onDismissRequest = { deletingAgenda = null },
            containerColor = p.card,
            title = { Text("删除这项日程？", style = SuperAgendaType.NavTitle18, color = p.ink) },
            text = { Text(item.title, style = SuperAgendaType.Body14, color = p.ink2) },
            confirmButton = {
                TextButton(onClick = { ai.xianhuang.agent.task.AgendaReminders.remove(context, agendaStore, item); deletingAgenda = null }) {
                    Text(tr(R.string.confirm_delete), color = p.badgeRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingAgenda = null }) {
                    Text(tr(R.string.cancel), color = p.ink2)
                }
            },
        )
    }
}

private fun handleNodeClick(
    node: SuperTimelineNode,
    scheduleController: ScheduleController,
    open: (BizPage) -> Unit,
    onInspect: (SuperTimelineNode) -> Unit,
) {
    when (node) {
        is SuperTimelineNode.Schedule -> scheduleController.acting = node.plan
        is SuperTimelineNode.Group -> scheduleController.actingGroup = node.group
        is SuperTimelineNode.Trip -> open(BizPage.Route(node.trip.route.id))
        is SuperTimelineNode.Agenda, is SuperTimelineNode.SystemEvent -> onInspect(node)
    }
}

/**
 * Figma `4545:8269` `闲晃/组件/导航/顶部导航 TopNav`:
 * - 高 `44dp`, 水平边距 `12dp`
 * - 居中主标题 `18sp Bold / 24sp`「日程」(`text/primary` `#232323` / `#E5E5E5`)
 * - 左侧仅在需要时展示当前年月与跨日一键「回今天」;右侧保持极简纯净(仅当从旧 `schedules` 深链进 `PlanView.Repeating` 时展示「返回日程」)。
 */
@Composable
private fun SuperAgendaTopBar(
    selectedDate: LocalDate,
    today: LocalDate,
    view: PlanView,
    onJumpToday: () -> Unit,
    onBackToTimeline: () -> Unit,
) {
    val p = SuperAgendaPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .padding(horizontal = 12.dp),
    ) {
        if (view == PlanView.Timeline) {
            Row(
                modifier = Modifier.align(Alignment.CenterStart),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val ymLabel = if (selectedDate.year == today.year) {
                    "${selectedDate.monthValue}月"
                } else {
                    "${selectedDate.year}.${selectedDate.monthValue}"
                }
                Text(
                    text = ymLabel,
                    style = SuperAgendaType.Title14,
                    color = p.ink2,
                )
                if (selectedDate != today) {
                    Box(
                        modifier = Modifier
                            .height(24.dp)
                            .clip(CircleShape)
                            .background(p.brandSoft)
                            .clickable(role = Role.Button, onClick = onJumpToday)
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "回今天",
                            style = SuperAgendaType.Body11.copy(fontWeight = FontWeight.Bold),
                            color = p.brand,
                        )
                    }
                }
            }
        }

        // 正中: Figma TopNav 标准 18sp Bold 页面标题
        Text(
            text = if (view == PlanView.Repeating) tr(R.string.plans_view_repeating) else BizTab.Plan.label,
            modifier = Modifier.align(Alignment.Center).testTag("super-agenda-nav-title"),
            style = SuperAgendaType.NavTitle18,
            color = p.ink,
        )

        if (view == PlanView.Repeating) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .height(28.dp)
                    .clip(CircleShape)
                    .background(p.brandSoft)
                    .clickable(role = Role.Button, onClick = onBackToTimeline)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "返回日程",
                    style = SuperAgendaType.Body11.copy(fontWeight = FontWeight.Bold),
                    color = p.brand,
                )
            }
        }
    }
}

/**
 * Figma `4545:9212` `筛选栏 FilterBar`:
 * 一级分段胶囊 (`32dp` `#FFE8DA`/`#4B3329` 底 + `#FD6715` `13sp Bold` 选中态, 未选中透明底 `#232323`/`#E5E5E5` `13sp Bold`)。
 */
@Composable
private fun LayerFilterStrip(
    selected: SuperAgendaLayer,
    onSelect: (SuperAgendaLayer) -> Unit,
) {
    val items = listOf(
        SuperAgendaLayer.All to "全部",
        SuperAgendaLayer.Work to "办公会议",
        SuperAgendaLayer.Personal to "生活出行",
        SuperAgendaLayer.Cycle to "生理节律",
        SuperAgendaLayer.HuangerAuto to "晃儿自动",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { (layer, label) ->
            AgendaFilterTabPill(
                label = label,
                selected = layer == selected,
                onClick = { onSelect(layer) },
            )
        }
    }
}

internal fun shouldToggleCalendarOnHandleDrag(monthExpanded: Boolean, totalDyPx: Float, thresholdPx: Float): Boolean =
    if (monthExpanded) totalDyPx <= -thresholdPx else totalDyPx >= thresholdPx

/**
 * 16dp 毛玻璃可折叠周/月历舱:
 * 1. 周/月日历网格(横向手势翻周/翻月, Clue 连续经期细带与多源事件圆点);
 * 2. 底部轻量展开/收起把手(`月历` / `收起`)。
 */
@Composable
private fun CollapsibleCalendarPod(
    cells: List<CalendarDayCell>,
    expansion: () -> Float,
    selectedDate: LocalDate,
    monthExpanded: Boolean,
    privacy: CyclePrivacyMode,
    onSelectDate: (LocalDate) -> Unit,
    onToggleExpand: () -> Unit,
    onSwipeStep: (Int) -> Unit,
) {
    val p = SuperAgendaPalette.current
    var dragAccum by remember { mutableFloatStateOf(0f) }
    val currentExpanded by rememberUpdatedState(monthExpanded)
    val currentToggle by rememberUpdatedState(onToggleExpand)

    AgendaGlassPod(
        radius = 16.dp,
        modifier = Modifier
            .testTag("agenda-calendar")
            .pointerInput(monthExpanded, selectedDate) {
                detectHorizontalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onHorizontalDrag = { _, dragAmount -> dragAccum += dragAmount },
                    onDragEnd = {
                        if (dragAccum > 90f) onSwipeStep(-1)
                        else if (dragAccum < -90f) onSwipeStep(1)
                        dragAccum = 0f
                    },
                )
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
        ) {
            // 1. 星期表头(一 .. 日)
            val weekTitles = listOf("一", "二", "三", "四", "五", "六", "日")
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                weekTitles.forEachIndexed { idx, w ->
                    Text(
                        text = w,
                        modifier = Modifier.weight(1f),
                        style = SuperAgendaType.Body11.copy(
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        ),
                        color = if (idx >= 5) p.ink3 else p.ink2,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            // 2. 按 7 列切分行渲染日历格子
            val rowCount = (cells.size / 7).coerceAtLeast(1)
            val selectedRow = cells.indexOfFirst { it.date == selectedDate }.coerceAtLeast(0) / 7
            Column(modifier = Modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
                val grid = measurable.measure(constraints)
                val rowHeight = grid.height.toFloat() / rowCount
                val progress = expansion().coerceIn(0f, 1f)
                val height = (rowHeight + (grid.height - rowHeight) * progress).roundToInt()
                val top = -(selectedRow * rowHeight * (1f - progress)).roundToInt()
                layout(grid.width, height) { grid.placeRelative(0, top) }
            }.padding(horizontal = 8.dp)) {
                cells.chunked(7).forEach { weekRow ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 1.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        weekRow.forEach { cell ->
                            CalendarDayCellView(
                                cell = cell,
                                privacy = privacy,
                                onClick = { onSelectDate(cell.date) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // 3. 底部折叠/展开月历把手
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .testTag("calendar-expand-handle")
                    .pointerInput(Unit) {
                        val thresholdPx = 24.dp.toPx()
                        var totalDyPx = 0f
                        var triggered = false
                        detectVerticalDragGestures(
                            onDragStart = {
                                totalDyPx = 0f
                                triggered = false
                            },
                            onVerticalDrag = { change, dy ->
                                change.consume()
                                totalDyPx += dy
                                if (!triggered && shouldToggleCalendarOnHandleDrag(currentExpanded, totalDyPx, thresholdPx)) {
                                    triggered = true
                                    currentToggle()
                                }
                            },
                        )
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClickLabel = if (monthExpanded) "收起为周视图" else "展开整月日历",
                        onClick = onToggleExpand,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(26.dp)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(p.divider),
                    )
                    Text(
                        text = if (monthExpanded) "收起" else "月历",
                        style = SuperAgendaType.Body11,
                        color = p.ink2,
                    )
                }
            }
        }
    }
}

@Composable
private fun CalendarDayCellView(
    cell: CalendarDayCell,
    privacy: CyclePrivacyMode,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = SuperAgendaPalette.current
    val alpha = when {
        cell.isSelected || cell.isToday -> 1f
        !cell.inCurrentMonth -> 0.36f
        cell.isPast -> 0.52f
        else -> 1f
    }

    Column(
        modifier = modifier
            .testTag("agenda-day-${cell.date}")
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(vertical = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val pillBg = when {
            cell.isSelected -> p.brand
            cell.isToday -> p.brandSoft
            else -> Color.Transparent
        }
        val numColor = when {
            cell.isSelected -> Color.White
            cell.isToday -> p.brand
            else -> p.ink.copy(alpha = alpha)
        }

        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(pillBg),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = cell.date.dayOfMonth.toString(),
                    style = SuperAgendaType.Title14.copy(
                        fontWeight = if (cell.isSelected || cell.isToday) FontWeight.Bold else FontWeight.SemiBold,
                        lineHeight = 16.sp,
                    ),
                    color = numColor,
                )
                cell.subtitle?.let { sub ->
                    Text(
                        text = sub,
                        style = SuperAgendaType.Body11.copy(fontSize = 8.5.sp, lineHeight = 9.5.sp),
                        color = if (cell.isSelected) Color.White.copy(alpha = 0.9f) else if (cell.isToday) p.brand else p.ink3.copy(alpha = alpha),
                        maxLines = 1,
                    )
                }
            }
        }

        // 多源事件圆点行(最多 3 枚)
        Row(
            modifier = Modifier.height(6.dp).padding(top = 1.5.dp),
            horizontalArrangement = Arrangement.spacedBy(2.5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cell.dots.forEach { dot ->
                val dotColor = when (dot) {
                    DayDotTone.Brand, DayDotTone.Auto -> p.brand
                    DayDotTone.Work -> p.work
                    DayDotTone.Personal -> p.personal
                }
                Box(
                    modifier = Modifier
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(dotColor.copy(alpha = alpha)),
                )
            }
        }

        // Clue 风格克制生理节律底边细带
        val cyc = cell.cycle
        if (privacy != CyclePrivacyMode.Hidden && cyc != null && cyc.kind != CyclePhaseKind.SafeWindow) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .padding(top = 1.dp),
            ) {
                val h = 3.4.dp.toPx()
                val y = (size.height - h) / 2f
                val leftPad = if (cell.connectCycleStart) 0f else 6.dp.toPx()
                val rightPad = if (cell.connectCycleEnd) 0f else 6.dp.toPx()
                val barW = (size.width - leftPad - rightPad).coerceAtLeast(4f)

                if (privacy == CyclePrivacyMode.Discreet) {
                    val c = when (cyc.kind) {
                        CyclePhaseKind.RecordedPeriod, CyclePhaseKind.PredictedPeriod -> p.cyclePms.copy(alpha = 0.65f * alpha)
                        else -> p.cycleOvulation.copy(alpha = 0.55f * alpha)
                    }
                    drawCircle(color = c, radius = 1.7.dp.toPx(), center = Offset(size.width / 2f, size.height / 2f))
                } else {
                    when (cyc.kind) {
                        CyclePhaseKind.RecordedPeriod -> {
                            drawRoundRect(
                                color = p.cycleReal.copy(alpha = 0.85f * alpha),
                                topLeft = Offset(leftPad, y),
                                size = Size(barW, h),
                                cornerRadius = CornerRadius(h / 2f, h / 2f),
                            )
                        }
                        CyclePhaseKind.PredictedPeriod -> {
                            drawLine(
                                color = p.cyclePred.copy(alpha = 0.85f * alpha),
                                start = Offset(leftPad, size.height / 2f),
                                end = Offset(leftPad + barW, size.height / 2f),
                                strokeWidth = 2.2.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(7f, 5f), 0f),
                            )
                        }
                        CyclePhaseKind.OvulationDay -> {
                            drawLine(
                                color = p.cycleOvulation.copy(alpha = 0.35f * alpha),
                                start = Offset(leftPad, size.height / 2f),
                                end = Offset(leftPad + barW, size.height / 2f),
                                strokeWidth = 2.dp.toPx(),
                            )
                            drawCircle(
                                color = p.pageBase,
                                radius = 2.6.dp.toPx(),
                                center = Offset(size.width / 2f, size.height / 2f),
                            )
                            drawCircle(
                                color = p.cycleOvulation.copy(alpha = alpha),
                                radius = 2.6.dp.toPx(),
                                center = Offset(size.width / 2f, size.height / 2f),
                                style = Stroke(width = 1.5.dp.toPx()),
                            )
                        }
                        CyclePhaseKind.OvulationWindow -> {
                            drawRoundRect(
                                color = p.cycleOvulation.copy(alpha = 0.38f * alpha),
                                topLeft = Offset(leftPad, y),
                                size = Size(barW, h),
                                cornerRadius = CornerRadius(h / 2f, h / 2f),
                            )
                        }
                        CyclePhaseKind.PmsCare -> {
                            drawCircle(
                                color = p.cyclePms.copy(alpha = 0.65f * alpha),
                                radius = 1.6.dp.toPx(),
                                center = Offset(size.width / 2f, size.height / 2f),
                            )
                        }
                        CyclePhaseKind.SafeWindow -> Unit
                    }
                }
            }
        } else {
            Spacer(Modifier.height(6.dp))
        }
    }
}

/**
 * Figma `4534:6613` `闲晃/组件/安排/日期标题 DateHeader`:
 * 左 `28sp Black` 日期大数字 + 右 `13sp Bold` `今天 · X月X日`,无手填新建按钮干扰。
 */
@Composable
private fun SelectedDaySectionHeader(
    date: LocalDate,
    today: LocalDate,
    activeCount: Int,
    pastCount: Int,
) {
    val p = SuperAgendaPalette.current
    val weekNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    val rel = PlanTimeline.dayLabel(date, today)
    val subtitle = when (rel) {
        "今天", "明天", "后天" -> "$rel · ${date.monthValue}月${date.dayOfMonth}日"
        else -> "${date.monthValue}月${date.dayOfMonth}日 · ${weekNames[date.dayOfWeek.value - 1]}"
    }
    val total = activeCount + pastCount

    AgendaDateHeader(
        dayNumberText = date.dayOfMonth.toString(),
        subtitleText = subtitle,
        trailing = if (total > 0) {
            {
                Text(
                    text = "${total} 项",
                    modifier = Modifier.padding(horizontal = 4.dp),
                    style = SuperAgendaType.Title12,
                    color = p.ink3,
                )
            }
        } else null,
    )
}

@Composable
private fun ElegantDayEmptyState(
    date: LocalDate,
    today: LocalDate,
    layer: SuperAgendaLayer,
    onAskHuanger: (String) -> Unit,
) {
    val p = SuperAgendaPalette.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .agendaShadow(16.dp, p.shadowCard, dy = 2.dp, blur = 10.dp)
            .clip(shape)
            .background(p.card, shape)
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.size(40.dp).clip(CircleShape).background(p.brandSoft),
            contentAlignment = Alignment.Center,
        ) {
            ScheduleCategoryIcon(glyph = ScheduleCategoryGlyph.Spark, tint = p.brand, size = 18.dp)
        }
        Text(
            text = when (layer) {
                SuperAgendaLayer.Work -> "这一天没有办公会议，享受专注时光"
                SuperAgendaLayer.HuangerAuto -> "这一天还没有晃儿定时自动任务"
                else -> when {
                    !canHandOffDay(date, today) -> "这一天没有安排"
                    date == today -> "今天留白松弛，暂时没有排满的事"
                    else -> "这一天还没有安排"
                }
            },
            style = SuperAgendaType.Title14,
            color = p.ink,
            textAlign = TextAlign.Center,
        )
        if (!canHandOffDay(date, today)) return@Column
        Text(
            text = "跟晃儿说句话就能设提醒、排行程或同步办公群会议",
            style = SuperAgendaType.Body12,
            color = p.ink2,
            textAlign = TextAlign.Center,
        )
        AgendaActionButton(
            text = "交晃儿安排",
            onClick = {
                onAskHuanger(SuperAgendaPrompts.planDay(date, today))
            },
            kind = AgendaButtonKind.Primary,
            size = AgendaButtonSize.Small,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/**
 * 生理节律图层概览卡片:
 * 完全由晃儿「经期关怀定时任务」四段式跟进或读取美柚日历驱动,不弹任何手动点选哪天来哪天走的打卡表单。
 */
@Composable
private fun CycleLayerOverviewCard(
    profile: CycleProfile,
    careState: CycleCareState,
    onSetupCareWithHuanger: () -> Unit,
    onSyncMeiyou: () -> Unit,
) {
    val p = SuperAgendaPalette.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .agendaShadow(16.dp, p.shadowCard, dy = 2.dp, blur = 10.dp)
            .clip(shape)
            .background(p.card, shape)
            .padding(16.dp)
            .testTag("super-agenda-cycle-overview"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ScheduleCategoryIcon(glyph = ScheduleCategoryGlyph.Bell, tint = p.ink2)
                Box(Modifier.size(4.dp).clip(CircleShape).background(p.brand))
                Text("身体节律与晃儿关怀", style = SuperAgendaType.Title14, color = p.ink)
            }
            AgendaStatusTag(
                text = if (careState.active) "定时关怀已开启" else "交晃儿跟进",
                tone = if (careState.active) AgendaStatusTagTone.Normal else AgendaStatusTagTone.Attention,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            LegendDot(p.cycleReal, "实测经期")
            LegendDot(p.cyclePred, "预测经期")
            LegendDot(p.cycleOvulation, "排卵窗口")
            LegendDot(p.cyclePms, "经前关怀")
        }

        Text(
            text = when {
                profile.records.isNotEmpty() ->
                    "已记录 ${profile.records.size} 次周期 · 平均 ${profile.cycleDays} 天 / 持续 ${profile.periodDays} 天。无需手填打卡，预计日前后晃儿会温和跟进提醒。"
                profile.externalWindows.isNotEmpty() ->
                    "已从${profile.lastSyncedApp ?: "健康日历"}同步周期预测。预计日前后晃儿会在对话里贴心轻问跟进。"
                else ->
                    "不用手动填表点日期。直接跟晃儿说一句上次大概什么时候来，或让晃儿看一眼手机里的美柚日历，就会自动排好经前预热与关怀提醒。"
            },
            style = SuperAgendaType.Body12,
            color = p.ink2,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AgendaActionButton(
                text = if (careState.active) "跟晃儿更新状态" else "开启经期关怀",
                onClick = onSetupCareWithHuanger,
                kind = AgendaButtonKind.Secondary,
                size = AgendaButtonSize.Medium,
                modifier = Modifier.weight(1f),
            )
            AgendaActionButton(
                text = "从美柚同步",
                onClick = onSyncMeiyou,
                kind = AgendaButtonKind.Primary,
                size = AgendaButtonSize.Medium,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    val p = SuperAgendaPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Text(label, style = SuperAgendaType.Body11, color = p.ink2)
    }
}

/**
 * 底部中央晃儿对话小气泡:
 * - 不铺满整行 (`wrapContentWidth`, 窄巧凝聚在晃儿头顶正上方), 底部正中带 `13dp × 7dp` 向下小尖角;
 * - 100% 实心不透明底色 + `1.2dp` 暖橙描边 + 双层立体浮层阴影 (`agendaBubbleShadow`), 在卡片之上醒目清晰;
 * - 两行紧凑对话文案 (第一行 `13sp Bold` 主句 + 第二行 `12sp Medium` 品牌橙引导);
 * - 进场带以底部尖角 (`TransformOrigin(0.5f, 1f)`) 为锚点的弹性「冒出来」动效;
 * - 当用户完成一次「日程 → 晃儿 → 创建一条日程/定时任务」闭环后永久收起。
 */
@Composable
private fun HuangerOnboardingBubble(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = SuperAgendaPalette.current
    val reduceMotion = HuangerTheme.reduceMotion
    val density = LocalDensity.current
    val cornerRadius = 14.dp
    val tailWidth = 13.dp
    val tailHeight = 7.dp

    // 从晃儿头顶尖角处弹性「冒出来」的进场动效
    val popScale = remember { Animatable(if (reduceMotion) 1f else 0.52f) }
    val popAlpha = remember { Animatable(if (reduceMotion) 1f else 0f) }
    val popOffsetY = remember { Animatable(if (reduceMotion) 0f else 18f) }
    LaunchedEffect(reduceMotion) {
        if (!reduceMotion) {
            kotlinx.coroutines.delay(90)
            launch {
                popAlpha.animateTo(1f, tween(durationMillis = 180, easing = FastOutSlowInEasing))
            }
            launch {
                popOffsetY.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            }
            popScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.62f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        }
    }

    val bubbleShape = remember(density) {
        val rPx = with(density) { cornerRadius.toPx() }
        val twPx = with(density) { tailWidth.toPx() }
        val thPx = with(density) { tailHeight.toPx() }
        GenericShape { size, _ ->
            buildSpeechBubblePath(this, size, rPx, twPx, thPx)
        }
    }
    val brush = Brush.verticalGradient(listOf(p.aiBubbleTop, p.aiBubbleBottom))

    Box(
        modifier = modifier
            .wrapContentWidth()
            .widthIn(max = 248.dp)
            .graphicsLayer {
                val s = popScale.value
                scaleX = s
                scaleY = s
                alpha = popAlpha.value
                translationY = popOffsetY.value * this.density
                transformOrigin = TransformOrigin(0.5f, 1f)
            }
            .agendaBubbleShadow(cornerRadius, tailWidth, tailHeight, p.shadowBubble, dy = 6.dp, blur = 20.dp)
            .clip(bubbleShape)
            .background(brush, bubbleShape)
            .drawBehind {
                val rPx = cornerRadius.toPx()
                val twPx = tailWidth.toPx()
                val thPx = tailHeight.toPx()
                val path = Path().also { buildSpeechBubblePath(it, size, rPx, twPx, thPx) }
                drawPath(
                    path = path,
                    color = p.aiBubbleBorder,
                    style = Stroke(width = 1.25.dp.toPx(), join = StrokeJoin.Round),
                )
            }
            .clickable(role = Role.Button, onClickLabel = "跟晃儿说句话记日程", onClick = onClick)
            .padding(start = 15.dp, end = 16.dp, top = 10.dp, bottom = 10.dp + tailHeight)
            .testTag("super-agenda-huanger-bubble"),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(p.brandSoft),
                contentAlignment = Alignment.Center,
            ) {
                ScheduleCategoryIcon(glyph = ScheduleCategoryGlyph.Spark, tint = p.brand, size = 15.dp)
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "记日程、管经期或设提醒",
                    style = SuperAgendaType.Title13,
                    color = p.ink,
                    maxLines = 1,
                )
                Text(
                    text = "点我跟我说一声就好 ›",
                    style = SuperAgendaType.Body12.copy(fontWeight = FontWeight.Medium),
                    color = p.brand,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun buildSpeechBubblePath(
    path: Path,
    size: Size,
    r: Float,
    tailW: Float,
    tailH: Float,
) {
    val bodyH = (size.height - tailH).coerceAtLeast(r * 2f)
    val cr = r.coerceAtMost(minOf(size.width / 2f, bodyH / 2f))
    val cx = size.width / 2f
    val halfTail = tailW / 2f

    path.reset()
    path.moveTo(cr, 0f)
    path.lineTo(size.width - cr, 0f)
    path.arcTo(Rect(size.width - 2f * cr, 0f, size.width, 2f * cr), -90f, 90f, false)
    path.lineTo(size.width, bodyH - cr)
    path.arcTo(Rect(size.width - 2f * cr, bodyH - 2f * cr, size.width, bodyH), 0f, 90f, false)
    path.lineTo(cx + halfTail, bodyH)
    path.lineTo(cx, size.height)
    path.lineTo(cx - halfTail, bodyH)
    path.lineTo(cr, bodyH)
    path.arcTo(Rect(0f, bodyH - 2f * cr, 2f * cr, bodyH), 90f, 90f, false)
    path.lineTo(0f, cr)
    path.arcTo(Rect(0f, 0f, 2f * cr, 2f * cr), 180f, 90f, false)
    path.close()
}

private fun Modifier.agendaBubbleShadow(
    cornerRadius: Dp,
    tailWidth: Dp,
    tailHeight: Dp,
    color: Color,
    dy: Dp,
    blur: Dp,
): Modifier = drawBehind {
    if (color.alpha <= 0.001f) return@drawBehind
    val rPx = cornerRadius.toPx()
    val bodyH = (size.height - tailHeight.toPx()).coerceAtLeast(rPx * 2f)
    val androidPath = android.graphics.Path().apply {
        addRoundRect(
            android.graphics.RectF(0f, 0f, size.width, bodyH),
            rPx,
            rPx,
            android.graphics.Path.Direction.CW,
        )
        val cx = size.width / 2f
        val hw = tailWidth.toPx() / 2f
        moveTo(cx - hw, bodyH - 1f)
        lineTo(cx, size.height)
        lineTo(cx + hw, bodyH - 1f)
        close()
    }
    // 第一层: 宽柔环境投影, 托起整个气泡使其在卡片上明显浮出
    val ambientPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = android.graphics.Color.TRANSPARENT
        setShadowLayer(
            blur.toPx() * 0.65f,
            0f,
            dy.toPx(),
            android.graphics.Color.argb(
                (color.alpha * 255).toInt(),
                (color.red * 255).toInt(),
                (color.green * 255).toInt(),
                (color.blue * 255).toInt(),
            ),
        )
    }
    // 第二层: 近处清晰接触影, 勾出底部与小尖角的立体边界
    val keyPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = android.graphics.Color.TRANSPARENT
        setShadowLayer(
            3.5.dp.toPx(),
            0f,
            2.dp.toPx(),
            android.graphics.Color.argb(
                ((color.alpha * 0.68f).coerceAtMost(1f) * 255).toInt(),
                (color.red * 255).toInt(),
                (color.green * 255).toInt(),
                (color.blue * 255).toInt(),
            ),
        )
    }
    drawContext.canvas.nativeCanvas.drawPath(androidPath, ambientPaint)
    drawContext.canvas.nativeCanvas.drawPath(androidPath, keyPaint)
}
