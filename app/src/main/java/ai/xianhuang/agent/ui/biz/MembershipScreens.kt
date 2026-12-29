package ai.xianhuang.agent.ui.biz

import androidx.compose.foundation.layout.widthIn
import ai.xianhuang.agent.ui.components.XhLinearProgress
import ai.xianhuang.agent.core.biz.LevelLabel
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.ui.theme.HuangerIcons

/*
 * 会员中心、勋章详情、管理佩戴、贡献记录。版式照老版小程序
 * (`history/components/membership-contributions`、`contribution-history`、`edit` 的 badge-editor),
 * 颜色取小程序令牌(generated-theme.wxss),rpx 取一半当 dp。数据只经 [BizPages]。
 */

/** 小程序会员页用到、XhColors 里没有的几种颜色。 */
private object MemberColors {
    /** 会员卡:深灰金边(`membership-card`)。 */
    val CardInk = Color(0xFF3F3F3F)
    val CardMid = Color(0xFF625F57)
    val CardGold = Color(0xFFECD8AD)
    /** 浅底上的品牌字 `profile-accent-text`。 */
    val Accent = Color(0xFFBF4402)
    val Muted = Color(0xFF817D74)
    val Warning = Color(0xFF8D4D18)
    val Shadow = Color(0x0F3F3F3F)
}

// ---------- 会员中心 ----------

@Composable
fun MembershipScreen(onBack: () -> Unit, open: (BizPage) -> Unit, onAction: (MemberAction) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember { MembershipState(pages, scope) }
    LaunchedEffect(st) { st.load() }
    NoticeToast(st)
    val info by st.info.collectAsState()
    val name by st.name.collectAsState()
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar("会员中心", onBack)
            LoadableContent(info, st::load, placeholder = BizPlaceholders.MEMBERSHIP) { m ->
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()
                        .padding(horizontal = XhSpace.Page, vertical = XhSpace.Md).testTag("membership"),
                    verticalArrangement = Arrangement.spacedBy(XhSpace.Xl),
                ) {
                    MemberCard(m.total, name)
                    ActionsCard(onAction)
                    MedalWall(m, onWear = { open(BizPage.BadgeWear) }) { code -> open(BizPage.Badge(code)) }
                    MemberButton("全部贡献记录", { open(BizPage.Contributions()) }, Modifier.align(Alignment.CenterHorizontally), MemberButtonKind.Text)
                    Spacer(Modifier.height(XhSpace.Lg))
                }
            }
        }
    }
}

/** 会员卡(`membership-card`):深灰渐变、金色字和金边,左边总等级、昵称,右边总等级图。 */
@Composable
private fun MemberCard(t: TrackInfo, name: String?) {
    val shape = RoundedCornerShape(XhRadius.Md)
    Column(
        Modifier.fillMaxWidth().shadow(6.dp, shape, ambientColor = Color(0x1F3F3F3F), spotColor = Color(0x1F3F3F3F))
            .clip(shape).background(Brush.linearGradient(0f to MemberColors.CardInk, 0.65f to MemberColors.CardMid, 1f to MemberColors.CardInk))
            .border(1.dp, MemberColors.CardGold, shape).padding(XhSpace.Md),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
            Text(LevelLabel.of(t.level), style = XhType.Title.copy(color = MemberColors.CardGold, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold))
            Text(name.orEmpty(), Modifier.weight(1f), style = XhType.Body.copy(color = MemberColors.CardGold, fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (t.level > 0) MedalImage("TOTAL", t.level, true, 24.dp) else Text("♛", style = XhType.Title.copy(color = MemberColors.CardGold))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("总积分 ${t.points} 分", style = XhType.Caption.copy(color = MemberColors.CardGold, fontWeight = FontWeight.Medium))
            Text(MembershipLook.totalProgress(t), style = XhType.Caption.copy(color = MemberColors.CardGold, fontWeight = FontWeight.Medium))
        }
    }
}

/** 推荐行动(`membership-task-center`)。 */
@Composable
private fun ActionsCard(onAction: (MemberAction) -> Unit) {
    MemberSection {
        Text("推荐行动", Modifier.padding(bottom = XhSpace.Md), style = SectionTitle)
        MemberAction.entries.forEach { a ->
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(XhColors.Line))
            Row(Modifier.fillMaxWidth().padding(vertical = XhSpace.Md), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(XhSpace.Md)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(a.title, style = XhType.Body.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium))
                    Text(a.description, style = Copy)
                }
                MemberButton(a.button, { onAction(a) }, kind = MemberButtonKind.Secondary, small = true, clickLabel = "${a.title}，${a.button}")
            }
        }
    }
}

