package ai.xianhuang.agent.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.ui.components.Dialog
import androidx.compose.ui.window.DialogProperties
import ai.xianhuang.agent.R
import ai.xianhuang.agent.cap.phone.PhoneServices
import ai.xianhuang.agent.capsule.previewFrames
import ai.xianhuang.agent.capsule.sameFrame
import ai.xianhuang.agent.confirm.ConfirmationNotifier
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.task.ScreenUse
import ai.xianhuang.agent.task.TaskCenterState
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext

/**
 * 这一页列的一个任务和它的虚拟屏:[displayId] 为 -1 是还没建屏(排队中,或者纯对话、还没打开过 App)。
 * [foreground] 是那块屏最上面那个 App 的显示名;还没查到、或手机操作没连着时为 null。[web] 为 true 时在用内置浏览器。
 * 屏号只用来排序和取画面,不给用户看。
 */
data class ScreenRow(
    val key: String,
    val conversationId: String,
    val goal: String,
    val displayId: Int,
    val state: TaskState,
    val foreground: String? = null,
    val web: Boolean = false,
    /** 这个任务到此刻做过几件事;变了就重查一次最上面的 App。 */
    val acted: Int = 0,
    /** 屏上此刻是用户禁用的 App 时它的显示名:展开时不放画面,改成一块占位(见 [ai.xianhuang.agent.task.BlockedPreview])。 */
    val blocked: String? = null,
    /** 这个任务占着一块屏名额(第一次要用屏时才占);问答、读日程、搜索这类不操作手机的任务为 false,不算占用。 */
    val screen: Boolean = true,
)

/** 列表的顺序:建了屏的在前(按建屏先后),还没建屏的排在后面(保持原来的先后)。 */
fun orderedScreens(rows: List<ScreenRow>): List<ScreenRow> =
    rows.filter { it.displayId >= 0 }.sortedBy { it.displayId } + rows.filter { it.displayId < 0 }

/** 排在后面、还没轮到的任务:不占额度里的屏。 */
val ScreenRow.queued: Boolean get() = (state as? TaskState.Held)?.reason?.queued == true

/**
 * 额度里的几块后台屏:[busy] 是占着屏的任务(一个任务一块),[free] 是还空着几块,[queued] 是排在后面、还没占到屏的任务,
 * [offScreen] 是正在跑、但不操作手机所以不占屏的任务(问答、读日程、搜索)。
 * 不给屏编号:哪块屏是哪块对用户没有意义,只说占着的在跑什么、还剩几块空着。
 */
data class ScreenSlots(val busy: List<ScreenRow>, val free: Int, val queued: List<ScreenRow>, val offScreen: List<ScreenRow> = emptyList()) {
    val total: Int get() = busy.size + free
}

/** 按额度 [max] 把任务分成占用中、空闲和排队;占用的比额度多(额度刚变小)时照实列出来,不藏。 */
fun screenSlots(rows: List<ScreenRow>, max: Int): ScreenSlots {
    val ordered = orderedScreens(rows)
    val busy = ordered.filter { !it.queued && it.screen }
    return ScreenSlots(busy, (max.coerceAtLeast(1) - busy.size).coerceAtLeast(0), ordered.filter { it.queued },
        ordered.filter { !it.queued && !it.screen })
}

/**
 * 侧栏「进行中」旁边进来的「后台屏」页:额度里每块屏一张卡——占着的写占用中、正在用哪个 App、在跑哪个任务、状态,
 * 能展开看实时画面;空着的写空闲;排着队的任务另列。下面是占用记录(哪个 App、几点到几点,见 [ai.xianhuang.agent.task.ScreenLog])。
 * 只读——停任务、回对话还是在对话页和胶囊里做;点卡片回到任务所在的对话。不给屏编号。
 *
 * 数据取自各任务自己的流(状态、屏、画面、做过的事),不是服务对外的「显示中的任务」那一份:
 * 并行时没在显示的那几块屏照样是实的。最上面的 App 只在任务又做了一件事时重查,不轮询。
 */
