package ai.xianhuang.agent.ui.biz

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** 一个分页列表此刻的样子。 */
data class PageState<T>(
    val items: List<T> = emptyList(),
    /** 正在取首页或下一页。 */
    val loading: Boolean = false,
    /** 下拉刷新中。 */
    val refreshing: Boolean = false,
    /** 后端说没有下一页了(`nextCursor == null`)。 */
    val endReached: Boolean = false,
    /** 最近一次失败;[Pager.retry] 清掉。 */
    val error: BizError? = null,
    /** 首页带回来的总数和说明(团购);别的列表为 null。 */
    val total: Int? = null,
    val note: String? = null,
) {
    /** 首屏:还一条没有就在取。 */
    val initialLoading: Boolean get() = loading && items.isEmpty()
    /** 取完了且一条没有。 */
    val empty: Boolean get() = endReached && items.isEmpty() && error == null
    /** 首屏就失败了:整页显示出错和重试。 */
    val initialError: Boolean get() = error != null && items.isEmpty()
}

/**
 * 游标分页:滑到底调 [loadMore],出错调 [retry],下拉调 [refresh]。加载中、到底、出错时 [loadMore] 不再重复发。
 * 和 F-CONTRACT 里 F1a 的 `Pager` 同一套用法;接口客户端合入后两者可以合成一个(见 `BizWiring.kt`)。
 */
class Pager<T>(
    private val scope: CoroutineScope,
    private val pageSize: Int = 20,
    /** 给了就按它去重:翻页时排序变动会让下一页带回已显示的条目,LazyColumn 同 key 会崩。 */
    private val keyOf: ((T) -> Any)? = null,
    private val load: suspend (cursor: String?, limit: Int) -> Page<T>,
) {
    private val _state = MutableStateFlow(PageState<T>())
    val state: StateFlow<PageState<T>> = _state.asStateFlow()
    private var cursor: String? = null
    private var job: Job? = null

    fun loadMore() {
        val s = _state.value
        if (s.loading || s.endReached || s.error != null || s.refreshing) return
        fetch(replace = false)
    }

    fun retry() {
        if (_state.value.loading) return
        _state.update { it.copy(error = null) }
        fetch(replace = false)
    }

    fun refresh() {
        job?.cancel()
        _state.update { it.copy(refreshing = true, loading = false, error = null) }
        cursor = null
        fetch(replace = true)
    }

    /** 本地改一条(关注、收藏后不用整页重取)。 */
    fun update(transform: (T) -> T) = _state.update { s -> s.copy(items = s.items.map(transform)) }

    /** 本地拿掉几条(取消收藏后)。 */
    fun remove(predicate: (T) -> Boolean) = _state.update { s -> s.copy(items = s.items.filterNot(predicate)) }

    private fun fetch(replace: Boolean) {
        val from = if (replace) null else cursor
        _state.update { it.copy(loading = !replace, error = null) }
        job = scope.launch {
            try {
                val page = load(from, pageSize)
                cursor = page.nextCursor
                _state.update { s ->
                    PageState(
                        items = (if (replace) page.items else s.items + page.items)
                            .let { all -> keyOf?.let { all.distinctBy(it) } ?: all },
                        endReached = page.nextCursor == null,
                        total = page.total ?: s.total.takeUnless { replace },
                        note = page.note ?: s.note.takeUnless { replace },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, refreshing = false, error = e.asBizError()) }
            }
        }
    }
}

/** 一次性取一份数据(详情页、不分页的列表)。 */
sealed interface Loadable<out T> {
    data object Loading : Loadable<Nothing>
    data class Ready<T>(val value: T) : Loadable<T>
    data class Failed(val error: BizError) : Loadable<Nothing>
}

/** 别的异常也当成接口错误显示,网络类的统一成「网络不通」。 */
fun Throwable.asBizError(): BizError = when (this) {
    is BizError -> this
    is java.io.IOException -> BizError(0, "NETWORK", "网络不通，请稍后再试")
    else -> BizError(0, "UNKNOWN", message?.takeIf(String::isNotBlank) ?: "出了点问题，请稍后再试")
}
