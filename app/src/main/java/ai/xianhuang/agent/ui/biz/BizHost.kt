package ai.xianhuang.agent.ui.biz

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.components.HuangerLogo
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** RN `host.memberAction` 的额外动作名:打开「账号与会员」(活动页邀请榜看邀请码、报名前看手机号)。不进 [MemberAction],会员中心不显示它。 */
const val ACCOUNT_ACTION = "Account"

/** 业务页面取数据的入口;容器 [BizHost] 提供,页面里用 `LocalBizPages.current`。 */
val LocalBizPages = staticCompositionLocalOf<BizPages> { error("BizPages 未提供:业务页面要放在 BizHost 里") }

/** 页面状态里的一次性提示弹成 toast。 */
@Composable
fun NoticeToast(source: Noticing) = NoticeToast(source.notice, source::noticeShown)

@Composable
fun NoticeToast(notice: kotlinx.coroutines.flow.StateFlow<String?>, shown: () -> Unit) {
    val context = LocalContext.current
    val n by notice.collectAsState()
    LaunchedEffect(n) {
        n?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show(); shown() }
    }
}

/**
 * 二级页面容器:按 [nav] 当前页画页面;在 Tab 根页面上时底部 5 个 Tab(中间「晃儿」回对话页)。
 * 返回键先在容器里退,退空了调 [onExit](回到进来之前的那一页,一般是对话页)。
 */
