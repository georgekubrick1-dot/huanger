package ai.xianhuang.agent.core.biz

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** 游标分页的一页:`{items, nextCursor}`;没有下一页时 [nextCursor] 为 null。 */
@Serializable
data class Page<T>(val items: List<T> = emptyList(), val nextCursor: String? = null)

/** 分页列表此刻的样子(界面直接按它画)。 */
data class PageState<T>(
    val items: List<T> = emptyList(),
    /** 正在加载首页或下一页。 */
    val loading: Boolean = false,
    /** 下拉刷新中(列表照旧显示,成功后整体替换)。 */
    val refreshing: Boolean = false,
    /** 加载过、且服务端说没有下一页了。 */
    val endReached: Boolean = false,
    /** 最近一次失败;[Pager.retry]、[Pager.refresh] 时清掉。 */
    val error: BizApiError? = null,
) {
    /** 首屏还没出来(第一页在加载)。 */
    val initialLoading: Boolean get() = loading && items.isEmpty()
    /** 加载完了、一条都没有。 */
    val empty: Boolean get() = endReached && items.isEmpty() && error == null
    /** 列表到底时该不该自动加载下一页。 */
    val canLoadMore: Boolean get() = !loading && !refreshing && !endReached && error == null
}

/**
 * 游标分页状态机:到底时 [loadMore] 加载下一页,加载中 / 到底 / 出错时再调不会重复发;出错后 [retry] 重试那一页;
 * [refresh] 从第一页重来(列表先留着,成功后替换;正在进行的加载作废)。同一时刻至多一个请求。
 * [load] 收到 (cursor, limit):cursor 为 null 是第一页。
 */
class Pager<T>(
    private val scope: CoroutineScope,
    private val pageSize: Int = DEFAULT_LIMIT,
    private val load: suspend (cursor: String?, limit: Int) -> Page<T>,
) {
    private val _state = MutableStateFlow(PageState<T>())
    val state: StateFlow<PageState<T>> = _state.asStateFlow()
    private var cursor: String? = null
    private var job: Job? = null
    /** 每次 [refresh] 加一;旧的请求回来时对不上就丢掉。 */
    private var generation = 0

    @Synchronized
    fun loadMore() {
        if (!_state.value.canLoadMore || job?.isActive == true) return
        fetch(cursor, replace = false)
    }

    @Synchronized
    fun retry() {
        if (_state.value.error == null || job?.isActive == true) return
        _state.update { it.copy(error = null) }
        fetch(cursor, replace = false)
    }

    @Synchronized
    fun refresh() {
        job?.cancel()
        generation++
        _state.update { it.copy(refreshing = it.items.isNotEmpty(), loading = it.items.isEmpty(), error = null) }
        fetch(null, replace = true)
    }

    /** 本地改一条(取消关注、取消收藏之后),不重新请求。 */
    fun update(transform: (List<T>) -> List<T>) = _state.update { it.copy(items = transform(it.items)) }

    private fun fetch(from: String?, replace: Boolean) {
        val gen = generation
        if (!replace) _state.update { it.copy(loading = true) }
        job = scope.launch {
            try {
                val page = load(from, pageSize)
                synchronized(this@Pager) {
                    if (gen != generation) return@launch
                    cursor = page.nextCursor
                    _state.update { s ->
                        s.copy(
                            items = if (replace) page.items else s.items + page.items,
                            loading = false, refreshing = false,
                            // 空页但带着游标的(服务端过滤后这一页没剩下)也算到底,免得一直空转
                            endReached = page.nextCursor == null || page.items.isEmpty(),
                            error = null,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                synchronized(this@Pager) {
                    if (gen != generation) return@launch
                    val err = e as? BizApiError ?: BizApiError(0, BizApiError.NETWORK, e.message ?: "加载失败", cause = e)
                    _state.update { it.copy(loading = false, refreshing = false, error = err) }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_LIMIT = 20
    }
}
