package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.components.DirectionalIcon
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.ExperimentalFoundationApi
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import ai.xianhuang.agent.chat.DeleteImpact
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import ai.xianhuang.agent.ui.theme.HuangerShapes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Icon
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.chat.ConversationSummary
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.ui.components.GlassBlurSupported
import ai.xianhuang.agent.ui.components.KeyboardDismissArea
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.toSize
import ai.xianhuang.agent.ui.theme.HuangerMotion
import ai.xianhuang.agent.ui.components.HuangerLogo
import ai.xianhuang.agent.ui.components.keepsKeyboard
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import ai.xianhuang.agent.ui.components.cardSurface
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerSize
import ai.xianhuang.agent.ui.theme.HuangerSpace
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle as DateTextStyle
import java.util.Locale
import ai.xianhuang.agent.i18n.uiLocale

/** 侧栏里的一条对话。[id] 为 null 是还没存进对话列表的当前对话。 */
data class DrawerConversation(
    val id: String?,
    val title: String,
    val subtitle: String,
    val running: Boolean,
    val current: Boolean,
    val enabled: Boolean,
    /** 最后改动的时间(写在标题右边);还没存进对话列表的为空。 */
    val time: String = "",
    /** 置顶了:标题前一个小图钉,长按菜单里是「取消置顶」。 */
    val pinned: Boolean = false,
    /** 在浏览器页上对着一页开始的对话:那个网站(主机名),标题后面一个「网页」小标签;不是为 null。 */
    val site: String? = null,
    /** 从另一个对话分支出来的:标题前一个小分支图标。 */
    val branch: Boolean = false,
    /** 历史记录里长按的是对话中间的一个话题(从第几轮起);菜单只给「删除这个话题」。整段对话或第一个话题为 null。 */
    val topicStart: Int? = null,
    /** 归档了:长按菜单里是「取消归档」。 */
    val archived: Boolean = false,
)

/** 侧栏里的对话分段:进行中、置顶、最近。 */
data class DrawerSections(
    val running: List<DrawerConversation>,
    val recent: List<DrawerConversation>,
    val pinned: List<DrawerConversation> = emptyList(),
)

/** 当前对话在侧栏里的样子:有没有任务在跑、标题、副标题(在做什么)。 */
data class CurrentConversation(val id: String?, val running: Boolean, val title: String, val subtitle: String)

/**
 * 侧栏的三段:「进行中」是当前对话(有任务时)和别的有任务在跑的对话;「置顶」是其余置顶了的对话,最近置顶的在前;
 * 「最近」是剩下的对话,最近改过的在前。每个对话只出现在一段里:置顶的对话有任务在跑时列在进行中(带图钉),跑完回到置顶。
 * [canSwitch] 为假(任务进行中、没开并行)时只有当前对话可点。
 */
fun drawerSections(
    all: List<ConversationSummary>,
    current: CurrentConversation,
    others: List<String>,
    otherTitle: (String) -> String?,
    canSwitch: Boolean,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): DrawerSections {
    val byId = all.associateBy { it.id }
    fun timeOf(id: String?) = byId[id]?.let { conversationTime(it.updatedAt, now, zone) }.orEmpty()
    fun pinned(id: String?) = byId[id]?.pinnedAt != null
    val running = buildList {
        if (current.running) add(DrawerConversation(current.id, current.title.ifBlank { tr(R.string.chat_new) }, current.subtitle, true, true, true, time = timeOf(current.id), pinned = pinned(current.id), site = byId[current.id]?.page?.host, branch = byId[current.id]?.branchOf != null))
        others.filter { it != current.id }.distinct().forEach { id ->
            val title = (byId[id]?.title ?: otherTitle(id))?.let(ChatCopy::plainTitle)?.ifBlank { null } ?: tr(R.string.drawer_running_task)
            add(DrawerConversation(id, title, tr(R.string.drawer_running), running = true, current = false, enabled = canSwitch, time = timeOf(id), pinned = pinned(id), site = byId[id]?.page?.host, branch = byId[id]?.branchOf != null))
        }
    }
    val runningIds = running.mapNotNull { it.id }.toSet()
    fun entry(s: ConversationSummary): DrawerConversation {
        val isCurrent = s.id == current.id
        return DrawerConversation(s.id, ChatCopy.plainTitle(s.title), if (s.running && s.elsewhere == null) tr(R.string.drawer_running) else elsewhereLine(s.elsewhere), false, isCurrent, canSwitch || isCurrent, conversationTime(s.updatedAt, now, zone), pinned = s.pinnedAt != null,
            site = s.page?.host, branch = s.branchOf != null)
    }
    val rest = all.filter { it.id !in runningIds }
    val pinnedRows = rest.filter { it.pinnedAt != null }.sortedByDescending { it.pinnedAt }.map(::entry)
    val recent = rest.asSequence().filter { it.pinnedAt == null }.take(MAX_RECENT).map(::entry).toList()
    return DrawerSections(running, recent, pinnedRows)
}

/** 别的设备上还没结局的对话在侧栏里的副标题(「在 Redmi 13C 上运行」);不是这种对话为空串。 */
fun elsewhereLine(device: String?): String = when {
    device == null -> ""
    device.isBlank() -> tr(R.string.chat_elsewhere)
    else -> tr(R.string.chat_elsewhere_on, device)
}

/** 对话的时间:今天写时刻,昨天写「昨天」,一周内写星期几,今年写几月几日,更早带年份。 */
fun conversationTime(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val t = Instant.ofEpochMilli(at).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val day: LocalDate = t.toLocalDate()
    val days = today.toEpochDay() - day.toEpochDay()
    return when {
        days <= 0L -> "%d:%02d".format(t.hour, t.minute)
        days == 1L -> tr(R.string.drawer_yesterday)
        days < 7L -> t.dayOfWeek.getDisplayName(DateTextStyle.SHORT, uiLocale())
        day.year == today.year -> tr(R.string.date_month_day, day.monthValue, day.month.getDisplayName(DateTextStyle.SHORT, uiLocale()), day.dayOfMonth)
        else -> tr(R.string.date_year_month_day, day.year, day.monthValue, day.month.getDisplayName(DateTextStyle.SHORT, uiLocale()), day.dayOfMonth)
    }
}

/** 侧栏顶上 Huanger 名字下面那行状态,和它是不是好的(绿点)还是要处理(橙点)。 */
fun readiness(check: Prerequisites.Check): Pair<String, Boolean> = when {
    !check.canStartTask -> tr(R.string.chat_cannot_start) to false
    !check.phoneReady -> tr(R.string.drawer_phone_not_ready) to false
    else -> tr(R.string.all_ready) to true
}

private const val MAX_RECENT = 50

/** 输入停下多久再扫正文;名字命中不等。 */
private const val SEARCH_DEBOUNCE_MS = 180L

/** 搜索拿到的原始命中;显示前再按此刻的置顶、运行、时间换成历史记录里的行。 */
private data class SearchOutcome(
    val query: String,
    val hits: List<ai.xianhuang.agent.chat.ConversationHit>,
    val searching: Boolean,
    val truncated: Boolean = false,
)

