package ai.xianhuang.agent.ui.biz

import androidx.compose.foundation.shape.CircleShape
import ai.xianhuang.agent.ui.components.shapeClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import ai.xianhuang.agent.ui.components.AlertDialog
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.theme.HuangerIcons

/** 详情页顶部:可横滑的几张图;没有图时一块浅橙底。 */
@Composable
private fun Gallery(photos: List<String>, title: String) {
    if (photos.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(180.dp).background(XhColors.AccentSoft), contentAlignment = Alignment.Center) {
            Text("暂无图片", style = XhType.Hint)
        }
        return
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        photos.take(9).forEach { NetImage(it, Modifier.width(if (photos.size == 1) 420.dp else 280.dp).height(200.dp), contentDescription = title) }
    }
}

/** 详情页的标题块:名字、一行说明、标签。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Headline(name: String, line: String?, tags: List<String>, shopTags: Boolean = false) {
    Column(Modifier.padding(horizontal = XhSpace.Page, vertical = XhSpace.Md), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(name, style = XhType.PageTitle.copy(fontWeight = FontWeight.Bold))
        if (!line.isNullOrBlank()) Text(line, style = XhType.Caption)
        if (tags.isNotEmpty()) {
            if (shopTags) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    maxLines = 2,
                ) { tags.forEach { XhTag(it) } }
            } else Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { tags.take(4).forEach { XhTag(it) } }
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth().padding(horizontal = XhSpace.Page, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(XhSpace.Md)) {
        Text(label, Modifier.width(56.dp), style = XhType.Hint)
        Text(value, Modifier.weight(1f), style = XhType.Body)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Row(Modifier.fillMaxWidth().padding(start = XhSpace.Page, end = XhSpace.Page, top = XhSpace.Lg, bottom = XhSpace.Sm), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(4.dp).height(16.dp).clip(RoundedCornerShape(2.dp)).background(XhColors.BrandOnSoft))
        Spacer(Modifier.width(XhSpace.Sm))
        Text(text, style = XhType.Title)
    }
}

/** 顶栏右边的收藏心。 */
@Composable
internal fun FavoriteAction(toggle: FavoriteToggle, title: String?, cover: String?) {
    val s by toggle.state.collectAsState()
    Box(
        Modifier.size(44.dp).shapeClickable(CircleShape, enabled = !s.busy, role = Role.Button, onClickLabel = if (s.on) "取消收藏" else "收藏") { toggle.toggle(title, cover) },
        contentAlignment = Alignment.Center,
    ) { Icon(HuangerIcons.Heart, if (s.on) "已收藏" else "收藏", Modifier.size(22.dp), tint = if (s.on) XhColors.Brand else XhColors.Text2) }
}

