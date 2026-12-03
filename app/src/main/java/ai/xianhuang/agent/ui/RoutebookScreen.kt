package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.components.XhLinearProgress
import ai.xianhuang.agent.account.MyRoutes
import ai.xianhuang.agent.account.MyShare
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.routebook.Load
import ai.xianhuang.agent.routebook.MyRoutesViewModel
import ai.xianhuang.agent.routebook.AutoShareSetting
import ai.xianhuang.agent.routebook.PendingShare
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.routebook.PlazaTab
import ai.xianhuang.agent.routebook.PlazaViewModel
import ai.xianhuang.agent.routebook.CardPlazaViewModel
import ai.xianhuang.agent.routebook.MyCardsViewModel
import ai.xianhuang.agent.core.biz.LevelLabel
import ai.xianhuang.agent.ui.biz.MedalArt
import ai.xianhuang.agent.ui.biz.MembershipLook
import ai.xianhuang.agent.ui.biz.TrackInfo
import ai.xianhuang.agent.ui.biz.MedalImage
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerCard
import ai.xianhuang.agent.routebook.RouteShareFlow
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.components.SearchField
import ai.xianhuang.agent.ui.components.SegmentedControl
import ai.xianhuang.agent.ui.components.SelectChip
import ai.xianhuang.agent.ui.components.FilterMenu
import ai.xianhuang.agent.ui.components.TopBar
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerSpace
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import android.widget.Toast
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** 路书页里「我的贡献」四格:点哪格,下面的列表就换成哪一类。 */
enum class Contribution { Shared, Published, Helped, Pioneer }