@Composable
fun BizHost(
    pages: BizPages,
    nav: BizNavigator,
    onExit: () -> Unit,
    onHuanger: () -> Unit,
    me: MeActions,
    /** 安排(时间线、重复的)里「看对话」、晃友 › 晃儿提醒里点本机提醒:回到对话页打开那个对话。 */
    onOpenConversation: (String) -> Unit,
    /**
     * 同 [onOpenConversation],另带定位串([ai.xianhuang.agent.ui.ChatFocus]):打开后滚到那条消息并闪烁(晃儿通知、安排点进来,0.6.17)。
     * 0.7.2.1 起必填:原来的默认值把定位串丢掉,只打开对话停在末尾(0721 线上「交物业费」提醒)。
     */
    onOpenConversationAt: (String, String?) -> Unit,
    /** 回对话页并把一句话填进输入框(今日路线为空时的「让晃儿帮你排一条」);默认只回对话页。 */
    onAskHuanger: (String) -> Unit = { onHuanger() },
    /** 回对话页并替用户直接发出一句话(本人草稿路线详情的「发布」);发不出时由宿主退回填进输入框。默认同 [onAskHuanger]。 */
    onSendToHuanger: (String) -> Unit = onAskHuanger,
    /**
     * 日程页专用:回对话页,新开一个空对话把这句话填进输入框(不碰当前对话里在跑的任务和问题卡)。
     * 只透传给日程页([PlanScreen]),路线、会员中心等仍用 [onAskHuanger]。默认同 [onAskHuanger]。
     */
    onScheduleAsk: (String) -> Unit = onAskHuanger,
    /** 日程页专用:同 [onScheduleAsk],但在新对话里直接开始任务。默认同 [onSendToHuanger]。 */
    onScheduleSend: (String) -> Unit = onSendToHuanger,
    /** 会员中心「分享路书」:打开路书页(我的路书、未分享的、路书广场),返回回到业务页;默认回对话页。 */
    onLushu: () -> Unit = onHuanger,
    /** 活动页(RN `host.memberAction('Account')`):打开「账号与会员」(邀请码、登录手机号);默认回对话页。 */
    onAccount: () -> Unit = onHuanger,
    /**
     * 按住底栏晃儿(参数是按下处的屏幕坐标):宿主回对话页、新开空对话,由对话页接着听(见 `HeldVoiceRelay`)。
     * 为 null 时晃儿只能点。
     */
    onHuangerHold: ((Offset) -> Unit)? = null,
    /** 点了情境气泡「要…，按住直接说」:回对话页新开一个空对话。默认同 [onHuanger]。 */
    onHuangerBlank: () -> Unit = onHuanger,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberImagePicker()
    // 开发者选项「业务页用 React Native」:开着时已迁到 RN 的页面(RnBizPages)用 RN,关着完全是旧 Compose 页
    val flags = remember(context) { ai.xianhuang.agent.settings.FeatureFlags.get(context) }
    val rnOn by remember(flags) { flags.rnBizPagesChanges() }.collectAsState(flags.rnBizPages())
    BackHandler { if (!nav.back()) onExit() }
    val back: () -> Unit = { if (!nav.back()) onExit() }
    val open: (BizPage) -> Unit = nav::push
    val toast: (String) -> Unit = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    val discover = remember(pages) { DiscoverState(pages, scope) }
    // RN 版发现页:这次 BizHost 的标识(换了 RN 页就从头来,同 DiscoverState 跟着 BizHost 建)和一次性的页签请求
    val discoverHost = remember(pages) { java.util.UUID.randomUUID().toString() }
    var discoverTabRequest by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val requestDiscoverTab: (DiscoverTab) -> Unit = { t ->
        discover.selectTab(t)
        discoverTabRequest = RnBizPages.nextTabRequest(t, discoverTabRequest)
        nav.selectTab(BizTab.Discover)
    }
    // 会员中心「推荐行动」:投稿进情报站,分享路书进路书页,办事回晃儿对话
    val memberAction: (MemberAction) -> Unit = { a ->
        when (a) {
            MemberAction.SubmitTip -> nav.push(BizPage.Tips)
            MemberAction.ShareLushu -> onLushu()
            MemberAction.AskHuanger -> onHuanger()
        }
    }
    // RN 版安排页的「时间线 | 重复的」:页面切换报给 nav.planView,从外面切到「重复的」时让页面换过去
    val planSync = remember(nav) { RnPlanViewSync(nav.planView) }
    LaunchedEffect(planSync) { androidx.compose.runtime.snapshotFlow { nav.planView }.collect(planSync::observed) }
    // RN 业务页经原生桥做的导航,交给这个容器;容器不在了就撤掉
    val latestHuanger by androidx.compose.runtime.rememberUpdatedState(onHuanger)
    val latestConversation by androidx.compose.runtime.rememberUpdatedState(onOpenConversation)
    val latestConversationAt by androidx.compose.runtime.rememberUpdatedState(onOpenConversationAt)
    val latestSettings by androidx.compose.runtime.rememberUpdatedState(me.onSettings)
    val latestExit by androidx.compose.runtime.rememberUpdatedState(onExit)
    val latestMemberAction by androidx.compose.runtime.rememberUpdatedState(memberAction)
    val latestAccount by androidx.compose.runtime.rememberUpdatedState(onAccount)
    val latestAsk by androidx.compose.runtime.rememberUpdatedState(onAskHuanger)
    val latestSend by androidx.compose.runtime.rememberUpdatedState(onSendToHuanger)
    androidx.compose.runtime.DisposableEffect(nav) {
        val navigator = BizRnNavigator(nav, onExit = { latestExit() }, onHuanger = { latestHuanger() },
            onConversation = { latestConversation(it) }, onSettings = { latestSettings() },
            onPlanView = { planSync.reported(it, nav) },
            onMemberAction = { name ->
                if (name == ACCOUNT_ACTION) latestAccount()
                else MemberAction.entries.firstOrNull { it.name == name }?.let { latestMemberAction(it) }
            },
            onAsk = { latestAsk(it) }, onSend = { latestSend(it) },
            onConversationAt = { id, focus -> latestConversationAt(id, focus) })
        ai.xianhuang.agent.rn.RnBridge.navigator = navigator
        onDispose { if (ai.xianhuang.agent.rn.RnBridge.navigator === navigator) ai.xianhuang.agent.rn.RnBridge.navigator = null }
    }
    // 各 Tab 的根页面切走再切回来保留滚动位置和页签
    val saveable = rememberSaveableStateHolder()
    CompositionLocalProvider(LocalBizPages provides pages) {
        // RN 过渡底与业务页语义一致,不能用对话页主题的纯黑底。超级日程(BizTab.Plan)已升级为全屏原生 Compose,同样使用深浅窗影底色。
        val rnName = when (val page = nav.current) {
            is BizPage.Tab -> if (page.tab == BizTab.Plan) RnBizPages.PLAN else RnBizPages.forTab(page.tab)
            is BizPage.Rn -> page.component
            else -> null
        }
        val isSuperAgenda = (nav.current as? BizPage.Tab)?.tab == BizTab.Plan
        val hostBackground = if (isSuperAgenda || rnOn || nav.current is BizPage.Rn) {
            ai.xianhuang.agent.rn.RnPageColors.background(rnName, HuangerTheme.colors.isDark)
        } else XhColors.Page
        XhPage(background = hostBackground) {
            // 会员中心进勋章详情等下一层时不停掉,压在下面藏起来;返回时原样露出(不重新加载、不回顶部)
            if (rnOn && ai.xianhuang.agent.rn.RnMePages.keepMembership(nav.stack)) {
                ai.xianhuang.agent.rn.RnPage(
                    ai.xianhuang.agent.rn.RnMePages.MEMBERSHIP, onBack = back,
                    active = nav.current == BizPage.Membership,
                )
            }
            when (val p = nav.current) {
                null -> LaunchedEffect(Unit) { onExit() }
                is BizPage.Tab -> if (p.tab == BizTab.Plan) {
                    // 0.7.1 超级日程始终走原生 Jetpack Compose 全屏沉浸布局(脱离 RN):窗影底延伸到凹槽底栏之下,底栏悬浮其上。
                    Box(Modifier.fillMaxSize()) {
                        saveable.SaveableStateProvider(p.tab.name) {
                            PlanScreen(
                                open = open,
                                onOpenConversation = onOpenConversation,
                                view = nav.planView,
                                onView = { nav.planView = it },
                                onOpenConversationAt = onOpenConversationAt,
                                onAskHuanger = onScheduleAsk,
                                onSendToHuanger = onScheduleSend,
                            )
                        }
                        BizTabBar(p.tab, LocalBizPages.current.unreadTotal.collectAsState().value, modifier = Modifier.align(Alignment.BottomCenter),
                            onHuangerHold = onHuangerHold) { t -> if (t == BizTab.Huanger) onHuanger() else nav.selectTab(t) }
                        NudgeOverTabBar(p.tab, discover, rnOn, onHuangerBlank)
                    }
                } else if (rnOn && RnBizPages.forTab(p.tab) != null) {
                    // RN 页铺满整屏(窗影/背景延伸到 tab 栏底下,tab 栏镂空悬浮其上);旧 Compose 回退仍是上下布局。
                    Box(Modifier.fillMaxSize()) {
                        val rnTab = remember(p.tab) { RnBizPages.forTab(p.tab) }!!
                        val props = when (p.tab) {
                            BizTab.Discover -> remember(discoverHost, discoverTabRequest) {
                                RnBizPages.discoverProps(discoverHost, discoverTabRequest)
                            }
                            else -> emptyMap()
                        }
                        ai.xianhuang.agent.rn.RnPage(rnTab, props, onBack = back, modifier = Modifier.fillMaxSize())
                        BizTabBar(p.tab, LocalBizPages.current.unreadTotal.collectAsState().value, modifier = Modifier.align(Alignment.BottomCenter),
                            onHuangerHold = onHuangerHold) { t -> if (t == BizTab.Huanger) onHuanger() else nav.selectTab(t) }
                        NudgeOverTabBar(p.tab, discover, rnOn, onHuangerBlank)
                    }
                } else Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        saveable.SaveableStateProvider(p.tab.name) {
                            when (p.tab) {
                                BizTab.Discover -> { NoticeToast(discover); DiscoverScreen(discover, open) }
                                BizTab.Plan -> Unit
                                BizTab.Friends -> FriendsScreen(open, onOpenConversationAt)
                                BizTab.Me -> MeScreen(open, me, toast)
                                BizTab.Huanger -> LaunchedEffect(Unit) { onHuanger() }
                            }
                        }
                    }
                    Box {
                        BizTabBar(p.tab, LocalBizPages.current.unreadTotal.collectAsState().value,
                            onHuangerHold = onHuangerHold) { t -> if (t == BizTab.Huanger) onHuanger() else nav.selectTab(t) }
                        NudgeOverTabBar(p.tab, discover, rnOn, onHuangerBlank)
                    }
                }
                is BizPage.Shop, is BizPage.Spot, is BizPage.Spots, is BizPage.Curation, is BizPage.Curations,
                is BizPage.Route, is BizPage.RoutePublish, is BizPage.RouteApplications, is BizPage.RouteMembers -> {
                    // 业务详情页(T8):开关开着走 RN(RnDetailPages),关着是旧 Compose
                    val rn = if (rnOn) remember(p) { RnDetailPages.of(p) } else null
                    if (rn != null) ai.xianhuang.agent.rn.RnPage(rn.name, rn.props, onBack = back)
                    else when (p) {
                        is BizPage.Shop -> ShopDetailScreen(p.id, back, open) { openExternal(context, it) }
                        is BizPage.Spot -> SpotDetailScreen(p.type, p.id, back)
                        is BizPage.Spots -> SpotsScreen(p.type, back, open)
                        is BizPage.Curation -> CurationScreen(p.listId, p.title, back, open)
                        is BizPage.Curations -> CurationsScreen(p.city ?: BizPage.DEFAULT_CITY, back, open)
                        is BizPage.Route -> RouteDetailScreen(p.id, back, open)
                        is BizPage.RoutePublish -> RoutePublishScreen(p.id, back)
                        is BizPage.RouteApplications -> RouteApplicationsScreen(p.id, back, open)
                        is BizPage.RouteMembers -> RouteMembersScreen(p.id, back, open)
                        else -> Unit
                    }
                }
                is BizPage.User -> if (rnOn) ai.xianhuang.agent.rn.RnPage(RnBizPages.USER, RnBizPages.userProps(p), onBack = back)
                    else UserScreen(p.accountId, back, open)
                is BizPage.Follows -> if (rnOn) ai.xianhuang.agent.rn.RnPage(RnBizPages.FOLLOWS, RnBizPages.followsProps(p), onBack = back)
                    else FollowsScreen(p.accountId, p.kind, back, open)
                is BizPage.Conversation -> ChatPage(p.id, back, open, pick)
                is BizPage.DirectWith -> DirectScreen(p.peerAccountId, back, nav::replace)
                BizPage.Inbox -> if (rnOn) ai.xianhuang.agent.rn.RnPage(RnBizPages.INBOX, onBack = back)
                    else Column(Modifier.fillMaxSize()) { XhTopBar("消息盒子", back); FriendsInboxOnly(open) }
                // 旧的定时任务页:BizNavigator 已换成安排页「重复的」,这里只防万一
                BizPage.Schedules -> LaunchedEffect(Unit) { nav.replace(BizPage.Schedules) }
                BizPage.EditProfile, BizPage.Favorites, BizPage.Membership, is BizPage.Badge, BizPage.BadgeWear,
                is BizPage.Contributions, BizPage.Tips, is BizPage.Tip, is BizPage.TipCompose -> {
                    // 我的、会员、情报站(T5):开关开着走 RN(RnMePages),关着是旧 Compose
                    val rn = if (rnOn) remember(p) { ai.xianhuang.agent.rn.RnMePages.of(p) } else null
                    // RN 会员中心由上面常驻的那一张画
                    if (rn != null) { if (p != BizPage.Membership) ai.xianhuang.agent.rn.RnPage(rn.name, rn.props, onBack = back) }
                    else when (p) {
                        BizPage.EditProfile -> EditProfileScreen(back, pick)
                        BizPage.Favorites -> FavoritesScreen(back, open)
                        BizPage.Membership -> MembershipScreen(back, open, memberAction)
                        is BizPage.Badge -> BadgeDetailScreen(p.code, back, open, memberAction)
                        BizPage.BadgeWear -> BadgeWearScreen(back)
                        is BizPage.Contributions -> ContributionsScreen(p.track, back)
                        BizPage.Tips -> TipsScreen(back, open)
                        is BizPage.Tip -> TipDetailScreen(p.id, back, open)
                        is BizPage.TipCompose -> TipComposeScreen(p.kind, p.resubmissionOfId, back, pick, toast)
                        else -> Unit
                    }
                }
                is BizPage.Rn -> ai.xianhuang.agent.rn.RnPage(p.component, remember(p.propsJson) { ai.xianhuang.agent.rn.RnProps.fromJson(p.propsJson) }, onBack = back)
                // 不会进页面栈(BizNavigator 改成拉起浮层);恢复的旧栈里万一有,退掉
                is BizPage.Release -> LaunchedEffect(Unit) { back() }
            }
        }
    }
}