/** 顶栏右边的分享:[message] 为 null 时不显示(还没加载完、草稿);点了弹系统分享面板,文字末尾是 [ShareLinks] 的链接。 */
@Composable
internal fun ShareAction(message: String?) {
    message ?: return
    val context = androidx.compose.ui.platform.LocalContext.current
    Box(
        Modifier.size(44.dp).shapeClickable(CircleShape, role = Role.Button, onClickLabel = "分享") {
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                .putExtra(android.content.Intent.EXTRA_TEXT, message)
            runCatching { context.startActivity(android.content.Intent.createChooser(send, "分享到").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        },
        contentAlignment = Alignment.Center,
    ) { Icon(HuangerIcons.Share, "分享", Modifier.size(22.dp), tint = XhColors.Text2) }
}

// ---------- 店铺 ----------

@Composable
fun ShopDetailScreen(id: String, onBack: () -> Unit, open: (BizPage) -> Unit, openExternal: (ExternalLink) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember(id) { ShopDetailState(pages, scope, id) }
    LaunchedEffect(st) { st.load() }
    NoticeToast(st.favorite)
    val info by st.info.collectAsState()
    val ready = (info as? Loadable.Ready)?.value
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar(ready?.shop?.name ?: "店铺详情", onBack) {
                ShareAction(ready?.shop?.let(ShareLinks::shopMessage))
                FavoriteAction(st.favorite, ready?.shop?.name, ready?.shop?.coverUrl)
            }
            LoadableContent(info, st::load) { d ->
                val deals by st.deals.state.collectAsState()
                val branches by st.branches.state.collectAsState()
                val list = rememberLazyListState()
                LazyColumn(Modifier.fillMaxSize().navigationBarsPadding(), list, contentPadding = PaddingValues(bottom = XhSpace.Xl)) {
                    item { Gallery(d.photos.ifEmpty { listOfNotNull(d.shop.coverUrl) }, d.shop.name) }
                    item {
                        val line = listOfNotNull(BizCopy.shopLocation(d.shop).ifEmpty { null }, BizCopy.price(d.shop.avgPrice)?.let { "人均 ¥$it" }, BizCopy.rating(d.shop.rating)?.let { "$it 分" })
                        Headline(d.shop.name, line.joinToString(" · "), (listOfNotNull(d.shop.category) + d.shop.features).filter(String::isNotBlank).distinct(), shopTags = true)
                    }
                    // 平台补充:在哪些官方精选里(点了进榜单)、探店视频数
                    if (d.curationLists.isNotEmpty() || d.videoCount > 0) item {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = XhSpace.Page, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm),
                        ) {
                            d.curationLists.forEach { c -> XhChip("入选 · ${c.title}", false, { open(BizPage.Curation(c.id, c.title)) }) }
                            if (d.videoCount > 0) XhTag("${d.videoCount} 个探店视频", background = XhColors.AccentSoft, color = XhColors.BrandOnSoft)
                        }
                    }
                    item { d.shop.oneLiner?.let { Text(it, Modifier.padding(horizontal = XhSpace.Page), style = XhType.Body.copy(color = XhColors.Text2)) } }
                    item { InfoLine("品牌", d.brand) }
                    item { InfoLine("地址", d.shop.address) }
                    item { InfoLine("营业", d.openingHours) }
                    item { InfoLine("电话", d.tel) }
                    item { SectionTitle(deals.total?.takeIf { it > 0 }?.let { "团购（$it）" } ?: "团购") }
                    pagedSection(deals, st.deals, "这家店暂无在售团购") { deal -> DealRow(deal) { openExternal(ExternalLink(deal.webUrl, deal.appUrl)) } }
                    item { SectionTitle("分店") }
                    pagedSection(branches, st.branches, "没有找到其他分店") { b -> BranchRow(b) { open(BizPage.Shop(b.id)) } }
                }
                // 两段各自在末尾点「加载更多」;详情页里同时有两段列表,不按滑到底自动取
            }
        }
    }
}

/** 详情页里的一段分页小列表:首屏转圈、出错重试、空、末尾「加载更多」。 */
private fun <T> LazyListScope.pagedSection(s: PageState<T>, pager: Pager<T>, emptyText: String, row: @Composable (T) -> Unit) {
    when {
        s.initialLoading -> item { CenterState(Modifier.height(80.dp)) { Spinner(20.dp) } }
        s.initialError -> item { ErrorState(s.error!!, pager::retry, Modifier.height(120.dp)) }
        s.empty -> item { Text(emptyText, Modifier.padding(horizontal = XhSpace.Page, vertical = XhSpace.Sm), style = XhType.Hint) }
        else -> {
            items(s.items.size) { row(s.items[it]) }
            item {
                if (!s.endReached && s.error == null && !s.loading) {
                    Text(
                        "加载更多", Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = pager::loadMore).padding(XhSpace.Md),
                        style = XhType.Caption.copy(color = XhColors.BrandOnSoft), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                } else PagerFooter(s, pager::retry)
            }
        }
    }
}

