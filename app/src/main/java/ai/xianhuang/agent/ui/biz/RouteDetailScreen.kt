package ai.xianhuang.agent.ui.biz

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.ui.components.Dialog
import androidx.compose.ui.window.DialogProperties
import ai.xianhuang.agent.ui.theme.HuangerIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/*
 * 路线详情页,照小程序 `route-management/pages/route-detail`(`RouteDetailSections`、`RoutePlanStopRow`、
 * `RouteRoadMapDialog`)排:提示条、概览卡(封面 + 标题、标签、四项指标)、路线地图卡、发起人卡、路线介绍、
 * 行程时间线、参与要求、底部操作栏。新后端没有的(浏览数、信用分、评价、性别年龄徽章、套餐)不显示。
 * 地图是后端用高德静态图生成的 PNG(`GET /v1/routes/:id/map/image`),App 不接高德 SDK。
 */

/** 路线地图卡的宽高比(后端默认 690×360)。 */
private const val MAP_RATIO = 690f / 360f

@Composable
fun RouteDetailScreen(id: String, onBack: () -> Unit, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember(id) { RouteDetailState(pages, scope, id) }
    LaunchedEffect(st) { st.load() }
    NoticeToast(st)
    NoticeToast(st.favorite)
    val info by st.info.collectAsState()
    val busy by st.busy.collectAsState()
    val deleted by st.deleted.collectAsState()
    LaunchedEffect(deleted) { if (deleted) onBack() }
    var applying by remember { mutableStateOf(false) }
    var confirmWithdraw by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var confirmCancel by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    var mapOpen by remember { mutableStateOf(false) }
    val ready = (info as? Loadable.Ready)?.value
    Box(Modifier.fillMaxSize().background(XhRouteDetail.Page)) {
        Column(Modifier.fillMaxSize()) {
            XhTopBar("路线详情", onBack, background = XhRouteDetail.Page) {
                ShareAction(ready?.route?.let(ShareLinks::routeMessage))
                if (ready != null && !ready.route.isDraft) FavoriteAction(st.favorite, ready.route.title, ready.route.coverUrl)
                if (ready != null) MoreMenu(listOfNotNull(
                    MoreItem("成员") { open(BizPage.RouteMembers(id)) }.takeIf { st.canSeeMembers(ready) },
                    MoreItem("取消招募", danger = true) { confirmCancel = true }.takeIf { st.canCancel(ready) },
                    MoreItem("举报") { reporting = true }.takeIf { st.canReport(ready) },
                ))
            }
            LoadableContent(info, st::load) { d ->
                val r = d.route
                val draft = st.isOwnDraft(d)
                LaunchedEffect(r.ownerId) { st.loadHost(r.ownerId) }
                val host by st.host.collectAsState()
                Column(Modifier.fillMaxSize()) {
                    LazyColumn(
                        Modifier.weight(1f).testTag("route-detail"),
                        contentPadding = PaddingValues(start = XhRouteDetail.ContentInset, end = XhRouteDetail.ContentInset, top = XhRouteDetail.ContentInset, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(XhRouteDetail.SectionGap),
                    ) {
                        notice(d, draft)?.let { n -> item { Notice(n) } }
                        item { Overview(d) { mapOpen = true } }
                        if (r.nodes.count { it.lat != null && it.lng != null } > 0) item { MapCard(st.map) { mapOpen = true } }
                        host?.let { h -> item { HostCard(h, r) { open(BizPage.User(h.accountId)) } } }
                        r.description?.takeIf(String::isNotBlank)?.let { text ->
                            item { Section("路线介绍") { Text(text, style = XhRouteDetail.OtherRequirement.copy(color = XhColors.Text)) } }
                        }
                        if (r.nodes.isNotEmpty()) {
                            item { SectionHeader("行程安排") }
                            itemsIndexed(r.nodes) { i, node -> StopRow(i + 1, node, if (i == 0) null else BizCopy.leg(node.transportMode, node.transportMin)) }
                        }
                        val reqs = requirementItems(r, draft)
                        if (reqs.isNotEmpty() || !r.requirements.isNullOrBlank()) item { Requirements(reqs, r.requirements) }
                    }
                    ActionBar(st, d, draft, busy,
                        onApply = { applying = true }, onWithdraw = { confirmWithdraw = true },
                        onPublish = { open(BizPage.RoutePublish(id)) }, onDelete = { confirmDelete = true },
                        onManage = { open(BizPage.RouteApplications(id)) }, onLeave = { confirmLeave = true })
                }
            }
        }
    }
    if (mapOpen && ready != null) MapFullScreen(st.map, ready.route) { mapOpen = false }
    if (applying) ApplyDialog(onDismiss = { applying = false }) { msg -> applying = false; st.apply(msg) }
    if (confirmWithdraw) {
        AlertDialog(
            onDismissRequest = { confirmWithdraw = false },
            title = { Text("撤回报名？") },
            text = { Text("撤回后名额会让给别人，之后还可以重新报名。") },
            confirmButton = { TextButton({ confirmWithdraw = false; st.withdraw() }) { Text("撤回", color = XhColors.Danger) } },
            dismissButton = { TextButton({ confirmWithdraw = false }) { Text("再想想") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除这份草稿？") },
            text = { Text("删除后找不回来，需要时可以再让晃儿规划一条。") },
            confirmButton = { TextButton({ confirmDelete = false; st.delete() }) { Text("删除", color = XhColors.Danger) } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("取消") } },
        )
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("退出这条路线？") },
            text = { Text("退出后名额会让给别人，想再参加需要重新报名。") },
            confirmButton = { TextButton({ confirmLeave = false; st.leave() }) { Text("退出", color = XhColors.Danger) } },
            dismissButton = { TextButton({ confirmLeave = false }) { Text("再想想") } },
        )
    }
    if (confirmCancel) {
        ReasonDialog("取消招募？", "取消原因（可不填，成员和报名人会看到）", "取消招募", onDismiss = { confirmCancel = false },
            text = "取消后路线不再招募，已加入的成员和待审核的报名都会收到通知，不能恢复。") { r -> confirmCancel = false; st.cancel(r) }
    }
    if (reporting) ReportDialog(onDismiss = { reporting = false }) { r, desc -> reporting = false; st.report(r, desc) }
}