@Composable
fun ScreensScreen(taskState: TaskCenterState, onBack: () -> Unit, onOpenConversation: (String) -> Unit) {
    val context = LocalContext.current
    val runs by taskState.runs.collectAsState()
    val runtimeLimit by taskState.parallelLimit.collectAsState()
    val holders by taskState.screenHolders.collectAsState()
    val app = context.applicationContext as? ai.xianhuang.agent.HuangerApp
    val log by remember(app) { app?.screenLog?.entries ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList()) }.collectAsState()
    var rows by remember { mutableStateOf<List<ScreenRow>>(emptyList()) }
    LaunchedEffect(runs) {
        val list = runs
        if (list.isEmpty()) {
            rows = emptyList()
            return@LaunchedEffect
        }
        // 每个任务的状态、屏、浏览器、做过的事各有自己的流:合起来,哪一个变了都跟着重排
        combine(list.map { run ->
            combine(run.state, run.displayId, run.webOpen, run.activities, run.blockedApp) { s, id, web, acts, blocked ->
                ScreenRow(run.key, run.conversationId, run.goal, id, s, web = web, acted = acts.size, blocked = blocked)
            }
        }) { it.toList() }.collect { rows = it }
    }

    // 有屏的任务和它们做过几件事:任何一个又做了一件事,才重问一次各块屏最上面的 App
    val probe = remember(rows) { rows.filter { it.displayId >= 0 }.map { it.displayId to it.acted } }
    var foreground by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    LaunchedEffect(probe) { foreground = foregroundOf(context, probe.map { it.first }) }

    ScreensContent(
        // 占没占屏名额按服务登记的;建了屏的一定占着(兜底:登记还没发布到界面的那一瞬)
        rows = orderedScreens(rows).map { r -> r.copy(foreground = foreground[r.displayId], screen = r.key in holders || r.displayId >= 0) },
        max = remember(runtimeLimit) { screenQuota(context, runtimeLimit) },
        log = log,
        onBack = onBack,
        onOpenConversation = onOpenConversation,
        frames = { key -> runs.firstOrNull { it.key == key }?.frames },
    )
}

/**
 * 不带状态的那一页,便于测试:[rows] 已经排好序、已经填好最上面的 App;[max] 是此刻的后台屏额度;[log] 是占用记录(最近的在前)。
 * [frames] 按任务编号给出那块屏的画面;给了才在展开时订阅。
 */
@Composable
fun ScreensContent(
    rows: List<ScreenRow>,
    onBack: () -> Unit,
    onOpenConversation: (String) -> Unit,
    frames: (String) -> StateFlow<Bitmap?>? = { null },
    max: Int = 1,
    log: List<ScreenUse> = emptyList(),
    now: Long = System.currentTimeMillis(),
) = ai.xianhuang.agent.ui.xh.XhPage {
    val slots = screenSlots(rows, max)
    PageScaffold(ScreensCopy.TITLE, onBack) {
        SectionLabel(ScreensCopy.quota(slots))
        slots.busy.forEach { row -> ScreenCard(row, frames(row.key), onOpenConversation) }
        repeat(slots.free) { i -> FreeCard(i) }
        if (slots.queued.isNotEmpty()) {
            SectionLabel(ScreensCopy.QUEUED)
            slots.queued.forEach { row -> ScreenCard(row, null, onOpenConversation) }
        }
        if (slots.offScreen.isNotEmpty()) {
            SectionLabel(ScreensCopy.OFF_SCREEN)
            slots.offScreen.forEach { row -> ScreenCard(row, frames(row.key), onOpenConversation) }
        }
        if (rows.isNotEmpty()) FooterNote(ScreensCopy.NOTE)
        SectionLabel(ScreensCopy.LOG_TITLE)
        if (log.isEmpty()) GroupCard(Modifier.padding(top = 8.dp)) {
            Text(
                ScreensCopy.LOG_EMPTY, Modifier.fillMaxWidth().padding(16.dp).testTag("screens-log-empty"),
                style = ai.xianhuang.agent.ui.xh.XhType.Body14, color = HuangerTheme.colors.ink3,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        else GroupCard(Modifier.padding(top = 8.dp).testTag("screens-log")) {
            log.forEachIndexed { i, use ->
                ListRow(null, ScreensCopy.used(use, now), use.goal, first = i == 0,
                    onClick = { onOpenConversation(use.conversationId) })
            }
        }
        FooterNote(ScreensCopy.logNote())
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text, Modifier.padding(start = 4.dp, top = 16.dp, bottom = 2.dp),
        style = ai.xianhuang.agent.ui.xh.XhType.Section, color = HuangerTheme.colors.ink3,
    )
}

/** 额度里一块空着的屏:没有任务在用,来了新任务就用它。 */
@Composable
private fun FreeCard(index: Int) {
    GroupCard(Modifier.padding(top = 8.dp).testTag("screens-free-$index")) {
        ListRow(null, ScreensCopy.FREE, ScreensCopy.FREE_NOTE, first = true, leading = { BackstageIcon() }, leadingWidth = 28.dp)
    }
}

/**
 * 一块占着的屏(或排着队的任务):占用中、正在用哪个 App、在跑哪个任务、状态;
 * 点这一行回到它的对话,点「看画面」展开实时画面。
 */
@Composable
private fun ScreenCard(row: ScreenRow, frames: StateFlow<Bitmap?>?, onOpenConversation: (String) -> Unit) {
    val c = HuangerTheme.colors
    var open by rememberSaveable(row.key) { mutableStateOf(false) }
    GroupCard(Modifier.padding(top = 8.dp).testTag("screens-busy-${row.key}")) {
        ListRow(
            null, if (row.queued || !row.screen) row.goal.oneLine() else ScreensCopy.busyTitle(row),
            if (row.queued || !row.screen) ScreensCopy.place(row) else row.goal.oneLine(),
            first = true, onClick = { onOpenConversation(row.conversationId) },
            leading = { BackstageIcon() }, leadingWidth = 28.dp,
        ) { RowValue(ScreensCopy.state(row.state)) }
        if (row.displayId >= 0 || row.web) {
            Text(
                if (open) ScreensCopy.HIDE_PREVIEW else ScreensCopy.PREVIEW,
                Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp)
                    .clickable { open = !open }.testTag("screens-preview-${row.key}"),
                fontSize = 13.sp, color = c.accent,
            )
            // 屏上是用户禁用的 App:不放画面,只写是哪个 App
            if (open && row.blocked != null) Text(
                PipCopy.blockedHint(row.blocked),
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).testTag("screens-blocked-${row.key}"),
                fontSize = 13.sp, color = c.ink2,
            ) else if (open && frames != null) LiveFrame(frames)
        }
    }
}