/**
 * 哪些业务页已迁到 React Native(开发者开关打开时用):Tab 根页面 → RN 登记名(`rn/src/pages/registry.ts`)。
 * 后续页面子任务迁完一页就在这里加一行;旧 Compose 页留着作回退。
 */
object RnBizPages {
    /** 组件画廊(开发者选项里进):全部 RN 公共组件,深浅色截图验收用。 */
    const val GALLERY = "XhGallery"
    /** 发现 Tab(`rn/src/pages/discover/`)。 */
    const val DISCOVER = "XhDiscover"
    /** 旧 RN 安排页组件名(`rn/src/pages/plan/`,保留常量供 RN bundle 与设备测试对照;0.7.1 起 `BizTab.Plan` 已走原生超级日程)。 */
    const val PLAN = "XhPlan"
    /** 晃友 Tab(`rn/src/pages/friends/`)。 */
    const val FRIENDS = "XhFriends"
    /** 消息盒子单独打开(从通知点进来)。 */
    const val INBOX = "XhInbox"
    /** 用户主页、关注 / 粉丝 / 晃友列表(`rn/src/pages/people/`)。 */
    const val USER = "XhUser"
    const val FOLLOWS = "XhFollows"

    fun forTab(tab: BizTab): String? = when (tab) {
        BizTab.Me -> "XhMe"
        BizTab.Discover -> DISCOVER
        BizTab.Friends -> FRIENDS
        BizTab.Plan -> null
        BizTab.Huanger -> null
    }