/** 我的勋章(`medal-wall`):三组白卡,组名是压在卡片上沿的小牌子,三列。 */
@Composable
private fun MedalWall(m: MembershipInfo, onWear: () -> Unit, onOpen: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(XhSpace.Xl)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("我的勋章", Modifier.weight(1f), style = SectionTitle)
            MemberButton("管理佩戴", onWear, kind = MemberButtonKind.Text)
        }
        MembershipLook.wall(m).forEach { (group, medals) ->
            Box(Modifier.fillMaxWidth().padding(top = XhSpace.Md)) {
                Column(
                    Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(XhRadius.Lg), ambientColor = MemberColors.Shadow, spotColor = MemberColors.Shadow)
                        .clip(RoundedCornerShape(XhRadius.Lg)).background(XhColors.Surface).padding(top = 32.dp, bottom = 20.dp, start = XhSpace.Md, end = XhSpace.Md),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    if (medals.isEmpty()) Text("暂无勋章", Modifier.fillMaxWidth(), style = Copy, textAlign = TextAlign.Center)
                    medals.chunked(3).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            row.forEach { md -> MedalTile(md, Modifier.weight(1f)) { onOpen(md.code) } }
                            repeat(3 - row.size) { Box(Modifier.weight(1f)) }
                        }
                    }
                }
                Text(
                    group.label,
                    Modifier.align(Alignment.TopCenter).offset(y = (-XhSpace.Md))
                        .shadow(3.dp, RoundedCornerShape(8.dp, 8.dp, 16.dp, 16.dp), ambientColor = MemberColors.Shadow, spotColor = MemberColors.Shadow)
                        .clip(RoundedCornerShape(8.dp, 8.dp, 16.dp, 16.dp)).background(XhColors.Surface)
                        .padding(horizontal = 24.dp, vertical = 6.dp),
                    style = XhType.Body.copy(color = XhColors.Text2, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                )
            }
        }
    }
}

@Composable
private fun MedalTile(md: Medal, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(XhRadius.Md)).clickable(role = Role.Button, onClickLabel = "${md.name}，${md.status}，查看详情", onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MedalImage(md.code, md.level?.coerceAtLeast(1), md.lit, 76.dp)
        Text(md.name, Modifier.padding(top = XhSpace.Sm), style = XhType.Body.copy(fontWeight = FontWeight.Medium, color = if (md.lit) XhColors.Text else MemberColors.Muted),
            textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(md.status, Modifier.padding(top = 2.dp), style = XhType.Caption.copy(color = if (md.lit) MemberColors.Accent else MemberColors.Muted))
    }
}

// ---------- 勋章详情 ----------

@Composable
fun BadgeDetailScreen(code: String, onBack: () -> Unit, open: (BizPage) -> Unit, onAction: (MemberAction) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember { MembershipState(pages, scope) }
    LaunchedEffect(st) { st.load() }
    NoticeToast(st)
    val info by st.info.collectAsState()
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar(MembershipLook.CERTIFICATIONS.firstOrNull { it.code == code }?.name ?: "勋章详情", onBack)
            LoadableContent(info, st::load, placeholder = BizPlaceholders.MEMBERSHIP) { m ->
                val track = m.tracks.firstOrNull { it.code == code }
                when {
                    track != null -> TrackDetail(m, track, open, onAction)
                    MembershipLook.isCertification(code) || m.certifications.any { it.code == code } -> CertDetail(m, code, open)
                    else -> EmptyState("该勋章暂不可查看，请返回会员中心")
                }
            }
        }
    }
}