/**
 * 路书页(0.6.5,侧栏大卡片进来):把「我的路书」和「路书广场」合成一页,从上到下——
 * 1. 开路人勋章:等级、积分、离下一级还差多少;
 * 2. 我的路书贡献:分享 / 已发布 / 帮助他人 / 开路四格,点一格下面列出对应的路书(最多 3 行,可展开);
 * 3. 补分享(最近办成还没分享的);
 * 4. 路书广场:热门 / 最新、搜索、按 App 和场景筛选,点开看摘要;
 * 5. 路书分享相关开关(从设置页挪来)。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutebookScreen(
    mine: MyRoutesViewModel,
    plaza: PlazaViewModel,
    appLabel: (String) -> String,
    onBack: () -> Unit,
    onSignIn: () -> Unit,
    onSharePending: (PendingShare) -> Unit = {},
    /** 「无法分享」里点「重新检查」;没给时不显示按钮。 */
    /** 「录制路书」入口:没给(预览、测试)时不显示。 */
    onRecord: (() -> Unit)? = null,
    /** 点顶上一枚徽章:打开这枚勋章的详情(参数是成长线 code);没给(没登录、预览)时徽章不可点。 */
    onBadge: ((String) -> Unit)? = null,
    /** 会员成长线(开路人、修路人卡的等级与进度);没给(没登录、预览)或取失败为 null,卡片退回路书接口的数据。 */
    memberTracks: (suspend () -> List<TrackInfo>?)? = null,
    /**
     * 上次取到的会员成长线(按账号,内存 + 本机文件,见 [AccountSnapshot]):进页首帧先画它;内存没有时先读文件再取网络。
     * 没给(预览、测试)时不缓存。0.7.1:替代 0.7.0.3 只在进程内存里的 TrackCache,冷启动后第一次进页也不闪。
     */
    trackCache: ai.xianhuang.agent.routebook.AccountSnapshot<List<TrackInfo>>? = null,
    /** 0.6.19.0:「路书自动分享」开关;没给(预览、测试)时不显示页内开启引导。 */
    autoShare: AutoShareSetting? = null,
    /** 0.7.2 广场卡片流(场景条 / App / 结果筛选、详情含举报);没给(老测试)时退回老的广场列表。 */
    cards: CardPlazaViewModel? = null,
    /** 0.7.2 我的路书(我分享的 / 我用过的);没给时退回老的我的路书。 */
    myCards: MyCardsViewModel? = null,
    /** 「用这个」「再用一次」:记一次使用,新开对话把卡片发进去;没给时按钮不显示。 */
    onUseCard: ((ai.xianhuang.agent.account.cardui.RouteCard) -> Unit)? = null,
) {
    // 局部主题覆盖我的路书与广场列表；广场整本书详情仍保持原样。
    val state by mine.state.collectAsState()
    val pending by mine.pendingShares.collectAsState()
    val ui by plaza.ui.collectAsState()
    val context = LocalContext.current
    var withdrawing by remember { mutableStateOf<MyShare?>(null) }
    var opened by remember { mutableStateOf<MyShare?>(null) }
    LaunchedEffect(mine) { mine.load() }
    LaunchedEffect(plaza) { plaza.start() }
    LaunchedEffect(mine) {
        mine.notices.collect { n ->
            val text = when (n) {
                is MyRoutesViewModel.Notice.Withdrawn -> context.getString(R.string.rb_withdrawn_n, n.count)
                is MyRoutesViewModel.Notice.Failed -> context.getString(R.string.rb_failed, n.message ?: context.getString(R.string.rb_failed_generic))
                MyRoutesViewModel.Notice.Shared -> context.getString(R.string.rb_shared_mine)
                MyRoutesViewModel.Notice.AlreadyShared -> context.getString(R.string.rb_already_shared)
            }
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        }
    }
    // 0.7.2:新信息架构「广场 | 我的路书」,卡片接口;没给卡片 VM(老截图测试)时退回老的列表
    val cardUi = cards?.ui?.collectAsState()?.value
    val myCardUi = myCards?.ui?.collectAsState()?.value
    LaunchedEffect(cards) { cards?.start() }
    LaunchedEffect(myCards) { myCards?.load() }
    LaunchedEffect(cards) {
        cards?.notices?.collect { n ->
            val text = when (n) {
                CardPlazaViewModel.Notice.Reported -> context.getString(R.string.rbc_report_done)
                CardPlazaViewModel.Notice.AlreadyReported -> context.getString(R.string.rbc_report_again)
                is CardPlazaViewModel.Notice.Failed -> context.getString(R.string.rb_failed, n.message ?: context.getString(R.string.rb_failed_generic))
            }
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(myCards) {
        myCards?.notices?.collect { n ->
            val text = when (n) {
                is MyRoutesViewModel.Notice.Withdrawn -> context.getString(R.string.rb_withdrawn_n, n.count)
                is MyRoutesViewModel.Notice.Failed -> context.getString(R.string.rb_failed, n.message ?: context.getString(R.string.rb_failed_generic))
                MyRoutesViewModel.Notice.Shared -> context.getString(R.string.rb_shared_mine)
                MyRoutesViewModel.Notice.AlreadyShared -> context.getString(R.string.rb_already_shared)
            }
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        }
    }
    val cardDetail = cardUi?.detail
    val detail = ui.detail
    val anyDetail = detail != null || cardDetail != null
    val closeAny = { if (cardDetail != null) cards?.closeDetail() else plaza.closeDetail() }
    var tab by rememberSaveable { mutableStateOf(0) }
    BackHandler(enabled = anyDetail) { closeAny() }
    ai.xianhuang.agent.ui.xh.XhPage(enabled = !anyDetail) {
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            TopBar(if (anyDetail) stringResource(R.string.rb_plaza_title) else RoutebookCopy.TITLE, HuangerIcons.Back,
                { if (anyDetail) closeAny() else onBack() }, stringResource(R.string.back))
            if (cardDetail != null && cards != null) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = HuangerSpace.Page)) {
                    Spacer(Modifier.height(HuangerSpace.S4))
                    when (cardDetail) {
                        is Load.Ready -> RouteCardDetail(cardDetail.data, cardUi.scenes, onUseCard?.let { u -> { u(cardDetail.data) } }, cards::toggleLike) { r ->
                            cards.report(cardDetail.data, r, null)
                        }
                        Load.Loading -> EmptyNote(stringResource(R.string.rb_loading))
                        is Load.Error -> EmptyNote(stringResource(R.string.rbc_removed))
                    }
                    Spacer(Modifier.height(HuangerSpace.S24))
                }
                return@Column
            }
            if (detail != null) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = HuangerSpace.Page)) {
                    Spacer(Modifier.height(HuangerSpace.S4))
                    when (detail) {
                        is Load.Ready -> PlazaDetailBody(detail.data, appLabel, plaza::toggleLike)
                        Load.Loading -> EmptyNote(stringResource(R.string.rb_loading))
                        is Load.Error -> EmptyNote(stringResource(R.string.rb_error, detail.message ?: stringResource(R.string.rb_failed_generic)))
                    }
                }
                return@Column
            }
            val refreshing = (state as? Load.Ready)?.refreshing == true || (ui.items as? Load.Ready)?.refreshing == true ||
                (cardUi?.items as? Load.Ready)?.refreshing == true
            PullToRefreshBox(refreshing, { mine.load(pull = true); if (cards != null) cards.refresh() else plaza.refresh(); myCards?.load() }, Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = HuangerSpace.Page).testTag("routebook"),
                ) {
                    Spacer(Modifier.height(HuangerSpace.S4))
                    // 录制路书:自己示范一遍生成路书(不用先登录也能录,分享时再登录)
                    if (onRecord != null) GroupCard(Modifier.testTag("rb-record")) {
                        ListRow(null, stringResource(R.string.rec_entry), stringResource(R.string.rec_entry_note), first = true,
                            leading = RoutebookIcon, leadingWidth = 28.dp, onClick = onRecord) {
                            HuangerButton(stringResource(R.string.rec_entry_go), onRecord, size = ButtonSize.Medium)
                        }
                    }
                    // 1. 开路人 / 修路人等级和徽章
                    val ready = (state as? Load.Ready)?.data
                    // 0.7.1:进页先用上次取到的成长线(按账号,内存 + 本机文件);内存没有先读文件,再取网络。
                    // 两份数据(我的路书、成长线)都有着落之前画骨架,不画会被换掉的「开路人勋章 / 修路人」占位字
                    val tracksState by androidx.compose.runtime.produceState(
                        RoutebookCopy.TrackLoad(trackCache?.peek(), settled = memberTracks == null || trackCache?.peek() != null),
                        ready, memberTracks, trackCache,
                    ) {
                        if (value.tracks == null && trackCache != null) {
                            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { trackCache.read() } }.getOrNull()
                                ?.let { value = RoutebookCopy.TrackLoad(it, settled = true) }
                        }
                        // 网络慢时骨架最多等 [RoutebookCopy.TRACKS_WAIT_MS],之后按路书接口的数据画,取到再换
                        val giveUp = launch { kotlinx.coroutines.delay(RoutebookCopy.TRACKS_WAIT_MS); if (!value.settled) value = value.copy(settled = true) }
                        if (memberTracks != null) {
                            val fresh = runCatching { memberTracks() }.getOrNull()
                            giveUp.cancel()
                            if (fresh != null) runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { trackCache?.write(fresh) } }
                            value = RoutebookCopy.TrackLoad(fresh ?: value.tracks, settled = true)
                        }
                    }
                    if (RoutebookCopy.badgesPending(state, tracksState)) LevelBadgesSkeleton()
                    else LevelBadges(ready, tracksState.tracks, onBadge, (myCardUi?.shared as? Load.Ready)?.data)
                    // 2. 广场 / 我的路书(0.7.2:广场在前)
                    ai.xianhuang.agent.ui.xh.XhTabsSecondary(listOf(stringResource(R.string.rb_tab_plaza), stringResource(R.string.rb_tab_mine)), tab, { tab = it },
                        tags = listOf("rb-tab-plaza", "rb-tab-mine"))
                    Spacer(Modifier.height(HuangerSpace.S8))
                    if (tab == 0) {
                        if (cards != null && cardUi != null) {
                            CardFilters(cardUi, cards::scene, { a -> cards.apps(listOfNotNull(a)) }, cards::outcome, cards::sort)
                            Spacer(Modifier.height(HuangerSpace.S8))
                            CardList(cardUi, cards::open, { c -> onUseCard?.invoke(c) }, cards::more, cards::refresh)
                        } else {
                            ai.xianhuang.agent.ui.xh.XhTabs(
                                listOf(stringResource(R.string.rb_plaza_hot), stringResource(R.string.rb_plaza_new), stringResource(R.string.rb_plaza_likes)),
                                ui.tab.ordinal, { plaza.select(PlazaTab.entries[it]) }, tags = listOf("rb-tab-hot", "rb-tab-new", "rb-tab-likes"),
                            )
                            Box(Modifier.padding(top = 8.dp, bottom = 8.dp)) {
                                SearchField(ui.query, plaza::search, stringResource(R.string.rb_plaza_search), Modifier.testTag("rb-search"), onSubmit = plaza::submitSearch)
                            }
                            PlazaFilters(ui, appLabel, plaza::filterApp, {})
                            Spacer(Modifier.height(HuangerSpace.S8))
                            PlazaList(ui, appLabel, plaza::open, plaza::more, plaza::refresh)
                        }
                    } else if (myCards != null && myCardUi != null) {
                        AutoShareBanner(autoShare)
                        MyCardsSection(myCardUi, cardUi?.scenes, { c -> cards?.open(c) }, myCards::share, { c -> onUseCard?.invoke(c) },
                            { tab = 0 }, onSignIn, myCards::scene)
                    } else when (val s = state) {
                        Load.Loading -> MineSkeleton()
                        is Load.Error -> if (s.signedOut) SignInPrompt(stringResource(R.string.rb_not_signed_in), onSignIn)
                            else Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                                EmptyNote(stringResource(R.string.rb_error, s.message ?: stringResource(R.string.rb_failed_generic)))
                                HuangerButton(stringResource(R.string.retry), mine::load, kind = ButtonKind.Secondary, size = ButtonSize.Small)
                            }
                        is Load.Ready -> {
                            AutoShareBanner(autoShare)
                            MineSection(s.data, appLabel, pending, onSharePending, { opened = it })
                        }
                    }
                    Spacer(Modifier.height(HuangerSpace.S24))
                }
            }
        }
    }
    }
    // 单击一条先看详情;撤回在详情里(再确认一次)或长按。已发布的能去广场看整本书
    opened?.let { item ->
        MyShareDetailDialog(item, appLabel, { opened = null }, { withdrawing = it },
            onPlaza = { s -> s.bookId?.let { plaza.open(ai.xianhuang.agent.account.PlazaItem(it, s.task, s.packageName, s.appName, s.steps)) } },
            onShare = mine::share)
    }
    withdrawing?.let { item ->
        AlertDialog(
            onDismissRequest = { withdrawing = null },
            title = { Text(stringResource(R.string.rb_withdraw_one_title)) },
            text = { Text(stringResource(R.string.rb_withdraw_one_text)) },
            confirmButton = { TextButton({ withdrawing = null; mine.withdraw(item) }) { Text(stringResource(R.string.rb_offer_withdraw)) } },
            dismissButton = { TextButton({ withdrawing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** 我的路书:没开自动分享时页内引导开启,点按钮 → 确认 → 直接开(以服务端为准),不跳设置页。开着时不显示。 */
@Composable
internal fun AutoShareBanner(sw: AutoShareSetting?) {
    if (sw == null) return
    val ctl = rememberAutoShareControl(sw)
    if (ctl.on) return
    GroupCard(Modifier.testTag("rb-auto-share-banner")) {
        ListRow(null, stringResource(R.string.rb_auto_share_banner), stringResource(R.string.rb_auto_share_banner_note), first = true,
            leading = RoutebookIcon, leadingWidth = 28.dp) {
            HuangerButton(stringResource(R.string.rb_auto_share_enable), { ctl.toggle(true) }, Modifier.testTag("rb-auto-share-enable"), size = ButtonSize.Small)
        }
    }
}

@Composable
internal fun MineSection(
    data: MyRoutes, appLabel: (String) -> String, pending: List<PendingShare>, onSharePending: (PendingShare) -> Unit,
    onOpen: (MyShare) -> Unit = {},
) {
    val c = HuangerTheme.colors
    // 1. 总览:有效路书 / 帮助他人 / 开路(我当开路人的路书数)。0.7.0.1 起不再显示累计返点:返点只给活动参赛者
    HuangerCard(Modifier.padding(bottom = 12.dp).testTag("rb-overview")) {
        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(
                RoutebookCopy.valid(data.items).toString() to stringResource(R.string.rb_valid),
                data.summary.helped.toString() to RoutebookCopy.label(Contribution.Helped),
                data.summary.pioneer.toString() to RoutebookCopy.label(Contribution.Pioneer),
            ).forEachIndexed { i, (v, k) ->
                // 三格之间一条细竖线,数字用等宽数字,换数时不跳
                if (i > 0) Box(Modifier.width(0.5.dp).height(30.dp).background(c.hair))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(v, style = HuangerType.Title.copy(fontSize = 24.sp, lineHeight = 30.sp, fontFeatureSettings = "tnum"), color = c.accent, maxLines = 1)
                    Text(k, Modifier.padding(top = 2.dp), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = c.ink2, maxLines = 1)
                }
            }
        }
    }
    // 2. 列表:状态 + App 筛选。老的分享记录(MyShare)没有场景字段,不做场景筛选(0.7.2.x 去掉按标题关键词猜场景)
    var status by rememberSaveable { mutableStateOf(MineFilter.All) }
    var app by rememberSaveable { mutableStateOf<String?>(null) }
    // 状态 / App 两个下拉菜单并排一行,不再把选项一排排全铺开;App 只列认得名字的(不出现包名)
    val appOptions = AppNames.filterOptions(RoutebookCopy.apps(data.items), appLabel)
    if (app != null && appOptions.none { it.first == app }) app = null
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("rb-mine-filters"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterMenu(stringResource(R.string.rb_filter_status),
            listOf<Pair<MineFilter?, String>>(null to stringResource(R.string.rb_filter_all)) +
                MineFilter.entries.filter { it != MineFilter.All }.map { it to stringResource(it.label) },
            status.takeIf { it != MineFilter.All }, { status = it ?: MineFilter.All }, Modifier.weight(1f).testTag("rb-filter-status"))
        if (appOptions.size > 1) FilterMenu(RoutebookCopy.APP, listOf<Pair<String?, String>>(null to stringResource(R.string.rb_plaza_all_apps)) + appOptions,
            app, { app = it }, Modifier.weight(1f).testTag("rb-filter-app"))
    }
    val shares = if (!status.cloud) emptyList() else RoutebookCopy.mineRows(data.items, status, app)
    val pend = RoutebookCopy.pendingRows(pending, status, app)
    GroupCard(Modifier.testTag("rb-mine-list")) {
        if (shares.isEmpty() && pend.isEmpty()) EmptyNote(stringResource(R.string.rb_mine_empty))
        pend.forEachIndexed { i, p ->
            ListRow(null, p.title.ifBlank { "—" }, shareDay(p.at), first = i == 0, leading = RoutebookIcon, leadingWidth = 28.dp, onClick = { onSharePending(p) }) {
                HuangerButton(stringResource(R.string.rb_offer_go), { onSharePending(p) }, size = ButtonSize.Small)
            }
        }
        shares.forEachIndexed { i, it -> ShareRow(it, i == 0 && pend.isEmpty(), appLabel, onOpen) }
    }
    if (pend.isNotEmpty()) FooterNote(stringResource(R.string.rb_pending_note))
}

/**
 * 我的路书列表的状态筛选(0.6.19.0 三态,用户只看得到后两态):已生成 = 服务器存档,用户无感知,不列;
 * 待分享 = 生成并通过第二模型检查、还没分享的;已分享 = 手动或自动分享成功的(即已发布,无人工审核)。
 * [name] 是测试标签(rb-filter-<name>),不改。
 */
enum class MineFilter(val label: Int) {
    All(R.string.rb_filter_all), Pending(R.string.rb_filter_pending), Published(R.string.rb_filter_shared);

    /** 这一项列云端的分享记录。 */
    val cloud: Boolean get() = true
}

/**
 * 顶部两枚徽章左右并排,开路人和修路人用同一张卡 [RouteMedalCard](0.7.2 起两条线同一口径,契约 I-3):
 * 等级、积分、进度都读会员成长线 [tracks](新门槛随 thresholds 下发),没有再用 `me/cards` 的 lines;
 * 下面一行「分享办成 N 次」/「分享卡住 N 次」取 `me/cards` 的 summary。整张卡点进勋章详情(复用 BadgePage)。
 */
@Composable
internal fun LevelBadges(data: MyRoutes?, tracks: List<TrackInfo>? = null, onBadge: ((String) -> Unit)? = null, cards: ai.xianhuang.agent.account.cardui.MyCardsPage? = null) {
    val c = HuangerTheme.colors
    // 我的路书还没取到(加载中、没登录、出错)时两枚都不可点
    val open = onBadge?.takeIf { data != null || cards != null }
    val pTrack = tracks?.firstOrNull { it.code == MedalArt.ROUTE_PIONEER }
    val fTrack = tracks?.firstOrNull { it.code == MedalArt.ROUTE_FIXER }
    val pioneer = RouteCardCopy.lineMedal(MedalArt.ROUTE_PIONEER, pTrack?.name?.ifBlank { null } ?: RoutebookCopy.PIONEER_NAME, pTrack, cards?.lines?.pioneer,
        stringResource(R.string.rbc_line_pioneer_count, cards?.summary?.achieved ?: 0))
    val fixer = RouteCardCopy.lineMedal(MedalArt.ROUTE_FIXER, fTrack?.name?.ifBlank { null } ?: RoutebookCopy.FIXER, fTrack, cards?.lines?.fixer,
        stringResource(R.string.rbc_line_fixer_count, cards?.summary?.failed ?: 0))
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).testTag("rb-badges"), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RouteMedalCard(pioneer, Modifier.weight(1f).fillMaxHeight().testTag("rb-level"), "rb-level", open?.let { { it(MedalArt.ROUTE_PIONEER) } })
        RouteMedalCard(fixer, Modifier.weight(1f).fillMaxHeight().testTag("rb-fixer"), "rb-fixer", open?.let { { it(MedalArt.ROUTE_FIXER) } })
    }
    Text(RoutebookCopy.UPGRADE + "\n" + stringResource(R.string.rbc_reset_note), Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 14.dp).testTag("rb-level-upgrade"),
        style = if (ai.xianhuang.agent.ui.xh.LocalXhTokens.current != null) ai.xianhuang.agent.ui.xh.XhType.Body11 else HuangerType.Hint, color = c.accent)
}

