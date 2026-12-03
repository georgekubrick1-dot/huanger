package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.record.RunSummary
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.theme.HuangerIcons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 「设置 › 运行记录」的文案(纯函数,单测用)。 */
internal object RunRecordsCopy {
    const val EMPTY = "还没有运行记录。晃儿办过的事，每一步都会记在这里。"
    const val NO_GOAL = "（没有任务描述）"

    /** 一条记录的标题:任务描述的第一行,过长截断。 */
    fun title(s: RunSummary): String =
        s.goal.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.let { if (it.length > 40) it.take(40) + "…" else it } ?: NO_GOAL

    /** 副标题:开始时间(北京时间)。 */
    fun subtitle(s: RunSummary): String =
        SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }.format(Date(s.startedAtMs))
}

/**
 * 设置 › 运行记录(0.7.0.3):设置主页直接进,列出本机最近的运行记录(新的在前),点一条看「运行过程」;
 * 底部是详细 Trace 的存储上限。安全中心里的同名一行只是状态,不再是唯一入口。
 */
@Composable
internal fun RunRecordsScreen(onBack: () -> Unit, onOpenRun: (String) -> Unit) {
    val context = LocalContext.current
    val runs by produceState<List<RunSummary>?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { RunStore(context).list() }.getOrDefault(emptyList()) }
    }
    PageScaffold(stringResource(R.string.dev_run_log), onBack, Modifier.testTag("run-records")) {
        val list = runs
        if (list != null && list.isEmpty()) EmptyNote(RunRecordsCopy.EMPTY, Modifier.testTag("run-records-empty"))
        if (!list.isNullOrEmpty()) {
            GroupCard {
                list.forEachIndexed { i, s ->
                    ListRow(HuangerIcons.Doc, RunRecordsCopy.title(s), RunRecordsCopy.subtitle(s), first = i == 0, onClick = { onOpenRun(s.id) }) { RowChevron() }
                }
            }
        }
        GroupLabel(stringResource(R.string.trace_title))
        GroupCard { TraceSettingsRows() }
    }
}