/**
 * 这块屏的实时画面:每秒最多 5 张,和上一张一样就不换(见 [previewFrames])。收起时不订阅。
 * 点一下放大到整屏,可以捏合缩放、拖动——字小的界面在这一小块里看不清。
 */
@Composable
private fun LiveFrame(source: StateFlow<Bitmap?>) {
    val frames = remember(source) { source.filterNotNull().previewFrames(same = ::sameFrame) }
    val frame by frames.collectAsState(initial = null)
    val bmp = frame ?: return
    var zoom by remember { mutableStateOf(false) }
    Image(
        bmp.asImageBitmap(), stringResource(R.string.screens_zoom),
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            .height(260.dp).clip(RoundedCornerShape(10.dp))
            .clickable { zoom = true }.testTag("screens-zoom"),
        contentScale = ContentScale.Fit,
    )
    if (zoom) FrameZoom(bmp) { zoom = false }
}

/** 放大的那块屏:整屏、捏合缩放(1–6 倍)、拖动看边角;点外面或按返回关掉。 */
@Composable
internal fun FrameZoom(frame: Bitmap, onDismiss: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(1f, 6f)
        offset = if (scale <= 1f) Offset.Zero else offset + panChange
    }
    // 0.7.3.10:窗口按整屏放(见 EdgeToEdgeDialogWindow),Android 15+ 上不再下移一个状态栏高、底部被裁
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ai.xianhuang.agent.ui.components.EdgeToEdgeDialogWindow(lightSystemBars = !HuangerTheme.colors.isDark)
        Box(
            Modifier.fillMaxSize().background(HuangerTheme.colors.bg.copy(alpha = 0.96f)).clickable { onDismiss() }
                .testTag("screens-zoom-dialog"),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                frame.asImageBitmap(), null,
                Modifier.fillMaxWidth().transformable(state)
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                contentScale = ContentScale.Fit,
            )
        }
    }
}

/**
 * 此刻的后台屏额度,和设置页、任务服务同一个口径([ParallelCapability.detect]):并行开关关着时 1 块;
 * 开着时按系统版本、内存、会员权益和用户设定,第二块屏建失败过就按 1 块。
 */
private fun screenQuota(context: Context, runtime: ai.xianhuang.agent.task.ParallelLimit): Int {
    val flags = ai.xianhuang.agent.settings.FeatureFlags.get(context)
    if (!flags.speedFlags().parallelTasks) return 1
    val lowRam = context.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice ?: false
    val perk = (context.applicationContext as? ai.xianhuang.agent.HuangerApp)?.account?.parallelPerk()
    return ai.xianhuang.agent.task.ParallelCapability.detect(android.os.Build.VERSION.SDK_INT, lowRam, flags.parallelMax(),
        runtime.reason == ai.xianhuang.agent.task.ParallelCapability.SECOND_DISPLAY_FAILED, perk).max
}