/**
 * 两枚勋章卡的骨架(0.7.1):冷启动后第一次进页、本机缓存还没读到时画它,版式和 [RouteMedalCard] 一样高,
 * 只有灰块,不写任何会被换掉的文字(以前先写「开路人勋章 / 修路人」「正在读取…」,再跳成「· 未解锁」)。
 */
@Composable
internal fun LevelBadgesSkeleton() {
    val loading = stringResource(R.string.rb_loading)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).testTag("rb-badges-skeleton")
        .semantics(mergeDescendants = true) { contentDescription = loading },
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(2) { MedalCardSkeleton(Modifier.weight(1f).fillMaxHeight()) }
    }
    Box(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 14.dp)) { SkeletonBar(0.8f, 11.dp) }
}

@Composable
private fun MedalCardSkeleton(modifier: Modifier) {
    HuangerCard(modifier) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(88.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(72.dp).clip(CircleShape).background(HuangerTheme.colors.greySoft)) }
            Spacer(Modifier.height(8.dp)); SkeletonBar(0.7f, 18.dp)
            Spacer(Modifier.height(4.dp)); SkeletonBar(0.45f, 14.dp)
            Spacer(Modifier.height(10.dp)); SkeletonBar(1f, 4.dp)
            Spacer(Modifier.height(8.dp)); SkeletonBar(0.55f, 14.dp)
        }
    }
}

