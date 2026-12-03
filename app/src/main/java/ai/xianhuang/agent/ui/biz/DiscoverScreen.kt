package ai.xianhuang.agent.ui.biz

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.theme.HuangerIcons

/** 发现:城市、搜索框、三个页签(宝藏店铺 / 今日路线 / 找晃友),店铺四种排序,双列卡,下滑加载。 */
@Composable
fun DiscoverScreen(state: DiscoverState, open: (BizPage) -> Unit) {
    val f by state.filters.collectAsState()
    LaunchedEffect(state) { state.loadCities() }
    Column(Modifier.fillMaxSize()) {
        XhTopBar("发现", onBack = null)
        SearchBar(state, f)
        XhTabs(DiscoverTab.entries, f.tab, { it.label }, state::selectTab)
        when (f.tab) {
            DiscoverTab.Shops -> ShopsTab(state, f, open)
            DiscoverTab.Routes -> RoutesTab(state, open)
            DiscoverTab.People -> PeopleTab(state, open)
        }
    }
}

@Composable
private fun SearchBar(state: DiscoverState, f: DiscoverState.Filters) {
    val cities by state.cities.collectAsState()
    var text by rememberSaveable { mutableStateOf(f.query) }
    var pick by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = XhSpace.Page, vertical = XhSpace.Sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm),
    ) {
        Box {
            Row(
                Modifier.clip(CircleShape).clickable(role = Role.Button) { pick = true }.padding(horizontal = 6.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(f.city?.name ?: "全部城市", style = XhType.Body.copy(fontWeight = FontWeight.SemiBold))
                Icon(HuangerIcons.Chevron, null, Modifier.size(12.dp).padding(start = 2.dp), tint = XhColors.Text2)
            }
            DropdownMenu(pick, { pick = false }) {
                DropdownMenuItem({ Text("全部城市") }, { pick = false; state.selectCity(null) })
                cities.forEach { c -> DropdownMenuItem({ Text(c.name) }, { pick = false; state.selectCity(c) }) }
            }
        }
        Row(
            Modifier.weight(1f).height(38.dp).clip(CircleShape).background(XhColors.Surface).border(0.6.dp, XhColors.Line, CircleShape)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(HuangerIcons.Search, null, Modifier.size(16.dp), tint = XhColors.Text3)
            Box(Modifier.weight(1f)) {
                if (text.isEmpty()) Text(if (f.tab == DiscoverTab.People) "搜昵称" else "搜店名、美食或街区", style = XhType.Caption.copy(color = XhColors.Text3))
                BasicTextField(
                    text, { text = it }, Modifier.fillMaxWidth(), singleLine = true, textStyle = XhType.Caption.copy(color = XhColors.Text),
                    cursorBrush = SolidColor(XhColors.Brand),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { state.search(text) }),
                )
            }
            if (text.isNotEmpty()) {
                Icon(HuangerIcons.Close, "清空", Modifier.size(16.dp).clickable { text = ""; state.search("") }, tint = XhColors.Text3)
            }
        }
    }
}

@Composable
private fun ShopsTab(state: DiscoverState, f: DiscoverState.Filters, open: (BizPage) -> Unit) {
    val pager by state.shops.collectAsState()
    val s by pager.state.collectAsState()
    val grid = rememberLazyGridState()
    PagerEffects(pager, grid)
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = XhSpace.Page, vertical = XhSpace.Sm),
            horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm),
        ) {
            PlaceSort.entries.forEach { XhChip(it.label, f.sort == it, { state.selectSort(it) }) }
            XhChip("景区", false, { open(BizPage.Spots(SpotType.Scenic)) })
            XhChip("酒店", false, { open(BizPage.Spots(SpotType.Hotel)) })
            XhChip("精选榜单", false, { open(BizPage.Curations(f.city?.code)) })
        }
        if (!PageStatus(s, "当前城市暂无店铺", pager::retry)) {
            ShopGrid(s.items, grid, { open(BizPage.Shop(it.id)) }) { PagerFooter(s, pager::retry, "已经看完当前城市的店铺") }
        }
    }
}

/** 双列店铺网格(发现页、精选列表、分店共用);[footer] 放在最后一整行。 */
@Composable
fun ShopGrid(
    items: List<ShopItem>,
    grid: androidx.compose.foundation.lazy.grid.LazyGridState,
    onOpen: (ShopItem) -> Unit,
    header: (@Composable () -> Unit)? = null,
    footer: @Composable () -> Unit,
) {
    LazyVerticalGrid(
        GridCells.Fixed(2), Modifier.fillMaxSize(), grid,
        contentPadding = PaddingValues(start = XhSpace.Page, end = XhSpace.Page, top = 4.dp, bottom = XhSpace.Xl),
        horizontalArrangement = Arrangement.spacedBy(XhShopCard.Gap), verticalArrangement = Arrangement.spacedBy(XhShopCard.Gap),
    ) {
        if (header != null) item(span = { GridItemSpan(2) }) { header() }
        items(items, key = { it.id }) { ShopCard(it, { onOpen(it) }) }
        item(span = { GridItemSpan(2) }) { footer() }
    }
}

@Composable
private fun RoutesTab(state: DiscoverState, open: (BizPage) -> Unit) {
    val pager by state.routes.collectAsState()
    val s by pager.state.collectAsState()
    val list = rememberLazyListState()
    PagerEffects(pager, list)
    if (PageStatus(s, "暂时没有正在招募的路线", pager::retry)) return
    LazyColumn(
        Modifier.fillMaxSize(), list, PaddingValues(horizontal = XhSpace.Page, vertical = XhSpace.Sm),
        verticalArrangement = Arrangement.spacedBy(XhSpace.Md),
    ) {
        items(s.items, key = { it.id }) { RouteCard(it, { open(BizPage.Route(it.id)) }) }
        item { PagerFooter(s, pager::retry) }
    }
}

@Composable
private fun PeopleTab(state: DiscoverState, open: (BizPage) -> Unit) {
    val pager by state.people.collectAsState()
    val pages = LocalBizPages.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val rows = remember(pager) { FollowRows(pages, scope) { pager } }
    NoticeToast(rows)
    UserList(pager, rows, "没有找到晃友", open)
}

/** 分页的用户列表(找晃友、关注 / 粉丝 / 晃友列表);[direct] 为 true 时每人多一个「发私聊」。 */
@Composable
fun UserList(pager: Pager<UserItem>, rows: FollowRows, emptyText: String, open: (BizPage) -> Unit, direct: Boolean = false) {
    val s by pager.state.collectAsState()
    val busy by rows.busy.collectAsState()
    val me = LocalBizPages.current.myAccountId
    val list = rememberLazyListState()
    PagerEffects(pager, list)
    if (PageStatus(s, emptyText, pager::retry)) return
    LazyColumn(Modifier.fillMaxSize(), list) {
        items(s.items, key = { it.accountId }) { u ->
            val other = u.accountId != me
            UserRow(
                u, { open(BizPage.User(u.accountId)) }, if (other) ({ rows.toggle(u) }) else null, u.accountId in busy,
                onDirect = if (direct && other) ({ open(BizPage.DirectWith(u.accountId)) }) else null,
            )
        }
        item { PagerFooter(s, pager::retry) }
    }
}
