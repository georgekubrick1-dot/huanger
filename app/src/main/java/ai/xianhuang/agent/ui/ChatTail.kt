package ai.xianhuang.agent.ui

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState

/**
 * 对话流离最新消息有多远:视口底边到最后一项底边(含列表底部留白)的像素。
 * 最后一项不在可见范围里时算不出,返回 null,当作「超过 1 屏」;列表是空的算 0。
 * [lastIndex]/[lastBottom] 是可见项里最后那一项的序号和底边(相对内容起点,和 LazyList 的 offset 同一套坐标)。
 */
internal fun tailDistancePx(totalItems: Int, lastIndex: Int?, lastBottom: Int, viewportEnd: Int, afterPadding: Int): Int? {
    if (totalItems <= 0) return 0
    if (lastIndex == null || lastIndex != totalItems - 1) return null
    return (lastBottom + afterPadding - viewportEnd).coerceAtLeast(0)
}

/**
 * 跟随最新消息的开关怎么变:列表到了底(不能再往下滚)就进入跟随,不管是手拉的、甩的还是点「回到底部」滚的;
 * 用户自己拖动/甩动时离开了底部就退出跟随,看历史时不被拉回去;程序在滚、内容在长时保持原样。
 */
internal fun nextFollowing(following: Boolean, userScrolling: Boolean, atBottom: Boolean): Boolean = when {
    atBottom -> true
    userScrolling -> false
    else -> following
}

/** 离最新消息不超过 1 屏(视口高度)时,来了新内容就滚到底并接着跟随;算不出距离或超过 1 屏不动。 */
internal fun shouldAutoFollow(distancePx: Int?, viewportPx: Int): Boolean =
    distancePx != null && distancePx <= viewportPx.coerceAtLeast(0)

/**
 * 最后一项不在可见范围时,把看不见的那几项按量过的高度补上([sizeOf] 给出某项上次显示时的高度,没量过为 null):
 * 用户是从最新消息往上翻的,中间那些项都显示过,高度都有。有一项没量过就算不出,返回 null(当作超过 1 屏)。
 */
internal fun tailDistanceKnownPx(
    totalItems: Int, lastIndex: Int?, lastBottom: Int, viewportEnd: Int, afterPadding: Int, sizeOf: (Int) -> Int?,
): Int? {
    tailDistancePx(totalItems, lastIndex, lastBottom, viewportEnd, afterPadding)?.let { return it }
    if (lastIndex == null) return null
    var hidden = 0
    for (i in lastIndex + 1 until totalItems) hidden += sizeOf(i) ?: return null
    return (lastBottom + hidden + afterPadding - viewportEnd).coerceAtLeast(0)
}

/** 对话流里各项上次显示时的高度(按序号);对话只往后追加,条数变少时丢掉越界的。 */
internal class ItemSizes {
    private val sizes = HashMap<Int, Int>()
    private var total = 0

    fun record(layout: androidx.compose.foundation.lazy.LazyListLayoutInfo) {
        if (layout.totalItemsCount < total) sizes.keys.removeAll { it >= layout.totalItemsCount }
        total = layout.totalItemsCount
        layout.visibleItemsInfo.forEach { sizes[it.index] = it.size }
    }

    fun clear() { sizes.clear(); total = 0 }

    operator fun get(index: Int): Int? = sizes[index]
}

/** 按当前布局和量过的高度算离最新消息的距离,见 [tailDistanceKnownPx]。 */
internal fun LazyListState.tailDistance(sizes: ItemSizes? = null): Int? {
    val layout = layoutInfo
    sizes?.record(layout)
    val last = layout.visibleItemsInfo.lastOrNull()
    return tailDistanceKnownPx(
        layout.totalItemsCount, last?.index, last?.let { it.offset + it.size } ?: 0, layout.viewportEndOffset, layout.afterContentPadding,
    ) { sizes?.get(it) }
}

/** 视口里真正放内容的那段高度(去掉顶栏、输入栏的留白)。 */
internal fun LazyListState.viewportContentPx(): Int {
    val layout = layoutInfo
    return layout.viewportEndOffset - layout.viewportStartOffset - layout.beforeContentPadding - layout.afterContentPadding
}

/** 离最新消息在 1 屏以内。 */
internal fun LazyListState.withinScreenOfTail(sizes: ItemSizes? = null): Boolean = shouldAutoFollow(tailDistance(sizes), viewportContentPx())

/**
 * 对话流内容不满一屏时贴哪一边(0.6.16.2 新对话首条消息):对话页贴底,第一条消息出现在输入栏上面、随内容变多往上顶,
 * 不停在顶部被展开着的「运行过程」(盖在对话流上的浮层)挡住;满一屏后和原来一样由 [scrollToTail] 跟到底。
 * 首页空态([homeComposer],问候和示例)照旧从上往下排。
 */
internal fun chatBottomAligned(homeComposer: Boolean): Boolean = !homeComposer

/** 滚到最新消息的最底下(最后一条很长时也到它的末尾);[animate] 为 false 时直接到位。 */
internal suspend fun LazyListState.scrollToTail(animate: Boolean) {
    val count = layoutInfo.totalItemsCount
    if (count <= 0) return
    if (animate) animateScrollToItem(count - 1) else scrollToItem(count - 1)
    val rest = tailDistance() ?: return
    if (rest > 0) { if (animate) animateScrollBy(rest.toFloat()) else scrollBy(rest.toFloat()) }
}