@Composable
private fun SkeletonBar(fraction: Float, height: androidx.compose.ui.unit.Dp) {
    Box(Modifier.fillMaxWidth(fraction).height(height).clip(RoundedCornerShape(4.dp)).background(HuangerTheme.colors.greySoft))
}

/** 「我的路书」列表还没数据(冷启动缓存也没读到)时的骨架:三行灰条,不写「正在读取…」。 */
@Composable
internal fun MineSkeleton() {
    val loading = stringResource(R.string.rb_loading)
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("rb-mine-skeleton")
        .semantics(mergeDescendants = true) { contentDescription = loading }) {
        repeat(3) {
            HuangerCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Column(Modifier.padding(14.dp)) { SkeletonBar(0.75f, 16.dp); Spacer(Modifier.height(6.dp)); SkeletonBar(0.4f, 12.dp) }
            }
        }
    }
}

/** 03·Icons「图标 · 抽屉」routebook-28:录制入口、自动分享引导、待分享条目左边。 */
private val RoutebookIcon: @Composable () -> Unit = { ai.xianhuang.agent.ui.xh.XhIconImage(ai.xianhuang.agent.ui.xh.XhIcon.Routebook) }

/**
 * 路书页一枚勋章卡的内容(开路人、修路人同一套版式,各用自己的数据和单位):[title]「开路人 L3」/「修路人 · 未解锁」,
 * [count]「开路 4 本」/「修过 1 本」,[progress] 进度那一行(开路人「6 / 12 分」;修路人没有,为 null),
 * [gap]「距 L4 还差 6 分」/「距 L2 还差 3 本」(到顶「已达到最高等级」,没有等级数据时为 null),[fraction] 本级进度(没有数据为 null)。
 * [artLevel]、[lit] 选勋章图(勋章图画到 L10,更高级沿用 L10 的图,0 级用 1 级灰图)。
 */