/** 问内置助手每块屏最上面是哪个 App,再换成显示名。助手没连着就都不查(这只影响前景那一行)。 */
private suspend fun foregroundOf(context: Context, ids: List<Int>): Map<Int, String> {
    if (ids.isEmpty()) return emptyMap()
    val hub = runCatching { PhoneServices.of(context).hub }.getOrNull() ?: return emptyMap()
    return withContext(Dispatchers.IO) {
        ids.mapNotNull { id ->
            val pkg = runCatching {
                val shell = hub.shell.value ?: return@runCatching null
                val task = shell.topTaskId(id)
                if (task < 0) null else shell.packageOfTask(task)
            }.getOrNull()
            pkg?.let { id to ConfirmationNotifier.appLabel(context, it) }
        }.toMap()
    }
}

/** 目标在列表里只占一行:换行和连续空白并成一个空格。 */
private fun String.oneLine(): String = replace(Regex("\\s+"), " ").trim()

/** 页面上的全部文字:不写屏号、像素、密度这些开发用的东西,只说任务在做什么、在用什么、到哪一步了。 */
object ScreensCopy {
    val TITLE: String get() = tr(R.string.screens_title)
    val NOTE: String get() = tr(R.string.screens_note)
    val PREVIEW: String get() = tr(R.string.screens_preview)
    val HIDE_PREVIEW: String get() = tr(R.string.screens_hide_preview)
    val FREE: String get() = tr(R.string.screens_free)
    val FREE_NOTE: String get() = tr(R.string.screens_free_note)
    val QUEUED: String get() = tr(R.string.screens_queued)
    val OFF_SCREEN: String get() = tr(R.string.screens_off_screen)
    val LOG_TITLE: String get() = tr(R.string.screens_log_title)
    val LOG_EMPTY: String get() = tr(R.string.screens_log_empty)
    fun logNote(): String = tr(R.string.screens_log_note, ai.xianhuang.agent.task.ScreenLog.LIMIT)
    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    /** 额度那一行:共几块、几块占用中;不写屏号。 */
    fun quota(slots: ScreenSlots): String = tr(R.string.screens_quota, slots.total, slots.busy.size)

    /** 占着的屏第一行:「占用中 · 正在用高德地图」,还没打开 App 时只写占用中和那一句。 */
    fun busyTitle(row: ScreenRow): String = tr(R.string.screens_busy, place(row))

    /** 一条占用记录:「跑了 高德地图 · 14:05–14:12」;不是今天的前面带日期。 */
    fun used(use: ScreenUse, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val start = Instant.ofEpochMilli(use.start).atZone(zone)
        val end = Instant.ofEpochMilli(use.end).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val day = start.toLocalDate().takeIf { it != today }?.let(::dayText)
        val range = CLOCK.format(start) + "–" + (if (end.toLocalDate() != start.toLocalDate()) dayText(end.toLocalDate()) + " " else "") + CLOCK.format(end)
        return tr(R.string.screens_log_entry, use.app, if (day != null) "$day $range" else range)
    }

    private fun dayText(d: LocalDate): String =
        tr(R.string.date_month_day, d.monthValue, d.month.getDisplayName(TextStyle.SHORT, ai.xianhuang.agent.i18n.uiLocale()), d.dayOfMonth)

    /** 卡片第二行:正在用哪个 App(或浏览器);还没打开 App、或暂时看不到时各有一句。 */
    fun place(row: ScreenRow): String = when {
        row.web -> tr(R.string.screens_using_browser)
        row.displayId < 0 -> tr(R.string.screens_no_app)
        row.foreground != null -> tr(R.string.screens_using_app, row.foreground)
        else -> tr(R.string.screens_app_unknown)
    }

    fun state(state: TaskState): String = when (state) {
        TaskState.Idle -> tr(R.string.screens_waiting)
        is TaskState.Running -> tr(R.string.task_running)
        // 只是等条件(锁屏、助手重连)的不算要你处理;要你在手机上动一下手的才算
        is TaskState.Held -> if (state.reason.needsYou) tr(R.string.screens_needs_you) else tr(R.string.screens_waiting)
        is TaskState.WaitingTakeover, is TaskState.WaitingInput, is TaskState.WaitingConfirmation -> tr(R.string.screens_needs_you)
        is TaskState.Succeeded -> tr(R.string.task_done)
        is TaskState.Failed -> tr(R.string.task_not_done)
        TaskState.Cancelled -> tr(R.string.task_stopped)
    }
}
