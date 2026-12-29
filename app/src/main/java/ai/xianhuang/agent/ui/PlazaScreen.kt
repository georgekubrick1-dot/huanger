package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.PlazaDetail
import ai.xianhuang.agent.account.PlazaItem
import ai.xianhuang.agent.lushu.Load
import ai.xianhuang.agent.lushu.PlazaTab
import ai.xianhuang.agent.lushu.PlazaUi
import ai.xianhuang.agent.lushu.PlazaViewModel
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerCard
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.SearchField
import ai.xianhuang.agent.ui.components.SegmentedControl
import ai.xianhuang.agent.ui.components.SelectChip
import ai.xianhuang.agent.ui.components.FilterMenu
import ai.xianhuang.agent.ui.components.TopBar
import ai.xianhuang.agent.ui.components.ValueTone
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerSpace
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.Locale

/**
 * 路书广场(登录可见):热门 / 最新两段;路书可以按 App 筛、搜索,点开看摘要。只展示摘要,不给全文。
 * 服务端字段都按可选读:缺了的不显示。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlazaScreen(vm: PlazaViewModel, appLabel: (String) -> String, initialTab: PlazaTab = PlazaTab.Hot, onBack: () -> Unit, onSignIn: () -> Unit) {
    val ui by vm.ui.collectAsState()
    LaunchedEffect(vm) { vm.select(initialTab); vm.start() }
    val detail = ui.detail
    BackHandler(enabled = detail != null) { vm.closeDetail() }
    ai.xianhuang.agent.ui.xh.XhPage(enabled = detail == null) {
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            TopBar(stringResource(R.string.rb_plaza_title), HuangerIcons.Back, { if (detail != null) vm.closeDetail() else onBack() }, stringResource(R.string.back))
            // 点开一本时列表这一层(滚动位置、筛选)留着:返回时回到进去时看的那一条,不回顶部
            ai.xianhuang.agent.ui.components.BackStackStates(LushuCopy.pageKeys(detail != null)) { _ ->
            if (detail != null) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = HuangerSpace.Page)) {
                    Spacer(Modifier.height(HuangerSpace.S4))
                    (detail as? Load.Ready)?.let { PlazaDetailBody(it.data, appLabel, vm::toggleLike) }
                }
                return@BackStackStates
            }
            val signedOut = (ui.items as? Load.Error)?.signedOut == true
            if (signedOut) {
                Box(Modifier.padding(horizontal = HuangerSpace.Page)) { SignInPrompt(stringResource(R.string.rb_plaza_login), onSignIn) }
                return@BackStackStates
            }
            Column(Modifier.padding(horizontal = HuangerSpace.Page, vertical = 4.dp)) {
                ai.xianhuang.agent.ui.xh.XhTabs(
                    listOf(stringResource(R.string.rb_plaza_hot), stringResource(R.string.rb_plaza_new), stringResource(R.string.rb_plaza_likes)),
                    ui.tab.ordinal, { vm.select(PlazaTab.entries[it]) }, tags = listOf("rb-tab-hot", "rb-tab-new", "rb-tab-likes"),
                )
            }
            Column(Modifier.padding(horizontal = HuangerSpace.Page)) {
                Box(Modifier.padding(top = 8.dp, bottom = 8.dp)) { SearchField(ui.query, vm::search, stringResource(R.string.rb_plaza_search), Modifier.testTag("rb-search"), onSubmit = vm::submitSearch) }
                PlazaFilters(ui, appLabel, vm::filterApp, vm::filterBrand)
            }
            val refreshing = (ui.items as? Load.Ready)?.refreshing == true
            PullToRefreshBox(refreshing, vm::refresh, Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxSize().verticalScroll(ai.xianhuang.agent.ui.components.rememberAnchoredScrollState()).windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = HuangerSpace.Page)) {
                    Spacer(Modifier.height(HuangerSpace.S8))
                    PlazaList(ui, appLabel, vm::open, vm::more, vm::refresh)
                    Spacer(Modifier.height(HuangerSpace.S24))
                }
            }
            }
        }
    }
    }
}

/**
 * 老广场筛选(0.6.17.2):App 下拉菜单。老广场接口没有场景字段,0.7.2.x 去掉按关键词猜场景的菜单。
 * App 只列认得名字的(手机上的名字或内置知识里登记的),只剩包名的不进菜单,界面上不出现包名。
 * 品牌:服务端不支持([PlazaUi.brands] 为 null)时不显示;选了品牌但服务端没按品牌筛时下面提示一句。
 */
@Composable
internal fun PlazaFilters(
    ui: PlazaUi, appLabel: (String) -> String,
    onApp: (String?) -> Unit, onBrand: (String?) -> Unit,
) {
    val appOptions = AppNames.filterOptions(ui.apps.map { (pkg, name) -> pkg to name.takeIf { it != pkg } }, appLabel)
    // 0.6.19.0:场景 / App / 品牌 等分铺满一行(和上面 热门/最新/点赞 一样宽)
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("rb-plaza-filters"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (appOptions.isNotEmpty()) FilterMenu(LushuCopy.APP,
            listOf<Pair<String?, String>>(null to stringResource(R.string.rb_plaza_all_apps)) + appOptions,
            ui.app, onApp, Modifier.weight(1f).testTag("rb-plaza-app"))
        // 0.7.2:去掉品牌筛选(决定 5),[onBrand] 只为老调用方保留
    }
}

