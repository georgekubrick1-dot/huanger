package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.biz.LevelLabel
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import ai.xianhuang.agent.ui.DefaultAvatarImage
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.ui.theme.HuangerIcons

/** 距底还剩这么多项时就去取下一页。 */
const val PREFETCH_DISTANCE = 6

/** 列表滑到距底 [PREFETCH_DISTANCE] 项内时自动 [Pager.loadMore];第一次进来先取首页。 */
@Composable
fun <T> PagerEffects(pager: Pager<T>, list: LazyListState) {
    LaunchedEffect(pager) { pager.loadMore() }
    val nearEnd by remember(list) {
        derivedStateOf {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - PREFETCH_DISTANCE
        }
    }
    // 滑到底、或一页太短填不满屏时接着取;加载完一页 items 变了会再看一次
    val s by pager.state.collectAsState()
    LaunchedEffect(s.items.size, s.loading, nearEnd) { if (nearEnd && !s.loading) pager.loadMore() }
}

@Composable
fun <T> PagerEffects(pager: Pager<T>, grid: LazyGridState) {
    LaunchedEffect(pager) { pager.loadMore() }
    val nearEnd by remember(grid) {
        derivedStateOf {
            val info = grid.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - PREFETCH_DISTANCE
        }
    }
    val s by pager.state.collectAsState()
    LaunchedEffect(s.items.size, s.loading, nearEnd) { if (nearEnd && !s.loading) pager.loadMore() }
}

// ---------- 状态 ----------

/** 列表末尾一行:加载中转圈 / 出错点击重试 / 到底「没有更多了」。 */
@Composable
fun PagerFooter(state: PageState<*>, onRetry: () -> Unit, endText: String = "没有更多了", textColor: Color = XhColors.Text3) {
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(XhSpace.Md), contentAlignment = Alignment.Center) {
        when {
            state.items.isEmpty() -> Unit
            state.error != null -> Text(
                "加载失败，点击重试", Modifier.clickable(role = Role.Button, onClick = onRetry).padding(XhSpace.Sm),
                style = XhType.Caption.copy(color = XhColors.BrandOnSoft),
            )
            state.loading -> Spinner(18.dp)
            state.endReached -> Text(endText, style = XhType.Hint.copy(color = textColor))
        }
    }
}

/** 整页的加载中 / 出错 / 空。返回 true 表示已经画了状态,调用方不用再画列表。 */
@Composable
fun PageStatus(state: PageState<*>, emptyText: String, onRetry: () -> Unit, modifier: Modifier = Modifier): Boolean = when {
    state.initialLoading -> { CenterState(modifier) { Spinner(28.dp) }; true }
    state.initialError -> { ErrorState(state.error!!, onRetry, modifier); true }
    state.empty -> { EmptyState(emptyText, modifier); true }
    else -> false
}

/**
 * 一次性加载的三态。给了 [placeholder](一份只用来量尺寸的空数据)时,首次加载按真内容的样子画但看不见、上面一个转圈,
 * 占位和真内容一样高,数据到了不跳;不给时是居中转圈。
 */
@Composable
fun <T> LoadableContent(
    value: Loadable<T>, onRetry: () -> Unit, modifier: Modifier = Modifier, placeholder: T? = null, content: @Composable (T) -> Unit,
) {
    when (value) {
        Loadable.Loading -> if (placeholder != null) GhostState(modifier) { content(placeholder) } else CenterState(modifier) { Spinner(28.dp) }
        is Loadable.Failed -> ErrorState(value.error, onRetry, modifier)
        is Loadable.Ready -> content(value.value)
    }
}

@Composable
fun Spinner(size: Dp) = CircularProgressIndicator(Modifier.size(size), color = XhColors.Brand, strokeWidth = 2.dp)

/** 首次加载的占位:把真内容的样子画出来但看不见(不可点、读屏跳过),顶上居中一个转圈。 */
@Composable
fun GhostState(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.testTag("ghost-state")) {
        Box(Modifier.alpha(0f).clearAndSetSemantics {}) { content() }
        Box(Modifier.fillMaxWidth().heightIn(max = 160.dp).padding(top = 64.dp), contentAlignment = Alignment.Center) { Spinner(28.dp) }
    }
}

