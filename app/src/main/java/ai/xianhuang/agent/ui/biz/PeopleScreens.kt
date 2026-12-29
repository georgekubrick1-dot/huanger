package ai.xianhuang.agent.ui.biz

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import ai.xianhuang.agent.ui.components.pressRipple
import ai.xianhuang.agent.ui.components.pressTarget
import ai.xianhuang.agent.ui.components.shapeClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.theme.HuangerIcons

/**
 * 外面接的账号入口(反馈、设置、版本、退出登录)。0.6.5 起这些已移到侧栏 Agent 状态卡,「我的」页不再显示;
 * 字段保留,调用方不用改。
 */
class MeActions(
    val onFeedback: () -> Unit,
    val onSettings: () -> Unit,
    val onAbout: () -> Unit,
    val onSignOut: () -> Unit,
    val versionName: String,
)

/*
 * 个人主页(我的、看别人的主页共用一套),照小程序 `pages/personal-profile/PersonalProfileSurface.tsx`:
 * 顶上一块封面(新后端没有封面图,用小程序的默认封面渐变),下面内容区往上叠,头像居中压在两者交界;
 * 昵称居中、右边胶囊按钮(自己是「编辑资料」),计数胶囊靠左,个性标签条(上下细线、可横滑、自己有「+」),签名两行可展开;
 * 看别人时下面是「关注」和「私信」。小程序的 AI 形象、换封面、订单、浏览记录、评价、路线、照片墙新后端都没有,不显示。
 */

/** 封面层(`personal-profile-cover-layer`):固定在顶上不随内容滚,下半截渐隐到页面底色。 */
@Composable
private fun ProfileCover() {
    Box(Modifier.fillMaxWidth().height(XhProfile.CoverHeight).background(XhProfile.CoverBrush)) {
        Box(
            Modifier.matchParentSize().background(
                androidx.compose.ui.graphics.Brush.radialGradient(
                    listOf(XhProfile.CoverGlow, androidx.compose.ui.graphics.Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(0.24f * 400f, 0.18f * 520f), radius = 160f,
                ),
            ),
        )
        Box(
            Modifier.matchParentSize().background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    0.18f to XhProfile.Page.copy(alpha = 0f), 0.52f to XhProfile.Page.copy(alpha = 0.18f), 1f to XhProfile.Page,
                ),
            ),
        )
    }
}

/** 顶角的圆按钮(返回、设置):品牌橙底、白细边、白图标(`personal-profile-top-action`)。 */
@Composable
private fun ProfileRoundButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    // 点按区 44,波纹只画在看得见的 32 圆里
    val press = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(
        modifier.windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.statusBars).padding(top = 9.dp)
            .size(44.dp).pressTarget(press, role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(XhProfile.TopAction).shadow(2.dp, CircleShape, ambientColor = XhProfile.Shadow, spotColor = XhProfile.Shadow)
                .background(XhProfile.Primary, CircleShape).border(0.5.dp, XhColors.Inverse, CircleShape).pressRipple(press, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, label, Modifier.size(18.dp), tint = XhColors.Inverse) }
    }
}

/**
 * 整个个人主页:封面、叠上来的内容区([content] 接在头部下面)。[top] 画在最上层(顶角按钮)。
 * 内容区只画渐变底色、不裁剪:头像要伸出到封面上(上次头像被底板裁掉的教训)。
 */
@Composable
private fun ProfileSurface(top: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(XhProfile.Page)) {
        ProfileCover()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(XhProfile.CoverHeight - XhProfile.FlowOverlap))
            // 内容区(`profile-flow::before`):上沿 66dp 从透明渐到页面底色,往下都是页面底色
            val fade = with(androidx.compose.ui.platform.LocalDensity.current) { 66.dp.toPx() }
            Box(
                Modifier.fillMaxWidth().heightIn(min = 400.dp).background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(listOf(XhProfile.Page.copy(alpha = 0f), XhProfile.Page), startY = 0f, endY = fade),
                ),
            ) { content() }
        }
        top()
    }
}