    fun userProps(p: BizPage.User): Map<String, Any?> = mapOf("accountId" to p.accountId)
    fun followsProps(p: BizPage.Follows): Map<String, Any?> = mapOf("accountId" to p.accountId, "kind" to p.kind.name)

    /** RN 发现页的属性:`host` 这次 BizHost 的标识,`tabRequest` 一次性页签请求(`<DiscoverTab 名>#<序号>`,RN 侧同一个只认一次)。 */
    fun discoverProps(host: String, tabRequest: String?): Map<String, Any?> = mapOf("host" to host, "tabRequest" to tabRequest)

    /** 下一个页签请求:序号加一,同一页签连点两次也是新请求。 */
    fun nextTabRequest(tab: DiscoverTab, previous: String?): String {
        val n = previous?.substringAfterLast('#', "")?.toIntOrNull() ?: 0
        return "${tab.name}#${n + 1}"
    }
}

/** RN 页经原生桥要做的导航,落到业务页自己的页面栈 [nav] 上。 */
internal class BizRnNavigator(
    private val nav: BizNavigator,
    private val onExit: () -> Unit,
    private val onHuanger: () -> Unit,
    private val onConversation: (String) -> Unit,
    private val onSettings: () -> Unit,
    private val onPlanView: (String) -> Unit = {},
    /** 会员中心「推荐行动」(`MemberAction` 的名字),同 Compose 会员中心。 */
    private val onMemberAction: (String) -> Unit = {},
    /** 回对话页并预填一句话;不给时只回对话页。 */
    private val onAsk: (String) -> Unit = { onHuanger() },
    /** 回对话页并直接发出一句话;不给时同 [onAsk]。 */
    private val onSend: (String) -> Unit = onAsk,
    /** 打开对话并定位到某条消息(定位串见 `ChatFocus`)。0.7.2.1 起必填,不再有丢掉定位串的默认值。 */
    private val onConversationAt: (String, String?) -> Unit,
) : ai.xianhuang.agent.rn.RnNavigator {
    override fun openPage(encoded: String): Boolean {
        val page = BizPage.decode(encoded) ?: return false
        when {
            page is BizPage.Tab && page.tab == BizTab.Huanger -> onHuanger()
            page is BizPage.Tab -> nav.selectTab(page.tab)
            else -> nav.push(page)
        }
        return true
    }

    override fun openRnPage(component: String, propsJson: String) {
        if (component.isNotBlank()) nav.push(BizPage.Rn(component, propsJson.ifBlank { "{}" }))
    }

    override fun back() { if (!nav.back()) onExit() }
    override fun huanger() = onHuanger()
    override fun askHuanger(text: String) = onAsk(text)
    override fun sendToHuanger(text: String) = onSend(text)
    override fun conversation(id: String) = onConversation(id)
    override fun conversationAt(id: String, focus: String?) = if (focus.isNullOrBlank()) onConversation(id) else onConversationAt(id, focus)
    override fun settings() = onSettings()
    override fun planView(view: String) = onPlanView(view)
    override fun memberAction(action: String) = onMemberAction(action)
}