/**
 * 侧栏(按 Figma「闲晃 App 2.0」抽屉页面还原,浅色/深色):从左边滑出、右边圆角。从上到下:个人入口(头像·昵称·等级)、
 * 会员点数卡、手机操作没就绪时的「去准备」一行、「路书」「记忆」两张插画大卡、技能/浏览器/后台屏/晃友群一张菜单卡、
 * 运营配了时的活动横幅;内容多时整列可滚,最底下固定「设置」(有新版本时带小红点)。
 * 打开和关上由外面的抽屉管,这里只摆内容,点了什么交给回调。
 */
@Composable
fun ChatDrawer(
    check: Prerequisites.Check,
    sections: DrawerSections,
    canSwitch: Boolean,
    onNew: () -> Unit,
    onMemory: () -> Unit,
    onBrowser: () -> Unit,
    /** 功能卡第一行「技能」。 */
    onSkills: () -> Unit = {},
    onScreens: () -> Unit = {},
    onSettings: () -> Unit,
    onOpen: (DrawerConversation) -> Unit,
    /** 侧栏底部「设置」旁边的「安全中心」。 */
    onSafety: () -> Unit = {},
    /** 点晃儿状态卡:进账号页(点数、会员)。 */
    onAccount: () -> Unit = {},
    /** 点自己的资料卡:进个人主页。 */
    onProfile: () -> Unit = {},
    /** 「路书」插画大卡:我的贡献与路书广场。 */
    onLushu: () -> Unit = {},
    /** 「晃友群」:加群页或链接。 */
    onGroup: () -> Unit = {},
    /** 有新版本:「设置」带小红点。 */
    aboutDot: Boolean = false,
    /** 手机操作没就绪时那一行「去准备」:进手机操作设置页。 */
    onPrepare: () -> Unit = onAccount,
    /** 长按一条存过的对话:在它原地弹出操作菜单(置顶、改名、删除);带上那一行在窗口里的位置和大小。 */
    onActions: (DrawerConversation, Rect) -> Unit = { _, _ -> },
    /** 活动横幅;没有(后端没配)时不显示。 */
    banner: DrawerBanner? = null,
    /** 会员点数卡;默认按账号取([DrawerQuotaCard]),截图测试换成固定数据。 */
    quota: @Composable () -> Unit = { DrawerQuotaCard(onAccount) },
    /** 底部活动横幅;默认向后端取,没配、关着、取失败为 null(不显示)。界面测试直接传。 */
    eventBanner: ai.xianhuang.agent.account.EventBanner? = rememberEventBanner(),
    /** 点了活动横幅里的 App 内链接:参数是 `BizPage.encode` 的页面码。 */
    onEventPage: (String) -> Unit = {},
    /** 有没有进行中的大赛活动(有才显示大赛入口);默认向后端问,界面测试直接传。 */
    campaignLive: Boolean = rememberCampaignLive(),
    /** 点了大赛入口。 */
    onCampaign: () -> Unit = {},
) {
    val c = HuangerTheme.colors
    val pal = drawerPalette()
    val context = LocalContext.current
    // 没登录闲晃账号时为 null
    val bizPages = remember { ai.xianhuang.agent.ui.biz.BizWiring.pages(context) }
    // 设计稿:Figma「闲晃 App 2.0」抽屉页面(浅 4021:17775 / 深 4043:3302),宽 296,页底 page 色
    Column(
        // 深浅同宽同圆角(0.6.18,和历史记录同一套 [DrawerSheet])
        Modifier.fillMaxHeight().widthIn(max = DrawerSheet.Width).fillMaxWidth()
            .clip(DrawerSheet.StartShape)
            .background(pal.page, DrawerSheet.StartShape)
            .drawBehind { drawHuangDecor(pal.brand) }
            .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.navigationBars))
            .testTag("drawer"),
    ) {
        val scroll = rememberScrollState()
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (ai.xianhuang.agent.BuildConfig.STORE) {
                // 应用商店精简包:侧栏只留记忆(和设置);没有点数会员、路书、技能、浏览器、后台屏、晃友群、活动
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Column(Modifier.fillMaxWidth().clip(DrawerCardShape).background(pal.drawerCard)) {
                        MenuRow(DrawerIcon.Showcase, stringResource(R.string.memory_memory), Modifier.testTag("drawer-memory"), onMemory)
                    }
                }
            } else {
            DrawerProfileRow(bizPages, onProfile)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                quota()
                // 手机操作(或任务)还没就绪:一行提示,点了直接进手机操作设置页
                val (state, ok) = readiness(check)
                if (!ok) DrawerReadinessRow(state, onPrepare)
                // 稿 4021:18007:「路书」「记忆」两张插画大卡并排(插画取实例 4757:6405 / 4757:6416 里的图,浅深同图),间距 12,同高(系统字体调大时一起长高)
                Row(
                    Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(HuangerSpace.S12),
                ) {
                    DrawerShortcutCard(
                        R.drawable.drawer_lushu, stringResource(R.string.drawer_lushu), stringResource(R.string.drawer_lushu_hint),
                        Modifier.weight(1f).testTag("drawer-lushu"), onLushu,
                    )
                    DrawerShortcutCard(
                        R.drawable.drawer_memory, stringResource(R.string.memory_memory), stringResource(R.string.drawer_memory_hint),
                        Modifier.weight(1f).testTag("drawer-memory"), onMemory,
                    )
                }
                // 稿 SectionCard / 功能:技能、浏览器、后台屏、晃友群
                Column(Modifier.fillMaxWidth().clip(DrawerCardShape).background(pal.drawerCard)) {
                    MenuRow(DrawerIcon.Showcase, stringResource(R.string.memory_skills), Modifier.testTag("drawer-skills"), onSkills)
                    MenuRow(DrawerIcon.Browser, stringResource(R.string.drawer_browser), Modifier, onBrowser)
                    // 后台屏:看每个在跑的任务正在用哪个 App、实时画面
                    MenuRow(DrawerIcon.Backstage, stringResource(R.string.drawer_screens), Modifier.testTag("drawer-screens-entry"), onScreens)
                    MenuRow(DrawerIcon.Group, stringResource(R.string.drawer_group), Modifier.testTag("drawer-group"), onGroup)
                }
                // 稿「活动 Banner」:运营后台配的横幅(没配、关着、取失败不显示);界面测试可直接传本地图
                banner?.let { DrawerBannerCard(it) } ?: DrawerEventBanner(eventBanner, onEventPage)
                // AI Phone Use 大赛入口:有进行中的活动才显示(活动开发文档 3.1)
                if (campaignLive) DrawerCampaignBanner(onCampaign)
            }
            }
            // 对话列表挪到右边的历史记录了,外面现在传空;有内容时照旧接在入口下面
            DrawerConversations(sections, canSwitch, onOpen, onActions, onScreens)
            Box(Modifier.height(12.dp))
        }
        // 设置固定在侧栏最底下:上面一条 16 缩进的分隔线,下面图标 + 「设置」竖排(宽 88,稿高 56,系统字体调大时跟着长高);
        // 0.7.0.1 起「安全中心」(线条盾牌)和它并排,同样大小
        Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(pal.divider))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 20.dp).testTag("drawer-footer")) {
            Column(
                Modifier.width(88.dp).heightIn(min = 56.dp).clip(NavShape).clickable(role = Role.Button, onClick = onSettings),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            ) {
                Box {
                    DrawerIconView(DrawerIcon.Settings)
                    if (aboutDot) Box(Modifier.align(Alignment.TopEnd)) { UpdateDot() }
                }
                Text(stringResource(R.string.settings_title), style = HuangerType.Drawer.Caption, color = pal.textPrimary, maxLines = 1)
            }
            // 应用商店精简包不放安全中心:里面七条大多讲手机操作(付款保护、副屏隔离、读屏去隐私、密码箱),商店包没有这些能力
            if (!ai.xianhuang.agent.BuildConfig.STORE) Column(
                Modifier.width(88.dp).heightIn(min = 56.dp).clip(NavShape).clickable(role = Role.Button, onClick = onSafety).testTag("drawer-safety"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            ) {
                DrawerIconView(DrawerIcon.Safety)
                Text(stringResource(R.string.safety_center_title), style = HuangerType.Drawer.Caption, color = pal.textPrimary, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * 设计稿 MenuRow(浅 4534:6790 / 深 4534:6801 等):高 44(系统字体调大时跟着长高)、左右 16(深浅一样),
 * 图标 24(28 槽)+ 16 + 文字,行末 16 箭头(4×8 折线、1 宽,浅 #E5E5E5 / 深 #555555)。
 */
@Composable
private fun MenuRow(icon: DrawerIcon, text: String, modifier: Modifier, onClick: () -> Unit) {
    val pal = drawerPalette()
    Row(
        modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { DrawerIconView(icon) }
        Text(text, Modifier.weight(1f), style = HuangerType.Drawer.Menu, color = pal.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        DrawerArrow(pal.chevron)
    }
}

/** 侧栏里的对话分段(进行中、置顶、最近);放在可滚的一列里,不用懒加载。 */
@Composable
private fun DrawerConversations(
    sections: DrawerSections, canSwitch: Boolean,
    onOpen: (DrawerConversation) -> Unit, onActions: (DrawerConversation, Rect) -> Unit, onScreens: () -> Unit,
) {
    val c = HuangerTheme.colors
    if (sections.running.isNotEmpty()) {
        RunningLabel(onScreens)
        sections.running.forEach { ConversationEntry(it, onOpen, onActions) }
    }
    // 换不了对话时的说明放在第一段存着的对话(置顶或最近)上面
    @Composable fun busyNote() {
        if (!canSwitch) {
            Text(
                stringResource(R.string.drawer_busy), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 6.dp),
                style = HuangerType.Hint, color = c.ink3,
            )
        }
    }
    if (sections.pinned.isNotEmpty()) {
        SectionLabel(stringResource(R.string.drawer_pinned))
        busyNote()
        sections.pinned.forEach { ConversationEntry(it, onOpen, onActions) }
    }
    if (sections.recent.isNotEmpty()) {
        SectionLabel(stringResource(R.string.drawer_recent))
        if (sections.pinned.isEmpty()) busyNote()
        sections.recent.forEach { ConversationEntry(it, onOpen, onActions) }
    }
}

/** 「进行中」的段标题,右边一个「后台屏 ›」进后台屏页(只有有任务在跑时才有这一段)。 */
@Composable
private fun RunningLabel(onScreens: () -> Unit) {
    val c = HuangerTheme.colors
    Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.Bottom) {
        Box(Modifier.weight(1f)) { SectionLabel(stringResource(R.string.drawer_running)) }
        Row(
            Modifier.clip(NavShape).clickable(role = Role.Button, onClick = onScreens)
                .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 4.dp).testTag("drawer-screens"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(HuangerIcons.Screens, null, Modifier.size(14.dp), tint = c.ink3)
            Text(stringResource(R.string.drawer_screens), style = HuangerType.Hint, color = c.ink2)
            DirectionalIcon(HuangerIcons.Chevron, null, Modifier.size(10.dp), tint = c.ink3)
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text, Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 6.dp),
        style = HuangerType.Drawer.Section, color = HuangerTheme.colors.ink3,
    )
}

/**
 * 一条对话:点开它;长按(带一下振动)在原地弹出它的操作菜单(置顶、改名、删除)。换不了对话时(任务进行中、没开并行)点不开,长按照样能用。
 * 还没存进对话列表的(没有编号)没东西可改,不响应长按。置顶了的标题前有个小图钉。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationEntry(item: DrawerConversation, onOpen: (DrawerConversation) -> Unit, onActions: (DrawerConversation, Rect) -> Unit) {
    val c = HuangerTheme.colors
    val deletable = item.id != null
    val haptic = LocalHapticFeedback.current
    // 这一行在窗口里的位置和大小(不裁掉滚出列表的部分),菜单照它摆出抬起的那一行;只在回调里读,不引起重组
    val bounds = remember { mutableStateOf(Rect.Zero) }
    Column(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth()
            .onGloballyPositioned { bounds.value = Rect(it.positionInWindow(), it.size.toSize()) }
            .then(if (item.current) Modifier.cardSurface(c, NavShape) else Modifier)
            .clip(NavShape)
            .then(
                if (deletable) Modifier.combinedClickable(
                    onClickLabel = null,
                    onLongClickLabel = stringResource(R.string.drawer_actions),
                    // 和系统里长按一样振一下
                    onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onActions(item, bounds.value) },
                    onClick = { if (item.enabled) onOpen(item) },
                ) else Modifier.clickable(enabled = item.enabled, onClick = { onOpen(item) }),
            )
            .testTag("conversation-row")
            .alpha(if (item.enabled) 1f else 0.45f)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        ConversationRowContent(item)
    }
}

/** 一条对话里面的东西:进行中的小圆点、图钉、标题、时间,有副标题时下面一行。侧栏里那一行和长按抬起的那一张都用它。 */
@Composable
internal fun ConversationRowContent(item: DrawerConversation) {
    val c = HuangerTheme.colors
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (item.running) Box(Modifier.size(7.dp).background(c.accent, CircleShape))
            if (item.pinned) Icon(HuangerIcons.Pin, stringResource(R.string.drawer_pinned_mark), Modifier.size(14.dp).testTag("conversation-pin"), tint = c.ink3)
            if (item.branch) Icon(HuangerIcons.Route, stringResource(R.string.chat_branch_origin), Modifier.size(14.dp).testTag("conversation-branch"), tint = c.ink3)
            Text(item.title, Modifier.weight(1f, fill = item.site == null), style = HuangerType.Drawer.ConversationTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.site != null) {
                Text(
                    PageAskCopy.WEB, Modifier.background(c.accentSoft, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp).testTag("conversation-web"),
                    style = HuangerType.Drawer.ConversationTag, color = c.accent, maxLines = 1,
                )
                Box(Modifier.weight(1f))
            }
            if (item.time.isNotEmpty()) {
                Text(item.time, Modifier.padding(start = 5.dp).testTag("conversation-time"), style = HuangerType.Drawer.ConversationMeta, color = c.ink3, maxLines = 1, softWrap = false)
            }
        }
        val sub = item.subtitle.ifEmpty { item.site.orEmpty() }
        if (sub.isNotEmpty()) {
            Text(sub, Modifier.padding(top = 2.dp), style = HuangerType.Drawer.ConversationMeta, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 给对话改名:输入框里是现在的标题(整段选中,直接打字就替换);空的存不了,两头空白去掉。 */
@Composable
internal fun RenameConversationDialog(title: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var value by remember(title) { mutableStateOf(TextFieldValue(title, TextRange(0, title.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val ok = value.text.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.drawer_rename_title)) },
        text = {
            KeyboardDismissArea {
                OutlinedTextField(
                    value, { value = it }, Modifier.fillMaxWidth().focusRequester(focus).keepsKeyboard().testTag("rename-conversation-field"),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (ok) onSave(value.text.trim()) }),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value.text.trim()) }, Modifier.testTag("confirm-rename-conversation"), enabled = ok) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** 只删对话里的一个话题:那几轮聊天记录从手机上删掉,同一对话的其余部分留着。 */
@Composable
internal fun DeleteTopicDialog(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.history_delete_topic_title)) },
        text = { Text(stringResource(R.string.history_delete_topic_body, title)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm, Modifier.testTag("confirm-delete-topic"),
                colors = ButtonDefaults.textButtonColors(containerColor = HuangerTheme.colors.bad, contentColor = HuangerTheme.colors.onAccent),
            ) { Text(stringResource(R.string.confirm_delete)) }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(containerColor = HuangerTheme.colors.greySoft, contentColor = HuangerTheme.colors.ink2),
            ) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/**
 * 对话页进组合时侧栏的位置:[open](从侧栏进的页面刚退回来、或界面测试要它开着)时开着,
 * 否则沿用存下来的([saved],第一次进来没有就关着)。
 */
internal fun drawerValueOnEntry(saved: DrawerValue?, open: Boolean): DrawerValue =
    if (open) DrawerValue.Open else saved ?: DrawerValue.Closed

/** 对话页离开组合时存下的侧栏位置:从侧栏去别的页面([leaving])记成关着,其余照实存。 */
internal fun drawerValueToSave(current: DrawerValue, leaving: Boolean): DrawerValue =
    if (leaving) DrawerValue.Closed else current

/** 对话页上按返回要做的事,见 [chatBack]。 */
internal enum class ChatBack { ClearQuery, CloseHistory, CloseDrawer, Source, OpenDrawer, OpenHistory, LeaveApp }

/**
 * 对话页上按返回(0.7.3.19 用户定的):从哪一边滑的返回就拉出哪一边的抽屉——[edge] 是侧栏那边([BackEdge.Start])拉侧栏,
 * 历史记录那边([BackEdge.End])拉历史记录,不知道(三键导航的返回键)拉侧栏;拉出来时提示「再滑一次回到手机桌面」。
 * 返回拉出来的那个抽屉还开着([armed] 是它那一边)时,同一边再返回一次就离开 App(退到后台);从另一边返回是把它推回去。
 * 不是返回拉出来的(菜单按钮、手拖的)照旧:返回关上它。历史记录开着先清搜索词;对话是从别的页面打开的回那一页。
 */
internal fun chatBack(
    historyOpen: Boolean, hasQuery: Boolean, drawerOpen: Boolean, hasSource: Boolean, edge: BackEdge?, armed: BackEdge?,
): ChatBack = when {
    historyOpen && hasQuery -> ChatBack.ClearQuery
    historyOpen -> if (armed == BackEdge.End && edge != BackEdge.Start) ChatBack.LeaveApp else ChatBack.CloseHistory
    drawerOpen -> if (armed == BackEdge.Start && edge != BackEdge.End) ChatBack.LeaveApp else ChatBack.CloseDrawer
    hasSource -> ChatBack.Source
    edge == BackEdge.End -> ChatBack.OpenHistory
    else -> ChatBack.OpenDrawer
}

internal const val MENU_IN_MS = 200
internal const val MENU_OUT_MS = 140
internal val NavShape = RoundedCornerShape(12.dp)

/**
 * 对话页和它的侧栏:左上角菜单从左边滑出侧栏,外面一层遮罩;点遮罩、往左滑、按返回都关上。
 * 侧栏打开时才去读对话列表。从侧栏进别的页面再退回来,侧栏开着(原样回到进去之前);从别处进的页面退回来,侧栏关着。[content] 拿到「打开侧栏」放到菜单按钮上。
 */
@Composable
fun ChatWithDrawer(
    vm: ChatViewModel,
    check: Prerequisites.Check,
    reduceMotion: Boolean,
    conversations: () -> List<ConversationSummary>,
    /** 连归档的一起列(历史记录用:普通列表和归档视图从同一份里分)。 */
    archivedConversations: () -> List<ConversationSummary> = conversations,
    /** 存储里改过的对话(见 `ConversationStore.changes`);侧栏开着时别处存进来的对话也当场列出。 */
    conversationChanges: Flow<String> = emptyFlow(),
    /** 对话起好的标题。侧栏不再列对话(0.7.0.0 起不用),留着给调用方兼容。 */
    @Suppress("UNUSED_PARAMETER") conversationTitle: (String) -> String? = { null },
    onMemory: () -> Unit,
    onBrowser: () -> Unit,
    onScreens: () -> Unit = {},
    onSettings: () -> Unit,
    /** 侧栏底部「安全中心」。 */
    onSafety: () -> Unit = {},
    /** 侧栏功能卡「技能」。 */
    onSkills: () -> Unit = {},
    /** 侧栏晃儿状态卡:进账号页。 */
    onAccount: () -> Unit = {},
    /** 侧栏资料卡:进个人主页。 */
    onProfile: () -> Unit = {},
    /** 侧栏「路书」插画大卡。 */
    onLushu: () -> Unit = {},
    /** 侧栏「晃友群」。 */
    onGroup: () -> Unit = {},
    /** 侧栏「去准备」:手机操作没就绪时进设置页。 */
    onPrepare: () -> Unit = {},
    /** 侧栏活动横幅里的 App 内链接(`BizPage.encode` 页面码)。 */
    onEventPage: (String) -> Unit = {},
    /** 侧栏「AI Phone Use 大赛」入口。 */
    onCampaign: () -> Unit = {},
    /** 已不用:侧栏不再有「关于」与四个闲晃入口。只为 MainActivity 接线改完前还能编译,接好后删掉。 */
    /** 有新版本:侧栏「设置」带小红点。 */
    updateAvailable: Boolean = false,
    /** 一出来侧栏就开着(界面测试用)。 */
    startOpen: Boolean = false,
    /** 从侧栏进去的页面刚退回来:当场打开侧栏,回到进去之前的样子;打开后调 [onReopened]。 */
    reopen: Boolean = false,
    onReopened: () -> Unit = {},
    /** 对话是从别的页面(安排、晃儿提醒、后台屏)打开的:系统返回回到那一页,不打开侧栏。没有来源时为空。 */
    onBack: (() -> Unit)? = null,
    /** 历史记录搜索用的索引;为 null 时用 `ConversationStore.shared` 的那一份。 */
    search: ai.xianhuang.agent.chat.ConversationSearch? = null,
    /**
     * 侧栏盖在业务页(发现、安排、晃友、我的和它们的子页面)上,不是对话页(0.6.16.1):
     * 只认左边缘起手的右滑([drawerEdgeSwipe]),页面里的横向滚动、地图优先;不往左滑出历史记录;
     * 返回只在侧栏开着时关侧栏,关着时交给页面自己(回上一级)。侧栏里新对话、点开对话后调 [onShowChat] 回对话页。
     */
    overPage: Boolean = false,
    onShowChat: () -> Unit = {},
    /**
     * 用户此刻在副屏小窗里亲手操作(单屏接管、多屏某块屏接管、付款验证交在小窗上,见 [TakeoverSwipeLock.userOperating]):
     * 这期间横滑不拉侧栏和历史记录,手势都给副屏;交回后恢复。菜单按钮、返回照旧。
     */
    userOperatingPip: Boolean = false,
    content: @Composable (openDrawer: () -> Unit, openHistory: () -> Unit) -> Unit,
) {
    // 侧栏状态随对话页存取。从侧栏进别的页面时侧栏原样留着(不先关上,免得进页面前露出关着侧栏的对话页闪一下),
    // 只把存下的记成关着;退回来时 [reopen] 让恢复出来的状态直接是开着,第一帧侧栏就在原位,不重放开关动画
    val leaving = remember { booleanArrayOf(false) }
    val initiallyOpen = startOpen || reopen
    // 跟手抽屉(0.6.18,见 FollowDrawer):拖多少出来多少,蒙层和模糊跟着进度,松手过半打开
    val drawer = rememberSaveable(
        saver = Saver<FollowDrawerState, DrawerValue>(
            save = { drawerValueToSave(it.currentValue, leaving[0]) },
            restore = { FollowDrawerState(drawerValueOnEntry(it, initiallyOpen) == DrawerValue.Open) },
        ),
    ) { FollowDrawerState(drawerValueOnEntry(null, initiallyOpen) == DrawerValue.Open) }
    val history = remember { FollowDrawerState(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(reopen) {
        if (reopen) {
            // 兜底:对话页没离开组合时(状态不是新恢复的),等侧栏量好尺寸再当场打开(量好之前 snapTo 不生效)
            if (drawer.currentValue != DrawerValue.Open) {
                drawer.snapTo(DrawerValue.Open)
            }
            onReopened()
        }
    }
    val ui by vm.ui.collectAsState()
    val others by vm.otherRunning.collectAsState()
    fun close(then: () -> Unit = {}) {
        scope.launch {
            if (reduceMotion) drawer.snapTo(DrawerValue.Closed) else drawer.close()
        }
        scope.launch {
            if (reduceMotion) history.snapTo(DrawerValue.Closed) else history.close()
        }
        then()
    }
    /** 侧栏里新开 / 点开了一个对话:盖在业务页上时还要回到对话页。 */
    fun closeToChat(then: () -> Unit) = close { then(); if (overPage) onShowChat() }
    /**
     * 去别的页面:侧栏不动,新页面直接盖上来;存下的侧栏记成关着,只有退回来时由 [reopen] 打开。
     * 没真的离开(例如入口只弹了个提示)时侧栏照旧开着。
     */
    fun leave(go: () -> Unit) {
        // 盖在业务页上:去的可能还是业务页里的一页(个人主页、活动页)或只弹了提示,侧栏跟着关上
        if (overPage) return close(go)
        leaving[0] = true
        go()
    }
    // 没真的离开、之后侧栏关上了:不再按「去了别的页面」存
    LaunchedEffect(drawer.currentValue) { if (drawer.currentValue == DrawerValue.Closed) leaving[0] = false }
    // 拖动时进度每帧都变:只在「开没开」翻转时才重组整页
    val open by remember(drawer) { derivedStateOf { drawer.targetValue == DrawerValue.Open || drawer.isOpen } }
    val historyOpen by remember(history) { derivedStateOf { history.targetValue == DrawerValue.Open || history.isOpen } }
    // 露出来一点就要有内容(跟手拉出来时不能先看到空列表):历史记录的内容一直在(关着时也组合好、后台读好),露出来时再对一次
    val historyShown by remember(history) { derivedStateOf { historyOpen || history.visible } }
    /** 历史记录搜索框里的字和已经拿到的结果。 */
    var query by remember { mutableStateOf("") }
    var searchOutcome by remember { mutableStateOf<SearchOutcome?>(null) }
    // 对话页上返回(侧滑),由 [chatBack] 决定(0.7.3.19 用户定的):从左缘滑的返回拉出左边侧栏,从右缘滑的拉出右边历史记录,
    // 拉出来时提示一句;同一边再滑一次离开 App(退到后台,和桌面返回一样)。不是返回拉出来的抽屉,返回照旧关上它
    // (0.6.14 RC1 vivo Y37:以前直接退到桌面);对话是从别的页面打开的([onBack] 不为空)回到那一页。
    // 对话页里面板、画中画等自己的返回在内层,先于这里处理
    val activity = LocalContext.current.findActivity()
    val backContext = LocalContext.current
    val latestBack by rememberUpdatedState(onBack)
    val pageLtr = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Ltr
    // 刚被系统接走的那一滑是从哪边起手的(见 [BackSwipeEdge]);返回到的时候用掉
    val backSwipe = remember { BackSwipeEdge() }
    // 返回拉出来、提示过「再滑一次回桌面」的那一边;那个抽屉一关上就作废
    var armed by remember { mutableStateOf<BackEdge?>(null) }
    LaunchedEffect(open, historyOpen) {
        if ((armed == BackEdge.Start && !open) || (armed == BackEdge.End && !historyOpen)) armed = null
    }
    // 系统接走那一滑时正跟着手指出来的抽屉(系统不报返回手势区的手机上,见 [chatSwipeFollow]):停在原地等返回,
    // 返回到了从那里接着拉开;等不到(手势没放成返回)就收回去
    var parked by remember { mutableStateOf<FollowDrawerState?>(null) }
    LaunchedEffect(parked) {
        val d = parked ?: return@LaunchedEffect
        d.park()
        kotlinx.coroutines.delay(ChatSwipe.BackHoldMs)
        d.close(reduceMotion)
        parked = null
    }
    BackHandler(enabled = !overPage) {
        val back = latestBack
        val edge = backSwipe.take(android.os.SystemClock.uptimeMillis())
        val waiting = parked
        parked = null
        /** 返回拉出一边的抽屉,提示再来一次就回桌面;[d] 从现在的位置(可能已跟着手指出来一截)接着拉开。 */
        fun pull(d: FollowDrawerState, side: BackEdge) {
            armed = side
            val hint = when (edge) {
                null -> R.string.chat_back_again
                else -> if ((edge == BackEdge.Start) == pageLtr) R.string.chat_back_again_left else R.string.chat_back_again_right
            }
            android.widget.Toast.makeText(backContext, hint, android.widget.Toast.LENGTH_SHORT).show()
            scope.launch { if (reduceMotion) d.snapTo(DrawerValue.Open) else d.open() }
        }
        val action = chatBack(historyOpen, query.isNotEmpty(), open, back != null, edge, armed)
        // 停在半路等返回的那个抽屉,这次返回不是拉它的:收回去
        val pulled = when (action) { ChatBack.OpenDrawer -> drawer; ChatBack.OpenHistory -> history; else -> null }
        if (waiting != null && waiting !== pulled) scope.launch { waiting.close(reduceMotion) }
        when (action) {
            ChatBack.ClearQuery -> query = ""
            ChatBack.CloseHistory -> scope.launch { if (reduceMotion) history.snapTo(DrawerValue.Closed) else history.close() }
            ChatBack.CloseDrawer -> scope.launch { if (reduceMotion) drawer.snapTo(DrawerValue.Closed) else drawer.close() }
            ChatBack.Source -> back?.invoke()
            ChatBack.OpenDrawer -> pull(drawer, BackEdge.Start)
            ChatBack.OpenHistory -> pull(history, BackEdge.End)
            ChatBack.LeaveApp -> {
                armed = null
                activity?.moveTaskToBack(true)
                // 回来时是干净的对话页:等退到后台的动画过去再把抽屉收起,不在离开的那一下闪
                scope.launch {
                    kotlinx.coroutines.delay(ChatSwipe.LeaveSettleMs)
                    drawer.snapTo(DrawerValue.Closed); history.snapTo(DrawerValue.Closed)
                }
            }
        }
    }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(conversationChanges) { conversationChanges.collect { revision++ } }
    val deleted by vm.deleted.collectAsState()
    /** 长按了的那条和它在窗口里的位置;菜单开着(收起的动画放完才清掉)。 */
    var acting by remember { mutableStateOf<Pair<DrawerConversation, Rect>?>(null) }
    /** 菜单出现的进度:0 是没有,1 是完全出来;关了动画时直接到位。 */
    val lift = remember { Animatable(0f) }
    LaunchedEffect(acting) {
        if (acting != null) {
            if (reduceMotion) lift.snapTo(1f) else lift.animateTo(1f, tween(MENU_IN_MS, easing = HuangerMotion.Decelerate))
        }
    }
    /** 收起菜单:倒着放一遍出现的动画,放完再清掉;[then] 当场做(改名、删除的弹窗不用等菜单收完)。 */
    fun closeMenu(then: () -> Unit = {}) {
        then()
        scope.launch {
            if (reduceMotion) lift.snapTo(0f) else lift.animateTo(0f, tween(MENU_OUT_MS, easing = HuangerMotion.Decelerate))
            acting = null
        }
    }
    /** 正在改名的那条。 */
    var renaming by remember { mutableStateOf<DrawerConversation?>(null) }
    /** 正在给哪个对话换人格(对话编号);没有为 null。 */
    var pickingPersona by remember { mutableStateOf<String?>(null) }
    /** 正在导出的对话(编号、标题);导出对话框开着。 */
    var exporting by remember { mutableStateOf<Pair<String, String>?>(null) }
    /** 要删的那条和删它会连带什么;确认弹窗开着。 */
    var confirming by remember { mutableStateOf<Pair<DrawerConversation, DeleteImpact>?>(null) }
    var confirmingTopic by remember { mutableStateOf<DrawerConversation?>(null) }
    /** 历史记录里的多选:选中的对话编号;为 null 时不在多选。 */
    var selecting by remember { mutableStateOf<Set<String>?>(null) }
    /** 多选后要删的那几条和它们合起来会连带什么;确认弹窗开着。 */
    var confirmingMany by remember { mutableStateOf<Pair<Set<String>, DeleteImpact>?>(null) }
    /** 历史记录的归档视图;历史记录关上就退出。 */
    var archivedView by remember { mutableStateOf(false) }
    /** 搜索结果的归档筛选;历史记录关上回到「全部」。 */
    var searchFilter by remember { mutableStateOf(SearchArchiveFilter.All) }
    /** 批量归档的结果;在底部停留几秒。 */
    var archiveBatch by remember { mutableStateOf<ArchiveBatch?>(null) }
    LaunchedEffect(archiveBatch) { if (archiveBatch != null) { kotlinx.coroutines.delay(3_000); archiveBatch = null } }
    /** 刚归档的那一条;底部给几秒钟的「撤销」。 */
    var archiveUndo by remember { mutableStateOf<ArchiveUndo?>(null) }
    LaunchedEffect(archiveUndo) { if (archiveUndo != null) { kotlinx.coroutines.delay(4_000); archiveUndo = null } }
    /** 归档一条并给一次「撤销」;没归档成功(有任务在跑)就不提示。 */
    fun archiveWithUndo(id: String, title: String) {
        if (vm.archiveConversation(id)) archiveUndo = ArchiveUndo(id, title)
    }
    // 历史记录关上就退出多选、清空搜索,并放掉正文缓存;打开时按需拉取别的设备的对话(距上次至少 5 分钟,见 RecordCloud)
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(historyOpen) {
        if (historyOpen) {
            (appContext as? ai.xianhuang.agent.HuangerApp)?.recordCloud?.onConversationListOpened()
        } else {
            selecting = null
            archivedView = false
            searchFilter = SearchArchiveFilter.All
            archiveUndo = null
            query = ""
            searchOutcome = null
            search?.clear()
        }
    }
    val menuOpen = acting != null
    Box(if (overPage) Modifier.fillMaxSize() else Modifier.fillMaxSize().trackBackSwipe(backSwipe, pageLtr)) {
        FollowDrawerHost(
            drawer,
            // 深浅主题统一黑色半透明遮罩，保留底下页面可见;深浅和后面的模糊都跟着拉出来的程度走
            scrimColor = DrawerSheet.Scrim,
            reduceMotion = reduceMotion,
            // 菜单开着时后面整屏(对话页和侧栏)模糊(安卓 12 起;更早的只变暗),无障碍也只读菜单
            modifier = if (!menuOpen) Modifier else Modifier
                .then(
                    if (GlassBlurSupported) Modifier.graphicsLayer {
                        val r = MenuBlur.toPx() * lift.value
                        renderEffect = if (r >= 0.5f) BlurEffect(r, r, TileMode.Clamp) else null
                    } else Modifier,
                )
                .clearAndSetSemantics {},
            drawerContent = {
                // 对话列表 0.6.x 起挪到右边的历史记录,这里不再读对话(以前每次露出侧栏都在主线程把每个对话读一遍、却不显示)
                val canSwitch = vm.canSwitch()
                ChatDrawer(
                    check, DrawerSections(emptyList(), emptyList()), canSwitch,
                    onNew = { closeToChat { vm.newConversation() } },
                    onMemory = { leave(onMemory) },
                    onSkills = { leave(onSkills) },
                    onSettings = { leave(onSettings) },
                    onSafety = { leave(onSafety) },
                    onBrowser = { leave(onBrowser) },
                    onScreens = { leave(onScreens) },
                    onAccount = { leave(onAccount) },
                    onProfile = { leave(onProfile) },
                    onLushu = { leave(onLushu) },
                    onGroup = { leave(onGroup) },
                    onPrepare = { leave(onPrepare) },
                    onEventPage = { code -> leave { onEventPage(code) } },
                    onCampaign = { leave(onCampaign) },
                    aboutDot = updateAvailable,
                    onActions = { item, bounds -> if (item.id != null) acting = item to bounds },
                    onOpen = { item ->
                        closeToChat {
                            val id = item.id
                            when {
                                id == null || id == ui.conversationId -> Unit
                                item.running -> vm.switchTo(id)
                                else -> vm.openConversation(id)
                            }
                        }
                    },
                )
            },
        ) {
            val openHistory: () -> Unit = { drawerTrace("drawer.tap.end"); scope.launch { if (reduceMotion) history.snapTo(DrawerValue.Open) else history.open() } }
            val openMenu: () -> Unit = { drawerTrace("drawer.tap.start"); scope.launch { if (reduceMotion) drawer.snapTo(DrawerValue.Open) else drawer.open() } }
            // 右边的历史记录:同一个跟手抽屉从结束边出来
            val historyCurrentId by remember { derivedStateOf { ui.conversationId } }
            val outerDir = androidx.compose.ui.platform.LocalLayoutDirection.current
            run {
                FollowDrawerHost(
                    history,
                    scrimColor = DrawerSheet.Scrim,
                    reduceMotion = reduceMotion,
                    fromEnd = true,
                    drawerContent = {
                        run {
                            val draftList by vm.draftConversations.collectAsState()
                            // 对话列表和每段对话的话题在后台读(ConversationStore 有内存缓存,冷启动后已预热),不在主线程读盘:
                            // 点开、拉开历史记录的第一帧就动,先用上次读到的,读完当场换上(0.7.0.0 侧栏性能)
                            val store = ai.xianhuang.agent.chat.ConversationStore.shared(LocalContext.current)
                            var loaded by remember { mutableStateOf(HistoryData.Empty) }
                            // 关着时也读(进对话页就读好,存储有改动就更新);打开时再对一次。读到的和上次一样时不重组
                            LaunchedEffect(historyShown, revision) {
                                loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    traced("history.list") {
                                        val list = archivedConversations()
                                        HistoryData(list, list.associate { s -> s.id to runCatching { store.topics(s.id) }.getOrDefault(emptyList()) },
                                            list.associate { s -> s.id to runCatching { store.topicActive(s.id) }.getOrDefault(emptyMap()) })
                                    }
                                }
                            }
                            val history = loaded.list
                            val all = remember(history, draftList) { vm.withDrafts(history, draftList) }
                            val canSwitch = vm.canSwitch()
                            // 只看当前对话的编号:跑任务时 ui 每个进度都变,整份读进来会让历史记录跟着一起重组(拖动中也是)
                            val currentId = historyCurrentId
                            val busy = vm.busy()
                            val running = remember(others, currentId, busy) { (others + listOfNotNull(currentId.takeIf { busy })).toSet() }
                            val rows = remember(all, deleted, running, currentId, loaded) {
                                // 刚开、还没存下一轮的对话(例如无关的话自动新开的)不在存储的列表里:在跑就补一行,标题用任务原话
                                val listed = all.map { it.id }.toSet()
                                val fresh = running.filter { it !in listed && it !in deleted }.mapNotNull { id ->
                                    vm.goalOf(id)?.let { g -> ai.xianhuang.agent.chat.ConversationSummary(id, g, System.currentTimeMillis(), null, null, null) }
                                }
                                topicRows(fresh + all.filter { it.id !in deleted }, { id -> loaded.topics[id].orEmpty() }, running, currentId, { id -> loaded.active[id].orEmpty() })
                            }
                            // 选着的对话开始跑任务、或被删了:当场从选中里拿掉
                            val (activeRows, archivedRows) = remember(rows) { splitArchived(rows) }
                            val pick = selecting?.let { it intersect selectableIds(if (archivedView) archivedRows else activeRows) }
                            // 搜索(移植自上游 Mika #459/#494/#566):名字先出,正文扫完整体换掉;历史记录关上就清空
                            val engine = search ?: store.search
                            val candidates = remember(activeRows, archivedRows, searchFilter) { searchCandidates(searchPool(activeRows, archivedRows, searchFilter)) }
                            LaunchedEffect(historyOpen, query, revision, candidates, engine) {
                                val q = query.trim()
                                if (!historyOpen || q.isEmpty() || candidates.isEmpty()) {
                                    searchOutcome = null
                                    return@LaunchedEffect
                                }
                                searchOutcome = SearchOutcome(q, engine.titleMatches(q, candidates), searching = true)
                                kotlinx.coroutines.delay(SEARCH_DEBOUNCE_MS)
                                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engine.search(q, candidates) }
                                searchOutcome = SearchOutcome(q, result.hits, searching = false, truncated = result.truncated)
                            }
                            val searchView = searchOutcome?.takeIf { it.query == query.trim() }?.let { o ->
                                val now = System.currentTimeMillis()
                                HistorySearch(searchRows(o.hits, rows) { conversationTime(it, now) }, o.searching, o.truncated)
                            }
                            HistoryPanel(
                                activeRows, canSwitch,
                                onNew = { closeToChat { vm.newConversation() } },
                                onOpen = { row ->
                                    closeToChat {
                                        val id = row.conversationId
                                        when {
                                            id == ui.conversationId -> Unit
                                            row.conversationId in others -> vm.switchTo(id)
                                            else -> vm.openConversation(id)
                                        }
                                    }
                                },
                                onActions = { row, bounds ->
                                    val s = all.firstOrNull { it.id == row.conversationId } ?: return@HistoryPanel
                                    // 归档视图里长按的是整段对话(只列最后一个话题那一行),不按话题删
                                    acting = DrawerConversation(s.id, ChatCopy.plainTitle(if (row.start > 0) row.title else s.title), "", row.running, row.current, true, pinned = s.pinnedAt != null,
                                        topicStart = row.start.takeIf { it > 0 && !row.running && !archivedView }, archived = s.archivedAt != null) to bounds
                                },
                                selected = pick,
                                onToggle = { id -> selecting = selecting?.let { if (id in it) it - id else it + id } },
                                onSelectAll = {
                                    val ids = selectableIds(if (archivedView) archivedRows else activeRows)
                                    selecting = if (pick != null && pick.containsAll(ids)) emptySet() else ids
                                },
                                onExitSelect = { selecting = null },
                                onDeleteSelected = { if (!pick.isNullOrEmpty()) confirmingMany = pick to vm.deleteImpact(pick) },
                                query = query,
                                onQueryChange = { query = it },
                                search = searchView,
                                archivedRows = archivedRows,
                                archivedView = archivedView,
                                onOpenArchive = { selecting = null; query = ""; archivedView = true },
                                onExitArchive = { selecting = null; archivedView = false },
                                onArchiveSwipe = { row -> archiveWithUndo(row.conversationId, row.title) },
                                onArchiveSelected = {
                                    val ids = pick.orEmpty()
                                    if (ids.isNotEmpty()) {
                                        val n = vm.archiveConversations(ids)
                                        archiveBatch = ArchiveBatch(n, ids.size - n)
                                        selecting = null
                                    }
                                },
                                onUnarchiveSelected = {
                                    val ids = pick.orEmpty()
                                    if (ids.isNotEmpty()) {
                                        vm.unarchiveConversations(ids)
                                        selecting = null
                                    }
                                },
                                archiveUndo = archiveUndo,
                                onUndoArchive = {
                                    val undo = archiveUndo
                                    archiveUndo = null
                                    undo?.let { vm.unarchiveConversation(it.id) }
                                },
                                archiveBatch = archiveBatch,
                                searchFilter = searchFilter,
                                onSearchFilterChange = { searchFilter = it },
                                onOpenResult = { row ->
                                    closeToChat {
                                        val id = row.conversationId
                                        val event = row.eventId
                                        when {
                                            event != null -> vm.openConversationAt(id, event, running = id in others)
                                            id == ui.conversationId -> Unit
                                            id in others -> vm.switchTo(id)
                                            else -> vm.openConversation(id)
                                        }
                                    }
                                },
                            )
                        }
                    },
                ) {
                    // 输入框里起手的手势(拖光标、拖选区、长按选字)不拉抽屉:输入框用 chatSwipeExempt 登记进来(0.7.3.3)
                    val swipeGuard = remember { ChatSwipeGuard() }
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalLayoutDirection provides outerDir,
                        LocalChatSwipeGuard provides swipeGuard,
                    ) {
                        // 能横向滚的内容(宽表格、代码块)先自己处理;没被吃掉的横向滑动按方向开抽屉
                        val ltr = outerDir == androidx.compose.ui.unit.LayoutDirection.Ltr
                        // 业务页上:只认左边缘起手的右滑,页面里的横向滚动、地图、RN 页优先(见 DrawerEdgeSwipe)
                        // 跟手:起手往哪边滑就拉哪一个抽屉(往右左侧栏、往左历史记录),拖多少出来多少,松手过半打开
                        // 你在副屏小窗里亲手操作(接管)时横滑归副屏,不拉侧栏/历史记录;交回后恢复(见 TakeoverSwipeLock)
                        Box(when {
                            !TakeoverSwipeLock.swipeEnabled(userOperatingPip) -> Modifier.fillMaxSize()
                            overPage -> Modifier.fillMaxSize().drawerEdgeSwipe(!drawer.isOpen, drawer, reduceMotion)
                            else -> Modifier.fillMaxSize().chatSwipeFollow(ltr, drawer, history, reduceMotion, swipeGuard) { parked = it }
                        }) {
                            content(openMenu, openHistory)
                            // 业务页上侧栏开着时返回先关侧栏:开着时才组合,比页面自己的返回处理晚注册、先接到
                            if (overPage && (open || historyOpen)) BackHandler { close() }
                        }
                    }
                }
            }
        }
        acting?.let { (item, bounds) ->
            val id = item.id ?: return@let
            ConversationMenu(
                item, bounds, progress = { lift.value },
                onPin = { closeMenu { vm.setPinned(id, !item.pinned) } },
                onRename = { closeMenu { renaming = item } },
                onDelete = { closeMenu { if (item.topicStart != null) confirmingTopic = item else confirming = item to vm.deleteImpact(id) } },
                onDismiss = { closeMenu() },
                // 只有历史记录里长按才能进多选(侧栏现在不列对话);在跑任务的那条进去后不勾上
                onSelect = if (historyOpen && item.topicStart == null) ({ closeMenu { selecting = if (item.running) emptySet() else setOf(id) } }) else null,
                // 在跑任务的、还没存过的草稿不能归档;已归档的给「取消归档」
                onArchive = if (item.topicStart == null && (item.archived || (!item.running && vm.isSaved(id)))) ({
                    closeMenu { if (item.archived) vm.unarchiveConversation(id) else archiveWithUndo(id, item.title) }
                }) else null,
                // 换这个对话的人格:存过的对话才有(草稿还没有编号);从下一句起生效
                onPersona = if (item.topicStart == null && vm.isSaved(id)) ({ closeMenu { pickingPersona = id } }) else null,
                // 导出:存下过消息的对话才有(移植自上游 Mika 58c031215 的对话页「⋯ › 导出」)
                onExport = if (item.topicStart == null && vm.isSaved(id)) ({ closeMenu { exporting = id to item.title } }) else null,
            )
        }
    }
    exporting?.let { (id, title) -> ConversationExportDialog(id, title, onDismiss = { exporting = null }) }
    pickingPersona?.let { id ->
        val personas = (androidx.compose.ui.platform.LocalContext.current.applicationContext as ai.xianhuang.agent.HuangerApp).personas
        val ctx = androidx.compose.ui.platform.LocalContext.current
        PersonaPickerDialog(personas, vm.personaOf(id),
            onPick = { pid ->
                pickingPersona = null
                if (vm.setPersona(id, pid)) android.widget.Toast.makeText(ctx, ctx.getString(R.string.persona_chat_applied), android.widget.Toast.LENGTH_SHORT).show()
            },
            onDismiss = { pickingPersona = null })
    }
    renaming?.let { item ->
        RenameConversationDialog(
            item.title,
            onSave = { t ->
                renaming = null
                item.id?.let { vm.renameConversation(it, t) }
            },
            onDismiss = { renaming = null },
        )
    }
    confirming?.let { (item, impact) ->
        DeleteConversationDialog(
            item.title, impact,
            onConfirm = { withPlans ->
                confirming = null
                item.id?.let { vm.deleteConversation(it, withPlans) }
            },
            onDismiss = { confirming = null },
        )
    }
    confirmingMany?.let { (ids, impact) ->
        DeleteConversationDialog(
            null, impact,
            onConfirm = { withPlans ->
                confirmingMany = null
                selecting = null
                // 走和单条删除同一条路(ConversationDeleter):停任务、删工作区和记录
                vm.deleteConversations(ids, withPlans)
            },
            onDismiss = { confirmingMany = null },
            count = ids.size,
        )
    }
    confirmingTopic?.let { item ->
        DeleteTopicDialog(item.title,
            onConfirm = {
                confirmingTopic = null
                val id = item.id; val start = item.topicStart
                if (id != null && start != null) vm.deleteTopic(id, start)
            },
            onDismiss = { confirmingTopic = null })
    }
}

/** 大赛入口显示与否:先用本机记的上次结果,再向后端问一次。 */
@androidx.compose.runtime.Composable
internal fun rememberCampaignLive(): Boolean {
    val context = LocalContext.current
    val live by androidx.compose.runtime.produceState(ai.xianhuang.agent.account.CampaignEntryStore.cached(context)) {
        value = ai.xianhuang.agent.account.CampaignEntryStore.refresh(context)
    }
    return live
}

/** 侧栏活动横幅:先用内存里一分钟内取过的那份,再向后端取;失败为 null。 */
@androidx.compose.runtime.Composable
internal fun rememberEventBanner(): ai.xianhuang.agent.account.EventBanner? {
    val banner by androidx.compose.runtime.produceState(ai.xianhuang.agent.account.EventBannerStore.cached()) {
        value = ai.xianhuang.agent.account.EventBannerStore.fetch()
    }
    return banner
}

/** 抓 trace 时的标记(量点了到动起来的延迟);没在抓时几乎不花钱。 */
internal fun drawerTrace(name: String) {
    if (android.os.Trace.isEnabled()) { android.os.Trace.beginSection(name); android.os.Trace.endSection() }
}

internal inline fun <T> traced(name: String, block: () -> T): T {
    android.os.Trace.beginSection(name)
    try { return block() } finally { android.os.Trace.endSection() }
}

/** 历史记录用的一份对话列表和各对话的话题(后台读好)。 */
internal data class HistoryData(
    val list: List<ConversationSummary>, val topics: Map<String, List<ai.xianhuang.agent.chat.Topic>>,
    /** 各对话里每个话题最后一轮的时间(回到过旧话题的才有,见 ConversationStore.topicActive)。 */
    val active: Map<String, Map<Int, Long>> = emptyMap(),
) {
    companion object { val Empty = HistoryData(emptyList(), emptyMap()) }
}
