package ai.xianhuang.agent.proactive

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.proactive.NoticeHints
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.task.TaskService
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.ListRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 「值得提醒」的入口:胶囊上的条数从这里取;点胶囊上的数字、或主动能力页那一行,就把那几条写成对话里 Huanger 的一条消息([openTalk])。
 * 不调模型、不触发通知自带的点击或回复;写进对话之后的事(用户回一句、任务开始)和别的对话一样。
 */
object NoticeHintList {
    /** 主动能力已下线:始终返回 0,不建 [ProactiveRuntime]。 */
    fun unseenCount(@Suppress("UNUSED_PARAMETER") context: Context): Flow<Int> = flowOf(0)

    /** 主动能力已下线:不打开提醒对话。 */
    suspend fun openTalk(@Suppress("UNUSED_PARAMETER") context: Context): String? = null
}

/**
 * 主动能力页上的那一行(胶囊显示不了提醒时的入口:开关不是「一直显示」、或人在 Huanger 里):「值得提醒 (N)」,
 * 下面两个数是看过的和没看就处理了的条数;点开是同一个提醒对话,在 Huanger 里打开。
 */
@Composable
internal fun NoticeHintEntry(state: NoticeHints.State) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    GroupCard {
        ListRow(
            null, stringResource(R.string.notice_hint_entry, state.unseen),
            stringResource(R.string.notice_hint_feedback, state.seenTotal, state.dismissedUnseenTotal),
            first = true,
            onClick = {
                scope.launch {
                    val id = NoticeHintList.openTalk(context) ?: return@launch
                    runCatching { context.startActivity(TaskService.openAppIntent(context, id)) }
                }
            },
        )
    }
}