private enum class DetailTab(val label: String) { Current("当前状态"), History("历史记录") }

@Composable
private fun TrackDetail(m: MembershipInfo, t: TrackInfo, open: (BizPage) -> Unit, onAction: (MemberAction) -> Unit) {
    var tab by remember { mutableStateOf(DetailTab.Current) }
    var preview by remember(t.code) { mutableIntStateOf(t.level.coerceIn(1, MembershipLook.maxLevel(t))) }
    val q = MembershipLook.quantity(t.code)
    val worn = t.code in m.featured
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = XhSpace.Page, vertical = XhSpace.Sm),
        verticalArrangement = Arrangement.spacedBy(XhSpace.Sm),
    ) {
        DetailTabs(tab) { tab = it }
        if (tab == DetailTab.Current) {
            // 大图与当前预览的等级
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                MedalImage(t.code, preview, preview <= t.level, 132.dp)
                val unlocked = preview <= t.level
                Text(MembershipLook.previewState(t, preview),
                    Modifier.clip(CircleShape).background(if (unlocked) XhColors.AccentSoft else XhColors.Line).padding(horizontal = XhSpace.Md, vertical = 4.dp),
                    style = XhType.Caption.copy(color = if (unlocked) MemberColors.Accent else XhColors.Text2, fontWeight = FontWeight.Medium))
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                    Text(t.name, style = XhType.Title.copy(fontSize = 22.sp, lineHeight = 30.sp))
                    Text(if (preview == t.level) MembershipLook.levelText(t) else LevelLabel.of(preview),
                        style = XhType.Title.copy(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = MemberColors.Accent))
                }
                // 看当前等级时比下一级的门槛(「13 / 25」),看别的等级比那一级的门槛
                val need = MembershipLook.threshold(t, if (preview == t.level) preview + 1 else preview)
                Text(if (need != null) "累计 ${t.points} / $need ${q.unit}${q.subject}" else "${q.action} ${t.points} ${q.unit}${q.subject}",
                    style = Copy, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!t.active) Text("这条成长线已下线，历史等级保留、仍可佩戴", style = XhType.Hint)
            }
            // 本级进度
            MemberSection {
                Text(MembershipLook.nextLevelText(t), style = XhType.Body.copy(fontWeight = FontWeight.Medium))
                MembershipLook.stepProgress(t)?.let { (done, need) ->
                    // 业务页只有浅色一套,轨道用 XhColors,深色模式下也不跟 HuangerTheme 变深
                    XhLinearProgress({ done.toFloat() / need }, Modifier.fillMaxWidth().padding(top = XhSpace.Sm).height(6.dp),
                        color = XhColors.Brand, trackColor = XhColors.AccentSoft)
                    Text("本级进度 $done/$need", Modifier.padding(top = 4.dp), style = XhType.Hint)
                }
            }
            // 佩戴
            Column(verticalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                MemberButton(if (worn) "已佩戴 · 管理佩戴" else "去佩戴", { open(BizPage.BadgeWear) }, Modifier.fillMaxWidth(),
                    kind = if (MembershipLook.nextStep(t.code) != null) MemberButtonKind.Secondary else MemberButtonKind.Primary, enabled = t.level > 0)
                Text(when { t.level <= 0 -> "到 ${LevelLabel.of(1)} 就能佩戴这枚勋章"; worn -> "正在佩戴，别人在你的主页能看到"; else -> "佩戴后，别人在你的主页能看到" },
                    Modifier.fillMaxWidth(), style = XhType.Hint.copy(color = MemberColors.Muted), textAlign = TextAlign.Center)
            }
            // 等级一览
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("等级一览", Modifier.weight(1f), style = SectionTitle)
                    Text("左右滑动，预览勋章", style = XhType.Hint.copy(color = MemberColors.Muted))
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                    (1..MembershipLook.maxLevel(t)).forEach { lv -> LevelChip(t, lv, lv == preview) { preview = lv } }
                }
            }
            MembershipLook.nextStep(t.code)?.let { (label, target) ->
                MemberButton(label, {
                    when (target) {
                        is TipKind -> open(BizPage.TipCompose(target))
                        is MemberAction -> onAction(target)
                    }
                }, Modifier.fillMaxWidth())
            }
        } else {
            Attainments(t)
            MemberSection { RecentUnits(t.code, open) }
        }
        Spacer(Modifier.height(XhSpace.Lg))
    }
}