data class RouteMedal(
    val code: String, val title: String, val count: String, val progress: String?, val gap: String?, val fraction: Float?, val artLevel: Int, val lit: Boolean,
)

/**
 * 一枚勋章的卡:上面图(亮着时背后一圈很淡的品牌色光),下面名字、累计、进度条、还差多少,两张卡逐项对齐。
 * [onClick] 给了整张卡可点(按下有水波,读屏读作「按钮,<名字>,查看勋章详情」),右上角一个小箭头提示能点进去。
 */
@Composable
internal fun RouteMedalCard(m: RouteMedal, modifier: Modifier, tag: String, onClick: (() -> Unit)?) {
    val c = HuangerTheme.colors
    val label = RoutebookCopy.badgeA11y("${m.title} · ${m.count}")
    // 点按区域是整张卡(半宽、约 170dp 高,远大于 44dp);卡片自己把内容裁在圆角里,水波不出角
    HuangerCard(modifier) {
        Box(if (onClick == null) Modifier.fillMaxSize() else Modifier.fillMaxSize().testTag("rb-badge-open-${m.code}")
            .clickable(onClickLabel = RoutebookCopy.BADGE_OPEN, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label }) {
            Column(
                Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(c.accent.copy(alpha = if (m.lit) 0.10f else 0.04f), Color.Transparent)))
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 图区固定 88:亮着的那张背后有 88 的光圈,不固定的话两张卡的名字、累计会上下错开
                Box(Modifier.size(88.dp), contentAlignment = Alignment.Center) {
                    if (m.lit) Box(Modifier.size(88.dp).background(Brush.radialGradient(listOf(c.accent.copy(alpha = 0.16f), Color.Transparent)), CircleShape))
                    // 按等级重建:MedalImage 换图时会留着上一级的图
                    key(m.artLevel, m.lit) { MedalImage(m.code, m.artLevel, m.lit, 72.dp, Modifier.testTag("$tag-medal")) }
                }
                Text(m.title, Modifier.padding(top = 8.dp).testTag("$tag-title"), style = HuangerType.BodyStrong.copy(lineBreak = LineBreak.Heading),
                    color = c.ink, textAlign = TextAlign.Center, maxLines = 1)
                Text(m.count, Modifier.padding(top = 2.dp).testTag("$tag-count"), style = HuangerType.Hint, color = c.ink3, textAlign = TextAlign.Center, maxLines = 1)
                Spacer(Modifier.weight(1f))
                m.progress?.let { Text(it, Modifier.padding(top = 8.dp).testTag("$tag-points"), style = HuangerType.Hint, color = c.ink3, textAlign = TextAlign.Center, maxLines = 1) }
                XhLinearProgress({ m.fraction ?: 0f }, Modifier.fillMaxWidth().padding(top = 10.dp).height(4.dp).testTag("$tag-progress"))
                Text(m.gap ?: "", Modifier.padding(top = 6.dp).testTag("$tag-gap"), style = HuangerType.Hint, color = c.ink3, textAlign = TextAlign.Center, maxLines = 1)
            }
            if (onClick != null) XhIcon16Image(XhIcon16.Chevron, Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 8.dp), color = ai.xianhuang.agent.ui.xh.XhTokens.current.chevron)
        }
    }
}

