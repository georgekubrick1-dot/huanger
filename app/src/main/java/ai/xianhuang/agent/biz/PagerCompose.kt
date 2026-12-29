package ai.xianhuang.agent.biz

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.core.biz.BizDestination
import ai.xianhuang.agent.core.biz.Page
import ai.xianhuang.agent.core.biz.PageState
import ai.xianhuang.agent.core.biz.Pager
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter

/**
 * Compose 里的游标分页:[keys] 变了(换城市、排序、页签)就建新的 [Pager] 从第一页来。
 * 配 [PagerEffects] 首次自动加载、滑到底自动加载下一页;列表末尾放 [PagerFooter]。
 */
@Composable
fun <T> rememberPager(vararg keys: Any?, pageSize: Int = Pager.DEFAULT_LIMIT, load: suspend (cursor: String?, limit: Int) -> Page<T>): Pager<T> {
    val scope = rememberCoroutineScope()
    return remember(*keys) { Pager(scope, pageSize, load) }
}

/** 首次加载,并在列表离底不到 [prefetch] 项时加载下一页(LazyColumn)。 */
@Composable
fun <T> PagerEffects(pager: Pager<T>, list: LazyListState, prefetch: Int = PREFETCH) {
    val nearEnd = remember(list) { derivedStateOf {
        val info = list.layoutInfo
        info.totalItemsCount == 0 || (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 1 - prefetch
    } }
    Effects(pager) { nearEnd.value }
}

/** 同上,用于双列卡的 LazyVerticalGrid。 */
@Composable
fun <T> PagerEffects(pager: Pager<T>, grid: LazyGridState, prefetch: Int = PREFETCH) {
    val nearEnd = remember(grid) { derivedStateOf {
        val info = grid.layoutInfo
        info.totalItemsCount == 0 || (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 1 - prefetch
    } }
    Effects(pager) { nearEnd.value }
}

@Composable
private fun <T> Effects(pager: Pager<T>, nearEnd: () -> Boolean) {
    LaunchedEffect(pager) {
        snapshotFlow { nearEnd() }.distinctUntilChanged().filter { it }.collect { pager.loadMore() }
    }
    // 加载完一页仍不满一屏时接着加载
    LaunchedEffect(pager) {
        pager.state.collect { s -> if (s.canLoadMore && nearEnd()) pager.loadMore() }
    }
}

/** 列表末尾:加载中转圈 / 出错「加载失败，点击重试」/ 到底「没有更多了」。空列表不显示(页面自己画空状态)。 */
@Composable
fun <T> PagerFooter(state: PageState<T>, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
        when {
            state.loading && !state.refreshing -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            state.error != null -> TextButton(onClick = onRetry) { Text("加载失败，点击重试") }
            state.endReached && state.items.isNotEmpty() ->
                Text("没有更多了", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private const val PREFETCH = 6

/** 页面跳转里基础层负责的一种:团购等外部链接(优先美团 App,没有装时开网页)。 */
object BizNav {
    fun openExternal(context: Context, dest: BizDestination.External): Boolean {
        val tries = listOfNotNull(dest.appUrl, dest.webUrl)
        for (u in tries) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        return false
    }
}