/** 等级一览的一格(`achievement-level`)。 */
@Composable
private fun LevelChip(t: TrackInfo, lv: Int, selected: Boolean, onClick: () -> Unit) {
    val unlocked = lv <= t.level
    Column(
        Modifier.width(76.dp).clip(RoundedCornerShape(XhRadius.Lg))
            .background(if (selected) XhColors.AccentSoft else XhColors.Surface)
            .border(1.dp, if (selected) XhColors.Brand else Color.Transparent, RoundedCornerShape(XhRadius.Lg))
            .clickable(role = Role.Button, onClickLabel = "预览等级$lv", onClick = onClick).padding(vertical = XhSpace.Sm, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MedalImage(t.code, lv, unlocked, 44.dp)
        Text(LevelLabel.of(lv), style = XhType.Body.copy(fontWeight = FontWeight.SemiBold))
        Text(when { lv == t.level -> "当前"; unlocked -> "已解锁"; else -> "未解锁" },
            style = XhType.Caption.copy(color = if (unlocked) MemberColors.Accent else MemberColors.Muted))
    }
}

/** 历史记录:已达成的等级(按门槛与最近升级时间推)。 */
@Composable
private fun Attainments(t: TrackInfo) {
    val q = MembershipLook.quantity(t.code)
    MemberSection {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("成长足迹", Modifier.weight(1f), style = SectionTitle)
            Text("${t.level} 个等级已达成", style = XhType.Hint.copy(color = MemberColors.Muted))
        }
        if (t.level <= 0) {
            Text("还没有等级达成记录，每一次贡献都值得期待", Modifier.padding(top = XhSpace.Md), style = Copy)
        }
        (t.level downTo 1).forEach { lv ->
            Box(Modifier.padding(top = XhSpace.Lg).fillMaxWidth().height(0.5.dp).background(XhColors.Line))
            Row(Modifier.padding(top = XhSpace.Lg), horizontalArrangement = Arrangement.spacedBy(XhSpace.Md)) {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(XhRadius.Lg)).background(XhColors.AccentSoft), contentAlignment = Alignment.Center) {
                    MedalImage(t.code, lv, true, 52.dp)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                        Text("${t.name} ${LevelLabel.of(lv)}", style = XhType.Body.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold))
                        if (lv == t.level) Text("当前", Modifier.clip(CircleShape).background(XhColors.AccentSoft).padding(horizontal = XhSpace.Sm),
                            style = XhType.Caption.copy(color = MemberColors.Accent, fontWeight = FontWeight.Medium))
                    }
                    MembershipLook.threshold(t, lv)?.let { Text("等级要求：累计 $it ${q.unit}${q.subject}", style = Copy) }
                    if (lv == t.level) BizCopy.day(t.maxLevelAt)?.let { Text("达成：$it", style = Copy) }
                }
            }
        }
    }
}

/** 勋章详情里「该勋章最近贡献」:取一页的前几条,右上「全部」进完整列表。 */
@Composable
private fun RecentUnits(code: String, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val recent by produceState<Loadable<List<UnitItem>>>(Loadable.Loading, code) {
        value = try { Loadable.Ready(pages.membershipUnits(code, null, 5).items) } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e } catch (e: Exception) { Loadable.Failed(e.asBizError()) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("该勋章最近贡献", Modifier.weight(1f), style = SectionTitle)
            MemberButton("全部", { open(BizPage.Contributions(code)) }, kind = MemberButtonKind.Text, clickLabel = "查看该勋章全部贡献记录")
        }
        when (val r = recent) {
            Loadable.Loading -> CenterState(Modifier.height(72.dp)) { Spinner(20.dp) }
            is Loadable.Failed -> Text(BizCopy.errorText(r.error), style = Copy)
            is Loadable.Ready -> if (r.value.isEmpty()) Text("还没有贡献记录", style = Copy) else r.value.forEach { UnitRecord(it, null, XhColors.Page) }
        }
    }
}

