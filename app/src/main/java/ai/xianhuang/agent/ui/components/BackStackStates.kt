package ai.xianhuang.agent.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 一摞页面(栈底在前,当前页在最后,每层一个不重复的 key)的界面状态:滚动位置、页签、子页选择等
 * (`rememberSaveable`、`rememberScrollState`、`rememberLazyListState` 存下的东西)挂在这一层上。
 * 往里进一页时下面那层的状态留着,返回时原样恢复(列表回到进去时的位置,不回顶部);
 * 退出去的那层状态丢掉,下次再进去从顶上开始。
 *
 * App 的页面栈([ai.xianhuang.agent.ui.NavStack])和页面里自己的子页(设置、记忆、模型……)都用它。
 */
@Composable
fun BackStackStates(keys: List<String>, content: @Composable (current: String) -> Unit) {
    require(keys.isNotEmpty())
    val holder = rememberSaveableStateHolder()
    val current = keys.last()
    holder.SaveableStateProvider(current) { content(current) }
    // 上一次组合时的栈;不需要跨进程存:退出去的层在当时就已经清掉了
    val previous = remember { mutableListOf<String>() }
    LaunchedEffect(keys) {
        BackStackKeys.dropped(previous, keys).forEach(holder::removeState)
        previous.clear()
        previous.addAll(keys)
    }
}

/**
 * 页面里只有「主页 + 进一层子页」时的简写:主页 [home] 的状态在进子页 [current] 时留着,返回时原样恢复。
 * 页面里只需把原来的 `when (page) { … }` 包一层。
 */
@Composable
fun <T : Enum<T>> SubPageStates(home: T, current: T, content: @Composable () -> Unit) =
    BackStackStates(BackStackKeys.subPage(home.name, current.name)) { _ -> content() }

/** [BackStackStates] 里的纯逻辑,便于单测。 */
object BackStackKeys {
    /** 主页 [home] 上压着子页 [current](两者相同即在主页上)时的栈。 */
    fun subPage(home: String, current: String): List<String> = if (current == home) listOf(home) else listOf(home, current)

    /** 栈从 [before] 变成 [after] 时,哪些层退出去了(状态要丢掉)。 */
    fun dropped(before: List<String>, after: List<String>): Set<String> = before.toSet() - after.toSet()

    /** 页面栈每一层的 key:同一个页面在栈里不同深度出现时各记各的;[shared] 里的页面不论在哪一层都共用一份。 */
    fun <T> of(stack: List<T>, name: (T) -> String, shared: (T) -> Boolean = { false }): List<String> =
        stack.mapIndexed { i, r -> if (shared(r)) name(r) else "$i:${name(r)}" }

    /**
     * 恢复中的页面内容此刻能滚到 [maxValue]:存下的位置 [anchor] 够得着就该滚过去(返回 true);
     * 内容还在加载、不够高时先等着。
     */
    fun reachable(anchor: Int, maxValue: Int): Boolean = anchor in 1..maxValue
}

/**
 * 页面整列滚动的位置,返回时回到进去时的那一处。和 [rememberScrollState] 一样跟着 `rememberSaveable` 存;
 * 不同的是页面回来时内容常常要重新取(账号与会员的设备、邀请……),头一帧不够高会把位置截短。
 * 这里另记一份「锚点」:内容长到够得着时再滚回去;用户先动手滚了就不再管。
 */
@Composable
fun rememberAnchoredScrollState(): ScrollState {
    val state = rememberScrollState()
    var anchor by rememberSaveable { mutableIntStateOf(0) }
    // 每次进入组合(第一次打开、或从下一页返回)都试一次;锚点在试完之前不跟着被截短的位置走
    LaunchedEffect(state) {
        if (anchor > 0 && state.value != anchor) {
            // 最多等几秒内容加载;等到了滚回锚点,等不到就算了
            withTimeoutOrNull(RESTORE_WAIT_MS) {
                snapshotFlow { state.maxValue to state.isScrollInProgress }
                    .first { (max, touching) -> touching || BackStackKeys.reachable(anchor, max) }
            }
            if (!state.isScrollInProgress && BackStackKeys.reachable(anchor, state.maxValue) && state.value != anchor) state.scrollTo(anchor)
        }
        snapshotFlow { state.value }.collect { anchor = it }
    }
    return state
}

private const val RESTORE_WAIT_MS = 3_000L