@Composable
private fun FriendsInboxOnly(open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    // 消息盒子单独打开(从通知点进来)时只显示那一个列表
    val st = remember { FriendsState(pages, scope) }
    InboxList(st, open)
}

/**
 * 共享 Figma 凹槽底栏。[gather] 0..1 为晃儿按压进度，不移动或拆散其他 Tab。
 * [onMeasured] 报整条高度(含导航栏,px),对话页按它算滑出距离。
 */
@Composable
fun BizTabBar(
    selected: BizTab, unread: Int = 0, gather: Float = 0f, modifier: Modifier = Modifier, onMeasured: (Float) -> Unit = {},
    lineOverlay: (androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit)? = null,
    onHuangerHold: ((Offset) -> Unit)? = null, onSelect: (BizTab) -> Unit,
) {
    HomeTabBar(selected, unread, { gather }, onMeasured, onSelect, modifier, lineOverlay, onHuangerHold)
}

/** 同上,[gather] 现读(每帧变时用这个,只更新图层不重组)。 */
@Composable
fun BizTabBar(
    selected: BizTab, unread: Int, gather: () -> Float, modifier: Modifier = Modifier, onMeasured: (Float) -> Unit = {},
    lineOverlay: (androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit)? = null, onSelect: (BizTab) -> Unit,
) {
    HomeTabBar(selected, unread, gather, onMeasured, onSelect, modifier, lineOverlay)
}