@Composable
fun CenterState(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.fillMaxWidth().heightIn(min = 240.dp).padding(XhSpace.Xl), contentAlignment = Alignment.Center) { content() }
}

@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier, textColor: Color = XhColors.Text2) = CenterState(modifier) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(XhSpace.Md)) {
        Box(Modifier.size(56.dp).background(XhColors.AccentSoft, CircleShape), contentAlignment = Alignment.Center) {
            Icon(HuangerIcons.Leaf, null, Modifier.size(26.dp), tint = XhColors.BrandSoft)
        }
        Text(text, style = XhType.Caption.copy(color = textColor), textAlign = TextAlign.Center)
    }
}

@Composable
fun ErrorState(error: BizError, onRetry: () -> Unit, modifier: Modifier = Modifier, textColor: Color = XhColors.Text2) = CenterState(modifier) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(XhSpace.Md)) {
        Text(BizCopy.errorText(error), style = XhType.Caption.copy(color = textColor), textAlign = TextAlign.Center)
        XhButton("重新加载", onRetry, primary = false)
    }
}

// ---------- 控件 ----------

/** 顶栏:左返回(没有就留空),标题居中,右边可放按钮。透明底时用于插画上。 */
@Composable
fun XhTopBar(title: String, onBack: (() -> Unit)?, background: Color = XhColors.Page, right: (@Composable RowScope.() -> Unit)? = null) {
    Box(Modifier.fillMaxWidth().background(background).windowInsetsPadding(WindowInsets.statusBars).height(48.dp).padding(horizontal = 4.dp)) {
        if (onBack != null) {
            Box(
                Modifier.align(Alignment.CenterStart).size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) { Icon(HuangerIcons.Back, "返回", Modifier.size(22.dp), tint = XhColors.Text) }
        }
        Text(title, Modifier.align(Alignment.Center).padding(horizontal = 56.dp), style = XhType.PageTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (right != null) Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically, content = right)
    }
}

/** 品牌按钮:实心橙(主)或浅橙底橙字(次)。 */
@Composable
fun XhButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = true, enabled: Boolean = true, busy: Boolean = false) {
    val bg = if (primary) XhColors.Brand else XhColors.AccentSoft
    val fg = if (primary) XhColors.Inverse else XhColors.BrandOnSoft
    Box(
        modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(XhRadius.Md)).background(if (enabled) bg else bg.copy(alpha = 0.5f))
            .clickable(enabled = enabled && !busy, role = Role.Button, onClick = onClick).padding(horizontal = XhSpace.Lg, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = fg, strokeWidth = 2.dp)
        else Text(text, style = XhType.Body.copy(color = fg, fontWeight = FontWeight.SemiBold), maxLines = 1)
    }
}

/** 胶囊:排序、页签、筛选。选中是橙底白字。 */
@Composable
fun XhChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.height(30.dp).clip(CircleShape)
            .background(if (selected) XhColors.Brand else XhColors.Surface)
            .border(BorderStroke(0.6.dp, if (selected) XhColors.Brand else XhColors.Line), CircleShape)
            .clickable(role = Role.Tab, onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = XhType.Caption.copy(color = if (selected) XhColors.Inverse else XhColors.Text2, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal))
    }
}

/** 页签条:文字加下面一段橙色短线。 */
@Composable
fun <T> XhTabs(items: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = XhSpace.Page), horizontalArrangement = Arrangement.spacedBy(XhSpace.Xl)) {
        items.forEach { t ->
            val on = t == selected
            Column(
                Modifier.clickable(role = Role.Tab) { onSelect(t) }.padding(vertical = XhSpace.Sm),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(label(t), style = if (on) XhType.Title else XhType.Body.copy(color = XhColors.Text3))
                Spacer(Modifier.height(4.dp))
                Box(Modifier.width(18.dp).height(3.dp).clip(CircleShape).background(if (on) XhColors.Brand else Color.Transparent))
            }
        }
    }
}