@Composable
private fun CertDetail(m: MembershipInfo, code: String, open: (BizPage) -> Unit) {
    val cert = m.certifications.firstOrNull { it.code == code } ?: MembershipLook.CERTIFICATIONS.first { it.code == code }
    val valid = m.certifications.any { it.code == code }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(XhSpace.Page),
        verticalArrangement = Arrangement.spacedBy(XhSpace.Xl),
    ) {
        MemberSection(Alignment.CenterHorizontally) {
            MedalImage(code, null, valid, 132.dp)
            Text(cert.name, Modifier.padding(top = XhSpace.Sm), style = XhType.Title.copy(fontSize = 22.sp, lineHeight = 30.sp))
            Text(if (valid) "有效认证" else "未申请", style = XhType.Title.copy(color = MemberColors.Accent, fontWeight = FontWeight.Medium))
            Text("认证独立审核，不累计成长分。", Modifier.padding(top = XhSpace.Sm), style = Copy)
            if (valid) {
                MemberButton(if (code in m.featured) "已佩戴 · 管理佩戴" else "管理佩戴", { open(BizPage.BadgeWear) }, Modifier.padding(top = XhSpace.Md).fillMaxWidth())
            } else {
                Text("认证由运营审核开通，暂不支持在 App 里申请。", Modifier.padding(top = XhSpace.Sm), style = XhType.Hint, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun DetailTabs(selected: DetailTab, onSelect: (DetailTab) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(XhRadius.Md)).background(XhColors.AccentSoft).padding(4.dp)) {
        DetailTab.entries.forEach { t ->
            val on = t == selected
            Box(
                Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(XhRadius.Sm))
                    .background(if (on) XhColors.Surface else Color.Transparent).clickable(role = Role.Tab) { onSelect(t) },
                contentAlignment = Alignment.Center,
            ) { Text(t.label, style = XhType.Body.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium, color = if (on) MemberColors.Accent else XhColors.Text2)) }
        }
    }
}

// ---------- 管理佩戴 ----------

/** 管理佩戴(小程序 `edit?view=badges` 的 badge-editor):三列,按选择顺序展示,灰的不能选。 */
@Composable
fun BadgeWearScreen(onBack: () -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember { MembershipState(pages, scope) }
    LaunchedEffect(st) { st.load() }
    NoticeToast(st)
    val info by st.info.collectAsState()
    val saving by st.saving.collectAsState()
    val saved by st.saved.collectAsState()
    LaunchedEffect(saved) { if (saved > 0) onBack() }
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar("编辑徽章", onBack)
            LoadableContent(info, st::load) { m ->
                var chosen by remember(m) { mutableStateOf(m.featured.filter { it in m.wearable }) }
                val max = MembershipState.MAX_FEATURED
                Column(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(XhSpace.Page),
                        verticalArrangement = Arrangement.spacedBy(XhSpace.Md),
                    ) {
                        Text("最多选择 $max 枚展示。仅支持佩戴已激活的徽章，灰色徽章未激活。", style = Copy)
                        MemberSection {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("全部徽章", Modifier.weight(1f), style = SectionTitle)
                                Text("已选 ${chosen.size}/$max", style = XhType.Body.copy(color = XhColors.Brand, fontWeight = FontWeight.Medium))
                            }
                            Text("按选择顺序展示，再次点击可取消。", Modifier.padding(top = XhSpace.Sm, bottom = XhSpace.Md), style = Copy)
                            MembershipLook.wearOptions(m).chunked(3).forEach { row ->
                                Row(Modifier.padding(bottom = XhSpace.Sm), horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                                    row.forEach { md ->
                                        val order = chosen.indexOf(md.code) + 1
                                        WearOption(md, order, Modifier.weight(1f)) {
                                            chosen = MembershipLook.toggle(chosen, md.code, max)
                                        }
                                    }
                                    repeat(3 - row.size) { Box(Modifier.weight(1f)) }
                                }
                            }
                        }
                        if (m.featuredManual) {
                            MemberButton("恢复默认（按等级自动选）", { st.setFeatured(null) }, Modifier.align(Alignment.CenterHorizontally),
                                MemberButtonKind.Text, enabled = !saving, chevron = false)
                        }
                    }
                    Box(Modifier.fillMaxWidth().background(XhColors.Surface).navigationBarsPadding().padding(horizontal = XhSpace.Page, vertical = XhSpace.Md)) {
                        MemberButton("确定", { st.setFeatured(chosen) }, Modifier.fillMaxWidth(), enabled = !saving)
                    }
                }
            }
        }
    }
}