/** 顶上的提示条;不需要时为 null。 */
private fun notice(d: RouteInfo, draft: Boolean): String? = when {
    draft -> "这是还没发布的草稿，只有你自己看得到"
    d.viewer?.applicationStatus == "PENDING" -> "你已申请参加，等待发起人同意"
    d.viewer?.actions?.contains("apply") == true -> "你即将加入这条路线，请确认信息与要求"
    else -> null
}

@Composable
private fun Notice(text: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 28.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFFFF0DF))
            .border(0.5.dp, Color(0xFFFFDFBD), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(HuangerIcons.Bell, null, Modifier.size(12.dp), tint = Color(0xFFE85B2A))
        Text(text, style = TextStyle11.copy(color = Color(0xFF8D4E24)))
    }
}

private val TextStyle11 = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, lineHeight = 16.sp)

/** 白卡片:圆角 12、细边、很淡的暖色阴影(`.route-detail-card`)。 */
@Composable
private fun DetailCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(XhRouteDetail.CardPadding),
    // 可点的卡片把点击交给这里,接在裁圆角之后:波纹不出卡片的圆角
    onClickLabel: String? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier.fillMaxWidth()
            .shadow(6.dp, XhRouteDetail.CardShape, ambientColor = XhRouteDetail.CardShadow, spotColor = XhRouteDetail.CardShadow)
            .clip(XhRouteDetail.CardShape).background(XhColors.Inverse)
            .border(0.5.dp, XhRouteDetail.CardBorder, XhRouteDetail.CardShape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick) else Modifier)
            .padding(padding),
    ) { content() }
}