/** 小标签:浅橙底橙字。 */
@Composable
fun XhTag(text: String, modifier: Modifier = Modifier, background: Color = LocalXhCardColors.current.tagBackground, color: Color = LocalXhCardColors.current.tagText) {
    Text(
        text, modifier.clip(RoundedCornerShape(XhShopCard.TagRadius)).background(background).padding(horizontal = 4.dp, vertical = 2.dp),
        style = XhType.CardMeta.copy(color = color), maxLines = 1,
    )
}

/** 等级徽章:「L3」。 */
@Composable
fun LevelBadge(level: Int?) {
    // 还没有等级(L0)不挂徽章
    if (level == null || level <= 0) return
    Text(
        LevelLabel.of(level), Modifier.clip(CircleShape).background(XhColors.Brand).padding(horizontal = 7.dp, vertical = 1.dp),
        style = XhType.Hint.copy(color = XhColors.Inverse, fontWeight = FontWeight.Bold, fontSize = 11.sp),
    )
}

/**
 * 圆形头像:有图铺图;没设或取不到时画设计稿默认头像(3 张插画,按 [seed] 固定选一张,和 RN `Avatar` 同一套规则和图),
 * 不写名字首字。[seed] 给账号 id;不给时用 [name] 选,[name] 也作读屏说明。
 */
@Composable
fun Avatar(url: String?, name: String, size: Dp, modifier: Modifier = Modifier, seed: String? = null) {
    val bitmap = rememberNetBitmap(url?.takeIf { it.isNotBlank() }, maxSide = 256)
    Box(
        modifier.size(size).clip(CircleShape).background(XhColors.AccentSoft).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        val b = bitmap
        if (b != null) androidx.compose.foundation.Image(b.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        else DefaultAvatarImage(seed ?: name, Modifier.matchParentSize())
    }
}

/** 白卡片。 */
@Composable
fun XhCard(modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(XhSpace.Lg), content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(XhRadius.Lg)).background(XhColors.Surface)
            .border(0.6.dp, XhColors.Line, RoundedCornerShape(XhRadius.Lg)).padding(padding),
    ) { content() }
}

/** 一行入口:图标、标题、右边说明和箭头。 */
@Composable
fun EntryRow(icon: ImageVector, title: String, value: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = XhSpace.Lg),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = XhColors.Text2)
        Text(title, Modifier.weight(1f), style = XhType.Body)
        if (value != null) Text(value, style = XhType.Hint)
        Icon(HuangerIcons.Chevron, null, Modifier.size(14.dp), tint = XhColors.Text3)
    }
}

/** 一页的底色和铺满;RN 宿主在首帧前也要用当前外观的底色。 */
@Composable
fun XhPage(background: Color = XhColors.Page, content: @Composable () -> Unit) {
    // 旧 Compose 业务组件仍使用浅色令牌;宿主底色可以独立跟随外观。
    androidx.compose.material3.MaterialTheme(colorScheme = XhMaterialColors) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides XhColors.Text) {
            Box(Modifier.fillMaxSize().background(background)) { content() }
        }
    }
}

/** 业务页面里 Material 组件用的浅色配色,取自 [XhColors]。 */
internal val XhMaterialColors = androidx.compose.material3.lightColorScheme(
    primary = XhColors.Brand, onPrimary = XhColors.Inverse,
    primaryContainer = XhColors.AccentSoft, onPrimaryContainer = XhColors.BrandOnSoft,
    secondary = XhColors.BrandSoft, onSecondary = XhColors.Inverse,
    background = XhColors.Page, onBackground = XhColors.Text,
    surface = XhColors.Surface, onSurface = XhColors.Text,
    surfaceVariant = XhColors.Placeholder, onSurfaceVariant = XhColors.Text2,
    surfaceContainerHigh = XhColors.Surface, surfaceContainerHighest = XhColors.Surface, surfaceContainer = XhColors.Surface,
    outline = XhColors.Line, outlineVariant = XhColors.Line,
    error = XhColors.Danger, onError = XhColors.Inverse,
)