@Composable
fun PlazaList(ui: PlazaUi, appLabel: (String) -> String, onOpen: (PlazaItem) -> Unit, onMore: () -> Unit, onRetry: () -> Unit) {
    when (val s = ui.items) {
        Load.Loading -> EmptyNote(stringResource(R.string.rb_loading))
        is Load.Error -> RetryNote(s.message, onRetry)
        is Load.Ready -> GroupCard(Modifier.testTag("rb-plaza-list")) {
            if (s.data.isEmpty()) EmptyNote(stringResource(R.string.rb_plaza_empty))
            else s.data.forEachIndexed { i, it ->
                val xh = ai.xianhuang.agent.ui.xh.LocalXhTokens.current
                ListRow(if (xh != null) null else HuangerIcons.Route, ai.xianhuang.agent.lushu.LushuShareFlow.slotted(it.task).ifBlank { "—" }, PlazaCopy.meta(it, appLabel), first = i == 0,
                    leading = if (xh != null) ({ ai.xianhuang.agent.ui.xh.XhIconImage(ai.xianhuang.agent.ui.xh.XhIcon.Lushu) }) else null, leadingWidth = 28.dp,
                    detail = LushuCardCopy.maskNick(it.pioneer)?.let { p -> stringResource(R.string.rb_plaza_pioneer, p) },
                    onClick = { onOpen(it) }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (it.likeCount > 0) LikeCount(it.likeCount)
                        it.successRate?.let { r -> RowValue(LushuShareCopy.percent(r), ValueTone.Ok) }
                    }
                }
            }
        }
    }
    val next = ui.next
    if (next != null && ui.items is Load.Ready) AutoLoadMore(next, ui.loadingMore, onMore, Modifier.padding(top = 4.dp))
}

/** 列表里的点赞数:小心形 + 数字。 */
@Composable
internal fun LikeCount(n: Int) {
    val c = HuangerTheme.colors
    Row(Modifier.testTag("rb-like-count"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        if (ai.xianhuang.agent.ui.xh.LocalXhTokens.current != null) {
            ai.xianhuang.agent.ui.xh.XhFavoriteGlyph()
            Text(n.toString(), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = c.ink2)
        } else {
            androidx.compose.material3.Icon(HuangerIcons.Heart, stringResource(R.string.rb_detail_kpi_likes), Modifier.size(13.dp), tint = c.ink3)
            Text(n.toString(), style = HuangerType.Hint, color = c.ink3)
        }
    }
}

@Composable
private fun RetryNote(message: String?, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        EmptyNote(stringResource(R.string.rb_error, message ?: stringResource(R.string.rb_failed_generic)))
        HuangerButton(stringResource(R.string.retry), onRetry, kind = ButtonKind.Secondary, size = ButtonSize.Small)
    }
}

/** 广场上一条的副标题:App · 几步 · 几人共建,缺的不写。 */
object PlazaCopy {
    const val ALL_BRANDS = "全部品牌"
    const val BRAND = "品牌"
    const val BRAND_IGNORED = "服务器暂不支持按品牌筛选，下面是全部品牌的路书"

    /** 品牌选项:中文名(服务端 label,没有按本机表)+ 本数。 */
    fun brandChip(b: ai.xianhuang.agent.account.PlazaBrand): String {
        val name = b.label.ifBlank { ai.xianhuang.agent.lushu.DeviceBrand.label(b.brand) }
        return if (b.count > 0) "$name ${b.count}" else name
    }

    /**
     * 详情里「录制手机」一行(只在系统相关的路书显示):品牌中文名 + 机型 + 系统版本;品牌未知写「未知品牌」(机型有就照写)。
     * 服务端没给品牌(老服务端)返回 null,不显示。
     */
    fun device(brand: String?, model: String?, osVersion: String?): String? {
        val b = brand?.takeIf(String::isNotBlank) ?: return null
        val os = osVersion?.takeIf(String::isNotBlank)?.let { v -> "Android " + v.substringBefore(" (").trim() }
        return listOfNotNull(ai.xianhuang.agent.lushu.DeviceBrand.label(b), model?.takeIf(String::isNotBlank), os).joinToString(" · ")
    }

    fun meta(i: PlazaItem, appLabel: (String) -> String): String = listOfNotNull(
        AppNames.of(i.appName, i.packageName, appLabel),
        i.shownSteps.takeIf { it > 0 }?.let { ai.xianhuang.agent.i18n.tr(R.string.rb_plaza_steps, it) },
        i.contributors.takeIf { it > 0 }?.let { ai.xianhuang.agent.i18n.tr(R.string.rb_plaza_contributors, it) },
    ).joinToString(" · ")
}