@Composable
private fun SectionTitle(text: String) {
    Row(Modifier.padding(bottom = 10.dp).heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).height(16.dp).background(XhRouteDetail.SectionBar))
        Spacer(Modifier.width(7.dp))
        Text(text, style = XhRouteDetail.SectionTitle)
    }
}

/** 时间线前面那行标题(时间线各行是单独的卡片,不包在一张大卡里)。 */
@Composable
private fun SectionHeader(text: String) = Box(Modifier.padding(top = 4.dp)) { SectionTitle(text) }

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    DetailCard {
        Column {
            SectionTitle(title)
            content()
        }
    }
}

// ---------- 概览 ----------

/** 封面:路线封面,没有就用第一个有图的节点,再没有是品牌渐变。 */
internal fun coverOf(r: RouteItem): String? = r.coverUrl ?: r.nodes.firstNotNullOfOrNull { it.coverUrl?.takeIf(String::isNotBlank) }

/** 概览卡上的标签:城市、日期(没有写未定日期)、状态。 */
internal fun overviewTags(r: RouteItem): List<String> = listOfNotNull(
    r.cityName?.takeIf(String::isNotBlank),
    r.date?.takeIf(String::isNotBlank) ?: BizCopy.NO_DATE,
    BizCopy.routeStatus(r.status, r.recruitmentStatus),
).distinct().take(3)

@Composable
private fun Overview(d: RouteInfo, onOpenMap: () -> Unit) {
    val r = d.route
    val s = d.summary
    DetailCard(padding = PaddingValues(XhRouteDetail.OverviewPadding)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.width(XhRouteDetail.CoverWidth).height(XhRouteDetail.CoverHeight).clip(RoundedCornerShape(XhRouteDetail.CoverRadius))) {
                val cover = coverOf(r)
                if (cover != null) NetImage(cover, Modifier.matchParentSize(), contentDescription = r.title)
                else Box(Modifier.matchParentSize().background(XhRouteDetail.CoverBrush), contentAlignment = Alignment.Center) {
                    Icon(HuangerIcons.Route, null, Modifier.size(36.dp), tint = Color(0xCCFFFFFF))
                }
            }
            Column(Modifier.weight(1f).heightIn(min = XhRouteDetail.CoverHeight), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(r.title, style = XhRouteDetail.Title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 1.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    overviewTags(r).forEach { t ->
                        Text(t, Modifier.clip(RoundedCornerShape(XhRouteDetail.TagRadius)).background(XhRouteDetail.TagBackground).padding(horizontal = 6.dp, vertical = 1.dp), style = XhRouteDetail.Tag, maxLines = 1)
                    }
                }
                Metric(HuangerIcons.Clock, "时长", BizCopy.duration(s?.durationMin ?: durationFromNodes(r)))
                Metric(HuangerIcons.Route, "距离", BizCopy.routeDistance(s?.distanceKm))
                Metric(HuangerIcons.Alarm, "集合时间", BizCopy.meetingTime(r.departureAt))
                val hasPoints = r.nodes.any { it.lat != null && it.lng != null }
                Metric(HuangerIcons.Pin, "集合地点", r.meetingName?.takeIf(String::isNotBlank) ?: BizCopy.TBD, if (hasPoints) onOpenMap else null)
            }
        }
    }
}

/** 后端还没给汇总时按节点的开始时间和停留粗算(首节点开始到末节点结束)。 */
internal fun durationFromNodes(r: RouteItem): Int? {
    val first = r.nodes.firstOrNull()?.startAt?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() } ?: return null
    val lastNode = r.nodes.last()
    val last = lastNode.startAt?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() } ?: return null
    val min = java.time.Duration.between(first, last).toMinutes() + (lastNode.durationMin ?: 0)
    return min.toInt().takeIf { it > 0 }
}