/** 头像框(`profile-avatar-frame`):半透明白底、3dp 描边、暖色阴影;里面是头像或品牌渐变上的首字。 */
@Composable
private fun ProfileAvatar(u: UserInfo, modifier: Modifier = Modifier) {
    Box(
        modifier.size(XhProfile.AvatarFrame)
            .shadow(8.dp, CircleShape, ambientColor = XhProfile.DarkAccent.copy(alpha = 0.16f), spotColor = XhProfile.DarkAccent.copy(alpha = 0.16f))
            .background(XhColors.Inverse.copy(alpha = 0.82f), CircleShape).border(3.dp, XhProfile.Border, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(XhProfile.Avatar).clip(CircleShape).background(XhProfile.AvatarBrush), contentAlignment = Alignment.Center) {
            Text(u.displayName.take(1).ifEmpty { "晃" }, style = XhType.HeroName.copy(color = XhColors.Inverse, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold))
            if (u.avatarUrl != null) NetImage(u.avatarUrl, Modifier.matchParentSize(), CircleShape, maxSide = 512, contentDescription = "${u.displayName}的头像")
        }
    }
}

/** 胶囊按钮(`profile-hero-action` / `profile-follow-button`):浅橙底、深橙字、橙色细描边。 */
@Composable
private fun ProfilePill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, busy: Boolean = false) {
    Box(
        modifier.heightIn(min = 32.dp).clip(CircleShape).background(XhProfile.BrandSoft)
            .border(1.dp, XhProfile.Primary.copy(alpha = 0.28f), CircleShape)
            .clickable(enabled = !busy, role = Role.Button, onClick = onClick).padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) { if (busy) Spinner(14.dp) else Text(text, style = XhProfile.Pill, maxLines = 1) }
}

/**
 * 头部(头像、昵称、计数、标签条、签名);[heroAction] 是昵称右边的胶囊(自己是编辑资料),[onAddTag] 不为空时标签条右边有「+」。
 */
@Composable
private fun ProfileHeader(
    u: UserInfo,
    onCount: (FollowKind) -> Unit,
    heroAction: (@Composable () -> Unit)?,
    onAddTag: (() -> Unit)?,
    /** 昵称右边的等级;默认是资料里的总等级徽章(和侧栏、RN 个人页同一枚 ProfileLevelBadge),「我的」换成等级加佩戴勋章。 */
    level: @Composable () -> Unit = { u.level?.takeIf { it > 0 }?.let { ai.xianhuang.agent.ui.DrawerLevelBadge(it) } },
    /** 显示哪几个计数。 */
    kinds: List<FollowKind> = FollowKind.entries,
) {
    Box(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(start = XhProfile.Inset, end = XhProfile.Inset, top = XhProfile.FlowTop)) {
            Box(Modifier.fillMaxWidth().heightIn(min = 36.dp), contentAlignment = Alignment.Center) {
                Row(
                    Modifier.padding(horizontal = if (heroAction != null) 92.dp else 0.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(u.displayName, Modifier.weight(1f, fill = false), style = XhProfile.Name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    level()
                }
                if (heroAction != null) Box(Modifier.align(Alignment.CenterEnd)) { heroAction() }
            }
            Row(Modifier.padding(top = 17.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                kinds.forEach { k ->
                    val n = when (k) { FollowKind.Following -> u.counts.following; FollowKind.Followers -> u.counts.followers; FollowKind.Friends -> u.counts.friends }
                    StatPill(n, k.label) { onCount(k) }
                }
            }
            if (u.tags.isNotEmpty() || onAddTag != null) TagStrip(u.tags, onAddTag)
            u.signature?.takeIf(String::isNotBlank)?.let { Intro(it) }
        }
        ProfileAvatar(u, Modifier.align(Alignment.TopCenter).offset(y = -XhProfile.AvatarRise))
    }
}

/** 计数胶囊(`personal-profile-stat`):灰底胶囊里「12 关注」。 */
@Composable
private fun StatPill(n: Int, label: String, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = 28.dp).clip(CircleShape).background(XhProfile.StatBackground)
            .clickable(role = Role.Button, onClickLabel = "查看$label", onClick = onClick).padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(BizCopy.count(n), style = XhProfile.StatNumber, maxLines = 1)
        Text(label, style = XhProfile.StatLabel, maxLines = 1)
    }
}