@Composable
private fun WearOption(md: Medal, order: Int, modifier: Modifier, onClick: () -> Unit) {
    val selected = order > 0
    Column(
        modifier.clip(RoundedCornerShape(XhRadius.Md)).background(if (selected) XhColors.AccentSoft else XhColors.Page)
            .clickable(enabled = md.lit, role = Role.Checkbox, onClickLabel = if (selected) "取消展示${md.name}" else "选择展示${md.name}", onClick = onClick)
            .alpha(if (md.lit) 1f else 0.6f).padding(vertical = XhSpace.Md, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MedalImage(md.code, md.level?.coerceAtLeast(1), md.lit, 56.dp)
        Text(md.name, Modifier.heightIn(min = 36.dp), style = XhType.Body.copy(fontWeight = FontWeight.Medium), textAlign = TextAlign.Center, maxLines = 2)
        Text(md.status, style = XhType.Caption.copy(color = MemberColors.Muted))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(
                Modifier.size(14.dp).clip(CircleShape).background(if (selected) XhColors.Brand else Color.Transparent)
                    .border(1.dp, if (selected) XhColors.Brand else XhColors.Text3, CircleShape),
                contentAlignment = Alignment.Center,
            ) { if (selected) Icon(HuangerIcons.Check, null, Modifier.size(10.dp), tint = XhColors.Inverse) }
            Text(when { !md.lit -> "未激活"; selected -> "已选 $order"; else -> "选择" },
                style = XhType.Caption.copy(fontWeight = FontWeight.Medium, color = if (selected) XhColors.Brand else XhColors.Text2))
        }
    }
}

// ---------- 贡献记录 ----------

/** 全部贡献记录(`contribution-history`);[track] 不为空只看这条线。 */
@Composable
fun ContributionsScreen(track: String?, onBack: () -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember(track) { MembershipState(pages, scope, track) }
    LaunchedEffect(st) { st.load() }
    val info by st.info.collectAsState()
    val pager by st.units.collectAsState()
    val s by pager.state.collectAsState()
    val list = rememberLazyListState()
    PagerEffects(pager, list)
    val names = (info as? Loadable.Ready)?.value
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar(if (track != null) "该勋章贡献记录" else "全部贡献记录", onBack)
            LazyColumn(Modifier.fillMaxSize().navigationBarsPadding(), list, contentPadding = PaddingValues(XhSpace.Page),
                verticalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                when {
                    s.initialLoading -> item { CenterState { Spinner(28.dp) } }
                    s.initialError -> item { ErrorState(s.error!!, pager::retry) }
                    s.empty -> item { EmptyState("还没有贡献记录") }
                    else -> items(s.items, key = { it.id }) { u -> UnitRecord(u, names?.nameOf(u.trackCode) ?: u.trackCode, XhColors.Surface) }
                }
                item { PagerFooter(s, pager::retry, endText = "已显示全部贡献记录") }
            }
        }
    }
}

/** 一条贡献(`contribution-record`):左边线名、生效/撤销、原因,右边分数与时间。 */
@Composable
private fun UnitRecord(u: UnitItem, trackName: String?, background: Color) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(XhRadius.Lg)).background(background).padding(XhSpace.Md),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            trackName?.let { Text(it, style = XhType.Body.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold)) }
            Text(MembershipLook.unitKind(u), style = Copy)
            if (u.reason.isNotBlank()) Text(u.reason, style = Copy, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(MembershipLook.unitPoints(u), style = XhType.Body.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (u.valid) MemberColors.Accent else MemberColors.Warning))
            BizCopy.day(u.createdAt)?.let { Text(it, style = Copy) }
        }
    }
}