@Composable
private fun DealRow(d: DealItem, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "去美团购买", onClick = onClick).padding(horizontal = XhSpace.Page, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
    ) {
        NetImage(d.imageUrl, Modifier.size(64.dp), RoundedCornerShape(XhRadius.Sm), contentDescription = d.title)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(d.title, style = XhType.Body.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BizCopy.price(d.sellPrice)?.let { Price(it, unit = "") }
                BizCopy.price(d.originalPrice)?.let { Text("¥$it", style = XhType.Hint.copy(textDecoration = TextDecoration.LineThrough)) }
            }
            d.validity?.let { Text(it, style = XhType.Hint, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Text("去美团", style = XhType.Caption.copy(color = XhColors.BrandOnSoft, fontWeight = FontWeight.SemiBold))
    }
}

@Composable
private fun BranchRow(b: ShopItem, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = XhSpace.Page, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
    ) {
        Column(Modifier.weight(1f)) {
            Text(b.name, style = XhType.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(b.address, BizCopy.distance(b.distanceM)).joinToString(" · "), style = XhType.Hint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(HuangerIcons.Chevron, null, Modifier.size(14.dp), tint = XhColors.Text3)
    }
}

// ---------- 地点(景区 / 酒店) ----------

@Composable
fun SpotDetailScreen(type: SpotType, id: String, onBack: () -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember(type, id) { SpotDetailState(pages, scope, type, id) }
    LaunchedEffect(st) { st.load() }
    NoticeToast(st.favorite)
    val info by st.info.collectAsState()
    val ready = (info as? Loadable.Ready)?.value
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar(ready?.spot?.name ?: "${type.label}详情", onBack) {
                ShareAction(ready?.spot?.let(ShareLinks::spotMessage))
                FavoriteAction(st.favorite, ready?.spot?.name, ready?.spot?.coverUrl)
            }
            LoadableContent(info, st::load) { d ->
                LazyColumn(Modifier.fillMaxSize().navigationBarsPadding(), contentPadding = PaddingValues(bottom = XhSpace.Xl)) {
                    item { Gallery(d.photos.ifEmpty { listOfNotNull(d.spot.coverUrl) }, d.spot.name) }
                    item {
                        val line = listOfNotNull(BizCopy.spotLine(d.spot).ifEmpty { null }, BizCopy.rating(d.spot.rating)?.let { "$it 分" })
                        Headline(d.spot.name, line.joinToString(" · "), listOf(type.label) + d.tags)
                    }
                    item { InfoLine("地址", d.spot.address) }
                    item { InfoLine("开放", d.openingHours) }
                    item { InfoLine("门票", d.ticketNote ?: if (d.spot.isFree == true) "免费" else null) }
                    item { InfoLine("预约", d.reservation) }
                    item { InfoLine("电话", d.tel) }
                    item { d.intro?.takeIf(String::isNotBlank)?.let { SectionTitle("介绍"); Text(it, Modifier.padding(horizontal = XhSpace.Page), style = XhType.Body) } }
                }
            }
        }
    }
}

/** 景区 / 酒店列表:顶上一个类型筛选,双列卡,下滑加载。 */
@Composable
fun SpotsScreen(initial: SpotType, onBack: () -> Unit, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    var type by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(initial) }
    val pager = remember(type) { Pager(scope) { c, l -> pages.spots(type, null, null, c, l) } }
    val s by pager.state.collectAsState()
    val grid = rememberLazyGridState()
    PagerEffects(pager, grid)
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar("景区与酒店", onBack)
            Row(Modifier.padding(horizontal = XhSpace.Page, vertical = XhSpace.Sm), horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                SpotType.entries.forEach { XhChip(it.label, type == it, { type = it }) }
            }
            if (!PageStatus(s, "暂时没有${type.label}", pager::retry)) {
                androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                    androidx.compose.foundation.lazy.grid.GridCells.Fixed(2), Modifier.fillMaxSize().navigationBarsPadding(), grid,
                    contentPadding = PaddingValues(XhSpace.Page),
                    horizontalArrangement = Arrangement.spacedBy(XhShopCard.Gap), verticalArrangement = Arrangement.spacedBy(XhShopCard.Gap),
                ) {
                    items(s.items.size, key = { s.items[it].id }) { i -> val it = s.items[i]; SpotCard(it, { open(BizPage.Spot(it.type, it.id)) }) }
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(2) }) { PagerFooter(s, pager::retry) }
                }
            }
        }
    }
}

// ---------- 精选 ----------