/** 个性标签条(`profile-tag-strip`):上下细线,标签用「 · 」连成一行可横滑;没有标签时一句提示;自己的右边有「+」。 */
@Composable
private fun TagStrip(tags: List<String>, onAdd: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(XhProfile.Border.copy(alpha = 0.64f)))
        Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                if (tags.isNotEmpty()) Text(tags.joinToString(" · "), style = XhProfile.TagStrip, maxLines = 1, softWrap = false)
                else Text("添加个性标签，让旅行同好更了解你", style = XhProfile.TagStrip.copy(color = XhProfile.Text3), maxLines = 1, softWrap = false)
            }
            if (onAdd != null) {
                Box(
                    Modifier.padding(start = 8.dp).size(24.dp).clip(CircleShape).background(XhProfile.Page)
                        .clickable(role = Role.Button, onClickLabel = "编辑个性标签", onClick = onAdd),
                    contentAlignment = Alignment.Center,
                ) { Icon(HuangerIcons.Plus, "编辑个性标签", Modifier.size(14.dp), tint = XhProfile.Text2) }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(XhProfile.Border.copy(alpha = 0.64f)))
    }
}

/** 个性签名(`personal-profile-intro`):两行收起,超出时右下角「…展开」。 */
@Composable
private fun Intro(text: String) {
    var expanded by remember(text) { mutableStateOf(false) }
    var overflow by remember(text) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text(
            text, Modifier.fillMaxWidth(), style = XhProfile.Intro,
            maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) overflow = it.hasVisualOverflow },
        )
        if (overflow || expanded) {
            Text(
                if (expanded) "收起" else "…展开",
                Modifier.align(Alignment.BottomEnd).background(XhProfile.Page).clickable(role = Role.Button) { expanded = !expanded }.padding(start = 10.dp),
                style = XhType.Hint.copy(color = XhProfile.PrimaryPressed, fontSize = 11.sp, fontWeight = FontWeight.Medium),
            )
        }
    }
}

/** 加载中 / 出错时内容区的白卡(`profile-loading-card`)。 */
@Composable
private fun ProfileStateCard(text: String, retry: (() -> Unit)?) {
    Column(
        Modifier.fillMaxWidth().padding(start = XhProfile.Inset, end = XhProfile.Inset, top = 36.dp).heightIn(min = 114.dp)
            .shadow(8.dp, RoundedCornerShape(19.dp), ambientColor = XhProfile.Shadow, spotColor = XhProfile.Shadow)
            .background(XhColors.Inverse, RoundedCornerShape(19.dp)).border(0.5.dp, XhProfile.Border, RoundedCornerShape(19.dp)).padding(XhSpace.Lg),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        if (retry == null) Spinner(22.dp)
        Text(text, style = XhType.Caption.copy(color = XhProfile.Text2, fontSize = 13.sp))
        if (retry != null) {
            Text(
                "重新加载", Modifier.heightIn(min = 31.dp).clip(CircleShape).background(XhProfile.Primary).clickable(role = Role.Button, onClick = retry).padding(horizontal = 14.dp, vertical = 6.dp),
                style = XhType.Caption.copy(color = XhColors.Inverse, fontWeight = FontWeight.Medium),
            )
        }
    }
}

/** 快捷入口卡(`profile-quick-action`):白底大圆角、浅橙圆里橙色图标、文字、右箭头;两列。 */
@Composable
private fun QuickAction(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, hint: String? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(XhProfile.QuickRadius)
    Row(
        modifier.heightIn(min = XhProfile.QuickHeight).shadow(5.dp, shape, ambientColor = XhProfile.Shadow, spotColor = XhProfile.Shadow)
            .background(XhColors.Inverse, shape).shapeClickable(shape, role = Role.Button, onClickLabel = label, onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(28.dp).background(XhProfile.BrandSoft, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(15.dp), tint = XhProfile.Primary)
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = XhProfile.Quick, maxLines = 1, overflow = TextOverflow.Ellipsis)
            hint?.let { Text(it, style = XhType.Hint.copy(color = XhProfile.Text3, fontSize = 11.sp, lineHeight = 15.sp), maxLines = 1) }
        }
        Icon(HuangerIcons.Chevron, null, Modifier.size(10.dp), tint = XhProfile.Text2)
    }
}