// ---------- 小部件 ----------

private val SectionTitle = XhType.Title.copy(fontSize = 18.sp, lineHeight = 27.sp)
private val Copy = XhType.Body.copy(color = XhColors.Text2, lineHeight = 21.sp)

@Composable
private fun MemberSection(align: Alignment.Horizontal = Alignment.Start, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(XhRadius.Xl)).background(XhColors.Surface).padding(XhSpace.Lg),
        horizontalAlignment = align,
    ) { content() }
}

/** 会员几页的按钮三档(0.6.18 统一,同 RN `MemberButton`):主 = 品牌实底白字,次 = 浅橙底橙字,文字 = 链接色字 + 箭头。 */
internal enum class MemberButtonKind { Primary, Secondary, Text }

/** 规格:整行高 44、行内高 32(最窄 72),圆角统一 12,字 14/13 SemiBold;不可点整体变淡。 */
internal object MemberButtonSpec {
    val Radius = 12.dp
    val Height = 44.dp
    val SmallHeight = 32.dp
    val SmallMinWidth = 72.dp
    /** 深浅都 ≥ 4.5:1(浅 #BF4402/白 5.2,深色版宿主走 RN,Compose 只有浅色一套)。 */
    fun colors(kind: MemberButtonKind): Pair<Color, Color> = when (kind) {
        MemberButtonKind.Primary -> MemberColors.Accent to XhColors.Inverse
        MemberButtonKind.Secondary -> XhColors.AccentSoft to MemberColors.Accent
        MemberButtonKind.Text -> Color.Transparent to MemberColors.Accent
    }
}

@Composable
internal fun MemberButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: MemberButtonKind = MemberButtonKind.Primary,
    small: Boolean = false, enabled: Boolean = true, clickLabel: String? = null, chevron: Boolean = kind == MemberButtonKind.Text,
) {
    val (bg, fg) = MemberButtonSpec.colors(kind)
    val flat = kind == MemberButtonKind.Text
    val shape = RoundedCornerShape(MemberButtonSpec.Radius)
    Row(
        modifier.then(if (flat) Modifier.heightIn(min = MemberButtonSpec.SmallHeight)
            else if (small) Modifier.height(MemberButtonSpec.SmallHeight).widthIn(min = MemberButtonSpec.SmallMinWidth) else Modifier.height(MemberButtonSpec.Height))
            .alpha(if (enabled) 1f else 0.45f).clip(shape).background(bg, shape)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = clickLabel, onClick = onClick)
            .padding(horizontal = if (flat) 4.dp else if (small) 14.dp else XhSpace.Lg),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = XhType.Body.copy(color = fg, fontWeight = FontWeight.SemiBold, fontSize = if (small) 13.sp else 14.sp), maxLines = 1)
        if (chevron) Icon(HuangerIcons.Chevron, null, Modifier.padding(start = 2.dp).size(12.dp), tint = fg)
    }
}

private val Grayscale = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/** 勋章图:本地 assets 里的图;没点亮的用灰图并去色(小程序 `achievement-showcase__art--locked`)。 */
@Composable
fun MedalImage(code: String, level: Int?, lit: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val path = MedalArt.path(code, level, lit)
    // produceState 的 value 跨 key 保留:换 path(换等级 / 亮灰)时要先换成新图的缓存或清空,否则一直显示上一张
    val bmp by produceState(path?.let(MedalArt::cached), path) {
        value = path?.let(MedalArt::cached)
        if (path != null && value == null) value = MedalArt.load(context, path)
    }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b, null, Modifier.matchParentSize(), contentScale = ContentScale.Fit, colorFilter = if (lit) null else Grayscale)
        else if (path == null) Text(level?.let { LevelLabel.of(it) } ?: "图案待开放", style = XhType.Hint.copy(color = MemberColors.Muted))
    }
}