@Composable
private fun Metric(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 21.dp).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = "查看路线地图", onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.width(16.dp), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(12.dp), tint = Color(0xFF777777)) }
        Text(label, Modifier.width(XhRouteDetail.MetricLabelWidth), style = XhRouteDetail.MetricLabel, maxLines = 1)
        Text(value, Modifier.weight(1f), style = XhRouteDetail.MetricValue, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

// ---------- 地图 ----------

/** 路线地图卡:按卡片像素宽高要后端的静态图,角上注明「高德地图」;点开全屏。 */
@Composable
private fun MapCard(map: RouteMapState, onOpen: () -> Unit) {
    Section("路线地图") {
        BoxWithConstraints(
            Modifier.fillMaxWidth().aspectRatio(MAP_RATIO).clip(RoundedCornerShape(8.dp)).background(XhRouteDetail.MapPlaceholder)
                .clickable(role = Role.Button, onClickLabel = "全屏查看路线地图", onClick = onOpen).testTag("route-map"),
        ) {
            val density = LocalDensity.current
            val (w, h) = with(density) { mapSize(maxWidth.toPx(), maxHeight.toPx()) }
            MapImage(map, w, h, Modifier.matchParentSize(), ContentScale.Crop)
            Text(
                "高德地图", Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xB3FFFFFF)).padding(horizontal = 5.dp, vertical = 1.dp),
                style = XhType.CardMeta.copy(color = XhColors.Text2),
            )
        }
    }
}

/** 卡片的像素宽高 → 请求尺寸:后端只收 200–1024,超出按比例缩到长边 1024。 */
internal fun mapSize(widthPx: Float, heightPx: Float, max: Int = 1024, min: Int = 200): Pair<Int, Int> {
    if (widthPx <= 0f || heightPx <= 0f) return 690 to 360
    val scale = minOf(1f, max / maxOf(widthPx, heightPx))
    return (widthPx * scale).roundToInt().coerceIn(min, max) to (heightPx * scale).roundToInt().coerceIn(min, max)
}

/** 取并显示一张路线图;取的时候转圈,失败是占位和「重试」。 */
@Composable
private fun MapImage(map: RouteMapState, w: Int, h: Int, modifier: Modifier, scale: ContentScale, zoom: Modifier = Modifier) {
    val state by remember(w, h) { map.image(w, h) }.collectAsState()
    val bitmap by androidx.compose.runtime.produceState<Bitmap?>(null, state) {
        value = (state as? Loadable.Ready)?.value?.let { bytes -> withContext(Dispatchers.Default) { NetImages.decode(bytes, 2048) } }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val b = bitmap
        when {
            b != null -> Image(b.asImageBitmap(), "路线地图", Modifier.matchParentSize().then(zoom), contentScale = scale)
            state is Loadable.Loading -> Spinner(20.dp)
            else -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(HuangerIcons.Route, null, Modifier.size(28.dp), tint = XhColors.BrandSoft)
                Text("地图暂时加载不出来", style = XhType.Hint)
                Text(
                    "重试", Modifier.clip(CircleShape).background(XhColors.AccentSoft).clickable(role = Role.Button) { map.retry(w, h) }.padding(horizontal = 12.dp, vertical = 4.dp),
                    style = XhType.Caption.copy(color = XhColors.BrandOnSoft, fontWeight = FontWeight.SemiBold),
                )
            }
        }
    }
}