// ---------- 我的 ----------

@Composable
fun MeScreen(open: (BizPage) -> Unit, actions: MeActions, toast: (String) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember { MeState(pages, scope) }
    LaunchedEffect(st) { st.load() }
    val me by st.me.collectAsState()
    val member by st.membership.collectAsState()
    ProfileSurface(top = {}) {
        Column(Modifier.fillMaxWidth().testTag("me-profile")) {
            when (val m = me) {
                // 第一次进来(没有缓存):按真头部的样子占位,资料到了不跳
                Loadable.Loading -> GhostState { ProfileHeader(BizPlaceholders.USER, {}, heroAction = { ProfilePill("编辑资料", {}) }, onAddTag = {},
                    level = {}, kinds = listOf(FollowKind.Following, FollowKind.Followers)) }
                is Loadable.Failed -> ProfileStateCard(BizCopy.errorText(m.error), st::load)
                is Loadable.Ready -> ProfileHeader(
                    m.value, { open(BizPage.Follows("me", it)) },
                    heroAction = { ProfilePill("编辑资料", { open(BizPage.EditProfile) }) },
                    onAddTag = { open(BizPage.EditProfile) },
                    level = { MeLevel(member, m.value.level) { open(BizPage.Membership) } },
                    kinds = listOf(FollowKind.Following, FollowKind.Followers),
                )
            }
            Column(Modifier.padding(horizontal = XhProfile.Inset)) {
                // 功能入口(`profile-quick-actions`):情报站、我的收藏
                Row(Modifier.padding(top = 18.dp, bottom = XhSpace.Xl), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickAction("情报站", HuangerIcons.Spark, Modifier.weight(1f).testTag("me-tips"), "投稿好去处") { open(BizPage.Tips) }
                    QuickAction("我的收藏", HuangerIcons.Heart, Modifier.weight(1f).testTag("me-favorites"), "店铺与路线") { open(BizPage.Favorites) }
                }
            }
        }
    }
}

/** 昵称旁的等级与佩戴勋章:总等级徽章(同侧栏 ProfileLevelBadge)加正在佩戴的勋章图(最多 3 枚);会员信息没取到时只显示资料里的等级。点进会员中心。 */
@Composable
private fun MeLevel(member: Loadable<MembershipInfo>, fallback: Int?, onClick: () -> Unit) {
    val info = (member as? Loadable.Ready)?.value
    Row(
        Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = "会员中心", onClick = onClick).testTag("me-level"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        (info?.total?.level ?: fallback)?.takeIf { it > 0 }?.let { ai.xianhuang.agent.ui.DrawerLevelBadge(it) }
        // 只画有图的勋章;没图时 MedalImage 写「Lx」,会和左边的等级徽章打架
        info?.featured?.filter(MembershipLook::shown)?.take(3)?.map { code -> code to info.tracks.firstOrNull { it.code == code }?.level?.coerceAtLeast(1) }
            ?.filter { (code, level) -> MedalArt.path(code, level, true) != null }
            ?.forEach { (code, level) -> MedalImage(code, level, true, 22.dp) }
    }
}

// ---------- 用户主页 ----------