/** 路书页的文字;选哪类贡献列哪些路书(纯函数,单测覆盖)。 */
object RoutebookCopy {
    /** 有效路书:待分享和已分享的。 */
    fun valid(items: List<MyShare>): Int = items.count { it.pending || it.shared }

    /** 路书页的会员成长线:[tracks] 当前能画的(缓存或新取到的),[settled] 已经有着落(读到缓存、取到、取失败,或本页不取)。 */
    data class TrackLoad(val tracks: List<TrackInfo>?, val settled: Boolean)

    /** 没有缓存时骨架最多等会员成长线多久(毫秒)。 */
    const val TRACKS_WAIT_MS = 2500L

    /**
     * 勋章卡要不要先画骨架(0.7.1):「我的路书」还在 Loading(本机缓存也没读到),或成长线还没着落时画骨架;
     * 两样都有着落才画文字,首帧的文字就是最终的,不会从「开路人勋章 / 修路人」跳成「· 未解锁」。
     * 没登录、出错时不等,照常画(卡片不可点)。
     */
    fun badgesPending(mine: Load<MyRoutes>, tracks: TrackLoad): Boolean = mine is Load.Loading || (mine is Load.Ready && !tracks.settled)

    /** 两枚勋章卡下面一行:怎么升级(0.7.2 新规则,不再写「被别人用上」、本数)。 */
    const val UPGRADE = "分享办成的计开路人积分，分享卡住的计修路人积分"
    const val PIONEER_NAME = "开路人"