/**
 * 团购、打车/导航卡:优先 App 链接(美团 `imeituan://`、高德 `amapuri://`),打不开就用网页链接,系统浏览器打开。
 * 高德打车没有网页版:没装高德时提示装高德。
 */
fun openExternal(context: Context, link: ExternalLink) {
    val candidates = listOfNotNull(link.appUrl, link.webUrl).filter(String::isNotBlank)
    if (candidates.isEmpty()) { Toast.makeText(context, "暂时没有可以打开的链接", Toast.LENGTH_SHORT).show(); return }
    val ok = candidates.any { url ->
        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: ActivityNotFoundException) { false }
    }
    if (!ok) Toast.makeText(context, if (link.appUrl?.startsWith("amapuri://") == true) "请先安装高德地图" else "没有可以打开链接的应用", Toast.LENGTH_SHORT).show()
}

/** 「去选一张图」:参数是选好之后做什么。 */
typealias ImagePick = (onPicked: (PickedImage) -> Unit) -> Unit

/**
 * 选一张图(系统照片选择器,不要权限),读出来压成 JPEG(长边 ≤1600)交给 [onPicked]。
 * 返回值是「去选」,参数是选好之后做什么。
 */
@Composable
fun rememberImagePicker(): ImagePick {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pending = remember { arrayOfNulls<(PickedImage) -> Unit>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val cb = pending[0] ?: return@rememberLauncherForActivityResult
        pending[0] = null
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { runCatching { readJpeg(context, uri) }.getOrNull() }
            if (bytes == null) Toast.makeText(context, "读不出这张图片", Toast.LENGTH_SHORT).show() else cb(PickedImage(uri.toString(), bytes, "image/jpeg"))
        }
    }
    return { cb ->
        pending[0] = cb
        launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
}

private fun readJpeg(context: Context, uri: Uri): ByteArray? {
    val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    val bmp = NetImages.decode(raw, 1600) ?: return null
    return ByteArrayOutputStream().use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 85, out); out.toByteArray() }
}

/** 业务页上底栏晃儿头顶的情境气泡;只在四个业务 Tab 根页面上有(二级页、对话页没有)。 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.NudgeOverTabBar(tab: BizTab, discover: DiscoverState, rnOn: Boolean, onClick: () -> Unit) {
    val page = when (tab) {
        BizTab.Discover -> NudgePage.Discover
        BizTab.Plan -> NudgePage.Plan
        BizTab.Friends -> NudgePage.Friends
        BizTab.Me -> NudgePage.Me
        BizTab.Huanger -> return
    }
    val context = LocalContext.current
    val unread by LocalBizPages.current.unreadTotal.collectAsState()
    val contextOf = {
        val app = context.applicationContext as? ai.xianhuang.agent.HuangerApp
        NudgeContexts.of(
            page = page,
            now = java.time.ZonedDateTime.now(),
            // RN 发现页的页签在 RN 里,报不上来
            discoverTab = if (rnOn) null else discover.filters.value.tab,
            agenda = if (page == NudgePage.Plan) app?.agenda?.all().orEmpty() else emptyList(),
            superAgenda = if (page == NudgePage.Plan) app?.superAgenda?.current() else null,
            friendsUnread = unread,
        )
    }
    HuangerNudgeHost(page, contextOf, onClick,
        Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 52.dp))
}