/** 全屏地图(`RouteRoadMapDialog`):顶上标题和关闭,中间可双指缩放、拖动的大图,下面一张卡列节点序号和名字。 */
@Composable
internal fun MapFullScreen(map: RouteMapState, route: RouteItem, onDismiss: () -> Unit) {
    val points by map.points.collectAsState()
    val names = points?.map { it.title } ?: route.nodes.filter { it.lat != null && it.lng != null }.map { it.title }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // 0.7.3.10:窗口按整屏放,Android 15+ 上不再下移一个状态栏高、底部站点列表被裁(见 EdgeToEdgeDialogWindow)
        ai.xianhuang.agent.ui.components.EdgeToEdgeDialogWindow(lightSystemBars = true)
        // 窗口铺到导航条下面了,底部站点卡让开导航条
        Column(Modifier.fillMaxSize().testTag("route-map-dialog").background(Color(0xFFFAF7F2)).windowInsetsPadding(WindowInsets.navigationBars)) {
            Row(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).height(56.dp).padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("地图", Modifier.weight(1f), style = XhType.Title)
                Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "关闭", onClick = onDismiss), contentAlignment = Alignment.Center) {
                    Icon(HuangerIcons.Close, "关闭", Modifier.size(22.dp), tint = XhColors.Text2)
                }
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Color(0xFFE8DDD2)))
            val cfg = LocalConfiguration.current
            val density = LocalDensity.current
            // 全屏要大一号的图:按屏宽、高按屏幕比例(都夹在后端的范围里)
            val (w, h) = with(density) { mapSize(cfg.screenWidthDp.dp.toPx(), cfg.screenWidthDp.dp.toPx() * 1.25f) }
            var scale by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            val zoom = rememberTransformableState { z, pan, _ ->
                scale = (scale * z).coerceIn(1f, 5f)
                offset = if (scale <= 1f) Offset.Zero else offset + pan
            }
            Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(0.dp)).testTag("route-map-full")) {
                MapImage(
                    map, w, h, Modifier.matchParentSize(), ContentScale.Fit,
                    Modifier.pointerInput(Unit) { detectTapGestures(onDoubleTap = { scale = if (scale > 1f) 1f else 2.5f; offset = Offset.Zero }) }
                        .transformable(zoom).graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                )
                Text(
                    "高德地图", Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xB3FFFFFF)).padding(horizontal = 5.dp, vertical = 1.dp),
                    style = XhType.CardMeta.copy(color = XhColors.Text2),
                )
            }
            if (names.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp)
                        .shadow(8.dp, RoundedCornerShape(12.dp), ambientColor = XhColors.ShadowWarm, spotColor = XhColors.ShadowWarm)
                        .clip(RoundedCornerShape(12.dp)).background(XhColors.Inverse).border(0.5.dp, Color(0xFFE8DDD2), RoundedCornerShape(12.dp))
                        .heightIn(max = 180.dp).padding(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    Text("路线站点", Modifier.padding(start = 4.dp, bottom = 6.dp), style = XhType.Body.copy(fontWeight = FontWeight.SemiBold))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(names) { i, name ->
                            Text(
                                "${i + 1}. $name", Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFFFFF8EF)).padding(horizontal = 12.dp, vertical = 8.dp),
                                style = XhType.Body.copy(fontWeight = FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------- 发起人 ----------

@Composable
private fun HostCard(u: UserInfo, r: RouteItem, onClick: () -> Unit) {
    DetailCard(onClickLabel = "查看发起人主页", onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Avatar(u.avatarUrl, u.displayName, XhRouteDetail.HostAvatar, seed = u.accountId)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("与 ${u.displayName}", Modifier.weight(1f, fill = false), style = XhRouteDetail.HostTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // 和个人主页同一枚总等级徽章(ProfileLevelBadge)
                    u.level?.takeIf { it > 0 }?.let { ai.xianhuang.agent.ui.DrawerLevelBadge(it) }
                }
                val meta = listOfNotNull(BizCopy.publishedAgo(r.publishedAt), r.cityName?.takeIf(String::isNotBlank)?.let { "${it}路线主理人" } ?: "路线主理人")
                Text(meta.joinToString(" · "), style = XhRouteDetail.HostMeta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (u.tags.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    u.tags.take(3).forEach { t ->
                        Text(t, Modifier.clip(RoundedCornerShape(5.dp)).background(XhRouteDetail.BadgeBackground).padding(horizontal = 4.dp, vertical = 1.dp),
                            style = XhType.CardMeta.copy(color = XhRouteDetail.BadgeText, fontSize = 9.sp, lineHeight = 13.sp), maxLines = 1)
                    }
                }
            }
            Icon(HuangerIcons.Chevron, null, Modifier.size(12.dp), tint = Color(0xFF8C8C8C))
        }
    }
}

// ---------- 时间线 ----------

/** 时间线的一站(`RoutePlanStopRow` 只读):左图、序号,右边名字、类型标签、停留、到达时间、备注;前面一行交通。 */
@Composable
private fun StopRow(index: Int, node: RouteNodeItem, leg: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (leg != null) {
            Row(Modifier.padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.width(2.dp).height(14.dp).background(Color(0xFFE8DDD2)))
                Text(leg, style = XhRouteDetail.Leg)
            }
        }
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(XhRouteDetail.StopRadius)).background(XhColors.Inverse)
                .border(0.5.dp, XhRouteDetail.CardBorder, RoundedCornerShape(XhRouteDetail.StopRadius)).padding(XhRouteDetail.StopPadding),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Box(Modifier.width(XhRouteDetail.StopImageWidth).height(XhRouteDetail.StopImageHeight)) {
                    if (node.coverUrl != null) NetImage(node.coverUrl, Modifier.matchParentSize(), RoundedCornerShape(XhRouteDetail.StopImageRadius), contentDescription = node.title)
                    else Box(Modifier.matchParentSize().clip(RoundedCornerShape(XhRouteDetail.StopImageRadius)).background(XhRouteDetail.StopImageFallback), contentAlignment = Alignment.Center) {
                        Text("⌖", style = XhType.Title.copy(color = Color(0xFFE17632), fontSize = 20.sp))
                    }
                    Text(
                        "$index", Modifier.padding(start = 8.dp).width(14.dp).clip(RoundedCornerShape(bottomStart = 7.dp, bottomEnd = 7.dp)).background(XhRouteDetail.StopIndex)
                            .padding(top = 4.dp, bottom = 3.dp),
                        style = XhType.CardMeta.copy(color = XhColors.Inverse, fontWeight = FontWeight.Bold, fontSize = 10.sp, lineHeight = 14.sp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(node.title, style = XhRouteDetail.StopTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        stopTags(node.type).forEach { t ->
                            Text(t, Modifier.clip(RoundedCornerShape(6.dp)).background(XhRouteDetail.StopTagBackground).padding(horizontal = 4.dp, vertical = 1.dp),
                                style = XhType.CardMeta.copy(color = XhRouteDetail.StopTagText, fontSize = 9.sp, lineHeight = 13.sp), maxLines = 1)
                        }
                    }
                    node.durationMin?.takeIf { it > 0 }?.let { StopInfo(HuangerIcons.Clock, "停留${it}分钟") }
                    StopInfo(HuangerIcons.Alarm, "到达时间${BizCopy.clock(node.startAt) ?: BizCopy.TBD}")
                    node.note?.takeIf(String::isNotBlank)?.let { Text(it, style = XhRouteDetail.Leg.copy(color = XhColors.Text2), maxLines = 3, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}

/** 节点类型的两个小标签(同小程序 routeStopTags)。 */
internal fun stopTags(type: String?): List<String> = when (type?.uppercase()) {
    "SHOP" -> listOf("门店", "美食")
    "SCENIC" -> listOf("景点", "游览")
    "HOTEL" -> listOf("酒店", "住宿")
    "TRANSFER" -> listOf("交通", "换乘")
    else -> listOf("路线", "推荐")
}

@Composable
private fun StopInfo(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, Modifier.size(12.dp), tint = Color(0xFFE17632))
        Text(text, style = XhRouteDetail.StopInfo, maxLines = 1)
    }
}

// ---------- 参与要求 ----------

/** 参与要求的格子:只放后端给了的(人数、审核方式、报名截止);草稿还没定这些,不放。 */
internal fun requirementItems(r: RouteItem, draft: Boolean): List<String> {
    if (draft) return emptyList()
    return listOfNotNull(
        r.maxParticipants?.let { "${it}人同行" },
        if (r.status == "PUBLISHED") (if (r.requiresApproval) "需发起人审核" else "报名即加入") else null,
        BizCopy.dateTime(r.applyDeadlineAt)?.let { "$it 截止" },
        BizCopy.seats(r).takeIf { r.status == "PUBLISHED" },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Requirements(items: List<String>, other: String?) {
    Section("参与要求") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (items.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items.forEach { t ->
                        Box(
                            Modifier.heightIn(min = 31.dp).clip(RoundedCornerShape(XhRouteDetail.RequirementRadius))
                                .border(0.5.dp, XhRouteDetail.RequirementBorder, RoundedCornerShape(XhRouteDetail.RequirementRadius)).padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) { Text(t, style = XhRouteDetail.Requirement, maxLines = 1) }
                    }
                }
            }
            other?.takeIf(String::isNotBlank)?.let { Text(it, style = XhRouteDetail.OtherRequirement) }
        }
    }
}

// ---------- 底部操作栏 ----------

@Composable
private fun ActionBar(
    st: RouteDetailState, d: RouteInfo, draft: Boolean, busy: Boolean,
    onApply: () -> Unit, onWithdraw: () -> Unit, onPublish: () -> Unit, onDelete: () -> Unit,
    onManage: () -> Unit, onLeave: () -> Unit,
) {
    val action = st.primaryAction(d)
    if (action == null || action == RouteAction.SignIn) return
    Row(
        Modifier.fillMaxWidth().shadow(8.dp, ambientColor = XhColors.ShadowWarm, spotColor = XhColors.ShadowWarm).background(XhColors.Inverse)
            .navigationBarsPadding().padding(horizontal = XhRouteDetail.ContentInset, vertical = 10.dp).testTag("route-actions"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (draft && st.canDelete(d)) ActionButton("删除", onDelete, Modifier.weight(1f), primary = false, danger = true, busy = busy)
        val click = when (action) {
            RouteAction.Apply -> onApply
            RouteAction.Withdraw -> onWithdraw
            RouteAction.Publish -> onPublish
            RouteAction.Manage -> onManage
            RouteAction.Leave -> onLeave
            RouteAction.SignIn -> ({})
        }
        val quiet = action == RouteAction.Withdraw || action == RouteAction.Leave
        ActionButton(action.label, click, Modifier.weight(2f), primary = !quiet, busy = busy && action != RouteAction.Publish && action != RouteAction.Manage)
    }
}

/** `.detail-action`:圆角 9、44 高;主按钮品牌橙,次按钮白底细边,危险是浅红底红字。 */
@Composable
private fun ActionButton(text: String, onClick: () -> Unit, modifier: Modifier, primary: Boolean, danger: Boolean = false, busy: Boolean = false) {
    val shape = RoundedCornerShape(XhRouteDetail.ActionRadius)
    val (bg, fg, edge) = when {
        primary -> Triple(XhColors.Brand, XhColors.Inverse, XhColors.Brand)
        danger -> Triple(Color(0x14E85B2A), Color(0xFF6B3E26), Color(0x52E85B2A))
        else -> Triple(XhColors.Inverse, XhColors.Text, Color(0xFFE8DDD2))
    }
    Box(
        modifier.height(XhRouteDetail.ActionHeight).clip(shape).background(bg).border(0.5.dp, edge, shape)
            .clickable(enabled = !busy, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) Spinner(16.dp) else Text(text, style = XhType.Body.copy(color = fg, fontWeight = FontWeight.SemiBold, fontSize = 15.sp))
    }
}