@Composable
fun UserScreen(accountId: String, onBack: () -> Unit, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember(accountId) { UserPageState(pages, scope, accountId) }
    LaunchedEffect(st) { st.load() }
    NoticeToast(st)
    val info by st.info.collectAsState()
    val busy by st.busy.collectAsState()
    ProfileSurface(top = { ProfileRoundButton(HuangerIcons.Back, "返回", onBack, Modifier.align(Alignment.TopStart).padding(start = 8.dp)) }) {
        when (val i = info) {
            Loadable.Loading -> GhostState { ProfileHeader(BizPlaceholders.USER, {}, heroAction = null, onAddTag = null) }
            is Loadable.Failed -> ProfileStateCard(BizCopy.errorText(i.error), st::load)
            is Loadable.Ready -> Column(Modifier.fillMaxWidth().padding(bottom = XhSpace.Xl).testTag("user-profile")) {
                val u = i.value
                ProfileHeader(
                    u, { open(BizPage.Follows(u.accountId, it)) },
                    heroAction = if (st.isMe) ({ ProfilePill("编辑资料", { open(BizPage.EditProfile) }) }) else null,
                    onAddTag = if (st.isMe) ({ open(BizPage.EditProfile) }) else null,
                )
                if (!st.isMe) {
                    // `profile-actions-slot`:左边关注(浅橙胶囊,占满),右边私信(橙色渐变胶囊)
                    Row(Modifier.padding(start = XhProfile.Inset, end = XhProfile.Inset, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProfilePill(BizCopy.followLabel(u.relation), st::toggleFollow, Modifier.weight(1f).heightIn(min = 36.dp), busy = busy)
                        Row(
                            Modifier.heightIn(min = 36.dp).width(95.dp)
                                .shadow(5.dp, CircleShape, ambientColor = XhProfile.BrandOrangeStrong.copy(alpha = 0.2f), spotColor = XhProfile.BrandOrangeStrong.copy(alpha = 0.2f))
                                .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(XhProfile.Primary, XhProfile.BrandOrangeStrong)), CircleShape)
                                .border(1.dp, XhColors.Inverse.copy(alpha = 0.7f), CircleShape)
                                .clickable(role = Role.Button, onClickLabel = "给${u.displayName}发私信") { open(BizPage.DirectWith(u.accountId)) },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        ) {
                            Icon(HuangerIcons.Chats, null, Modifier.size(16.dp), tint = XhColors.Inverse)
                            Text("私信", style = XhType.Body.copy(color = XhColors.Inverse, fontSize = 13.sp, fontWeight = FontWeight.Medium))
                        }
                    }
                }
            }
        }
    }
}

/** 关注 / 粉丝 / 晃友列表:顶上三个页签切换。 */
@Composable
fun FollowsScreen(accountId: String, initial: FollowKind, onBack: () -> Unit, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    var kind by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(initial) }
    val pager = remember(kind) { Pager(scope) { c, l -> pages.follows(kind, accountId, c, l) } }
    val rows = remember(pager) { FollowRows(pages, scope) { pager } }
    NoticeToast(rows)
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar(kind.label, onBack)
            XhTabs(FollowKind.entries, kind, { it.label }, { kind = it })
            Box(Modifier.navigationBarsPadding()) {
                UserList(pager, rows, when (kind) { FollowKind.Following -> "还没有关注任何人"; FollowKind.Followers -> "还没有粉丝"; FollowKind.Friends -> "互相关注后就是晃友" }, open, direct = true)
            }
        }
    }
}