/** 某城市当前生效的精选榜单,游标分页。 */
@Composable
fun CurationsScreen(city: String, onBack: () -> Unit, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val pager = remember(city) { Pager(scope) { c, l -> pages.curations(city, c, l) } }
    val s by pager.state.collectAsState()
    val list = rememberLazyListState()
    PagerEffects(pager, list)
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar("精选榜单", onBack)
            if (!PageStatus(s, "这个城市还没有精选榜单", pager::retry)) {
                LazyColumn(Modifier.fillMaxSize().navigationBarsPadding(), list, PaddingValues(XhSpace.Page), verticalArrangement = Arrangement.spacedBy(XhSpace.Md)) {
                    items(s.items, key = { it.id }) { c ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(XhRadius.Lg)).background(XhColors.Surface)
                                .clickable(role = Role.Button) { open(BizPage.Curation(c.id, c.title)) }.padding(XhSpace.Lg),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
                        ) {
                            Box(Modifier.size(44.dp).clip(RoundedCornerShape(XhRadius.Md)).background(XhColors.AccentSoft), contentAlignment = Alignment.Center) {
                                Icon(HuangerIcons.Star, null, Modifier.size(22.dp), tint = XhColors.Brand)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(c.title, style = XhType.Title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(BizCopy.curationLine(c), style = XhType.Hint)
                            }
                            Icon(HuangerIcons.Chevron, null, Modifier.size(14.dp), tint = XhColors.Text3)
                        }
                    }
                    item { PagerFooter(s, pager::retry) }
                }
            }
        }
    }
}

/** 一个精选榜单里的店铺:双列卡,下滑加载。 */
@Composable
fun CurationScreen(listId: String, title: String?, onBack: () -> Unit, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val pager = remember(listId) { Pager(scope) { c, l -> pages.curationShops(listId, c, l) } }
    val s by pager.state.collectAsState()
    val grid = rememberLazyGridState()
    PagerEffects(pager, grid)
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar(title ?: "精选榜单", onBack)
            if (!PageStatus(s, "这个榜单还没有店铺", pager::retry)) {
                Box(Modifier.navigationBarsPadding()) { ShopGrid(s.items, grid, { open(BizPage.Shop(it.id)) }) { PagerFooter(s, pager::retry) } }
            }
        }
    }
}

// ---------- 路线 ----------
// 路线详情页在 RouteDetailScreen.kt

@Composable
internal fun ApplyDialog(onDismiss: () -> Unit, onApply: (String) -> Unit) {
    var msg by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("报名参加") },
        text = { OutlinedTextField(msg, { msg = it.take(200) }, placeholder = { Text("给发起人留句话（可不填）") }, minLines = 2) },
        confirmButton = { TextButton({ onApply(msg) }) { Text("提交报名", color = XhColors.Brand) } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}

/**
 * 店铺画像是数据侧生成的 Markdown:去掉引用标记(`[f:…]`、`[e:1]`),去掉和页面顶上重复的标题、一句话与「基本信息」段,
 * 剩下的(招牌与必点、适合场景等)按 Markdown 画。全是重复内容时为 null(不显示这一段)。
 */
object ShopProfile {
    private val CITE = Regex("""\[(?:f|e|s|r):[^\]]*]""")
    private val DUP_SECTIONS = setOf("基本信息")

    fun clean(raw: String?): String? {
        val text = raw?.replace(CITE, "")?.takeIf(String::isNotBlank) ?: return null
        val out = StringBuilder()
        var skipping = false
        for (line in text.lines()) {
            val t = line.trim()
            when {
                t.startsWith("# ") -> continue                       // 店名标题
                t.startsWith(">") -> continue                         // 一句话(顶上已有)
                t.startsWith("## ") -> { skipping = t.removePrefix("## ").trim() in DUP_SECTIONS; if (!skipping) out.appendLine(line) }
                skipping -> continue
                else -> out.appendLine(line.trimEnd())
            }
        }
        return out.toString().trim().replace(Regex("\n{3,}"), "\n\n").takeIf(String::isNotBlank)
    }
}