    const val FIXER = "修路人"

    fun mineRows(items: List<MyShare>, f: MineFilter, app: String?): List<MyShare> = items.filter {
        when (f) {
            // 服务端只给待分享 / 已分享两态(路书 v3);别的(老缓存里的状态)不列
            MineFilter.All -> it.pending || it.shared
            MineFilter.Pending -> it.pending
            MineFilter.Published -> it.shared
        } && (app == null || it.packageName == app)
    }.sortedByDescending { it.at }

    /** 「待分享」:能分享、等用户确认的(全部 / 待分享两项里列)。按 App 筛时不列(本机这些没有 App 归属)。 */
    fun pendingRows(p: List<PendingShare>, f: MineFilter, app: String?): List<PendingShare> =
        if (app != null || (f != MineFilter.All && f != MineFilter.Pending)) emptyList() else p

    /** 列表里出现过的 App(包名 → 服务端给的名字),给 App 筛选用。 */
    fun apps(items: List<MyShare>): List<Pair<String, String?>> =
        items.filter { it.packageName.isNotBlank() }.map { it.packageName to it.appName }
            .groupBy({ it.first }, { it.second }).map { (k, v) -> k to v.firstOrNull { it != null } }

    const val TITLE = "路书"
    const val CONTRIB = "我的路书贡献"
    const val PIONEER = "开路人勋章"
    const val BADGE_OPEN = "查看勋章详情"