// ---------- 编辑资料 ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditProfileScreen(onBack: () -> Unit, pickImage: ImagePick) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember { EditProfileState(pages, scope) }
    LaunchedEffect(st) { st.load() }
    NoticeToast(st)
    val f by st.form.collectAsState()
    val load by st.load.collectAsState()
    LaunchedEffect(f.saved) { if (f.saved) onBack() }
    var newTag by remember { mutableStateOf("") }
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar("编辑资料", onBack) {
                TextButton(st::save, enabled = f.loaded && !f.saving && !f.uploading) { Text(if (f.saving) "保存中" else "保存", color = XhColors.Brand) }
            }
            LoadableContent(load, st::load) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(XhSpace.Page), verticalArrangement = Arrangement.spacedBy(XhSpace.Lg)) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = "更换头像") { pickImage { st.uploadAvatar(it.bytes, it.mimeType) } }, contentAlignment = Alignment.Center) {
                            Avatar(f.avatarUrl, f.name, 88.dp)
                            if (f.uploading) Spinner(24.dp)
                        }
                        Text(if (f.avatarMediaId != null) "新头像已上传，保存后生效" else "点击更换头像", style = XhType.Hint)
                    }
                    Field("昵称", f.name, st::setName, "${f.name.length}/${ProfileRules.NAME_MAX}")
                    Field("个性签名", f.signature, st::setSignature, "${f.signature.length}/${ProfileRules.SIGNATURE_MAX}", single = false)
                    Column(verticalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                        Text("个性标签（${f.tags.size}/${ProfileRules.TAGS_MAX}）", style = XhType.Caption)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            f.tags.forEach { t ->
                                Row(
                                    Modifier.clip(RoundedCornerShape(16.dp)).background(XhColors.ProfileTag).clickable(role = Role.Button, onClickLabel = "删除标签$t") { st.removeTag(t) }
                                        .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(t, style = XhType.Caption)
                                    Icon(HuangerIcons.Close, null, Modifier.size(12.dp), tint = XhColors.Text3)
                                }
                            }
                        }
                        if (f.tags.size < ProfileRules.TAGS_MAX) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                                OutlinedTextField(newTag, { newTag = it.take(ProfileRules.TAG_MAX) }, Modifier.weight(1f), singleLine = true, placeholder = { Text("新标签，最多 ${ProfileRules.TAG_MAX} 个字") })
                                XhButton("添加", { st.addTag(newTag); newTag = "" }, primary = false, enabled = newTag.isNotBlank())
                            }
                        }
                    }
                    f.problem?.let { Text(it, style = XhType.Hint.copy(color = XhColors.Danger)) }
                }
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, counter: String, single: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row { Text(label, Modifier.weight(1f), style = XhType.Caption); Text(counter, style = XhType.Hint) }
        OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = single, minLines = if (single) 1 else 2)
    }
}

// ---------- 我的收藏 ----------

@Composable
fun FavoritesScreen(onBack: () -> Unit, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember { FavoritesState(pages, scope) }
    NoticeToast(st)
    val tab by st.tab.collectAsState()
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar("我的收藏", onBack)
            XhTabs(FavoritesState.Tab.entries, tab, { it.label }, st::select)
            val pager = if (tab == FavoritesState.Tab.Places) st.places else st.routes
            val s by pager.state.collectAsState()
            val list = rememberLazyListState()
            PagerEffects(pager, list)
            if (!PageStatus(s, if (tab == FavoritesState.Tab.Places) "还没有收藏的宝藏店铺" else "还没有收藏路线", pager::retry)) {
                LazyColumn(Modifier.fillMaxSize().navigationBarsPadding(), list, contentPadding = PaddingValues(vertical = XhSpace.Sm)) {
                    items(s.items, key = { "${it.type}:${it.targetId}" }) { fav ->
                        FavoriteRow(fav, { open(favoriteTarget(fav)) }, { st.remove(fav) })
                    }
                    item { PagerFooter(s, pager::retry) }
                }
            }
        }
    }
}

fun favoriteTarget(f: FavoriteItem): BizPage = when (f.type) {
    FavoriteType.SHOP -> BizPage.Shop(f.targetId)
    FavoriteType.SCENIC -> BizPage.Spot(SpotType.Scenic, f.targetId)
    FavoriteType.HOTEL -> BizPage.Spot(SpotType.Hotel, f.targetId)
    FavoriteType.ROUTE -> BizPage.Route(f.targetId)
}

@Composable
private fun FavoriteRow(f: FavoriteItem, onClick: () -> Unit, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = XhSpace.Page, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
    ) {
        NetImage(f.coverUrl, Modifier.size(56.dp), RoundedCornerShape(XhRadius.Sm), contentDescription = f.title)
        Column(Modifier.weight(1f)) {
            Text(f.title ?: "未命名", style = XhType.Body.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when (f.type) { FavoriteType.SHOP -> "店铺"; FavoriteType.SCENIC -> "景区"; FavoriteType.HOTEL -> "酒店"; FavoriteType.ROUTE -> "路线" }, style = XhType.Hint)
        }
        Box(Modifier.size(40.dp).shapeClickable(CircleShape, role = Role.Button, onClickLabel = "取消收藏", onClick = onRemove), contentAlignment = Alignment.Center) {
            Icon(HuangerIcons.Heart, "取消收藏", Modifier.size(20.dp), tint = XhColors.Brand)
        }
    }
}