    /** 徽章卡给读屏的说法:名字(换行并成空格)加「查看勋章详情」。 */
    fun badgeA11y(title: String): String = "${title.replace('\n', ' ')}，$BADGE_OPEN"
    const val APP = "App"

    fun label(k: Contribution) = when (k) {
        Contribution.Shared -> "分享过"
        Contribution.Published -> "已发布"
        Contribution.Helped -> "帮助他人"
        Contribution.Pioneer -> "开路"
    }


    fun listTitle(k: Contribution, d: MyRoutes): String = when (k) {
        Contribution.Shared -> "分享过的路书"
        Contribution.Published -> "已进入路书广场的路书"
        Contribution.Helped -> "帮到别人的路书 · 共被用 ${d.items.sumOf { it.uses }} 次"
        Contribution.Pioneer -> "我开路的路书 · 共 ${d.summary.pioneer} 本"
    }

    fun empty(k: Contribution): String = when (k) {
        Contribution.Shared -> "还没有分享过路书。任务办成后，结果下面点「分享成路书」"
        Contribution.Published -> "还没有进入广场的路书。审核通过后会出现在这里"
        Contribution.Helped -> "还没有人用过你的路书"
        Contribution.Pioneer -> "还没有开路的路书。第一个走通、分享成路书，你就是开路人"
    }

    fun note(k: Contribution): String = when (k) {
        Contribution.Shared -> "长按或点一条可以撤回；撤回后不再给别人参考。"
        Contribution.Published -> "已发布的路书在路书广场可见，只展示步骤摘要，不含你的账号和隐私内容。"
        Contribution.Helped -> "别的晃友做同样的事时参考了你的路书，这里按被用次数排。"
        Contribution.Pioneer -> "你第一个走通的路书，计开路人积分。"
    }
}
