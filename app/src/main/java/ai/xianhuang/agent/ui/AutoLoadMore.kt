package ai.xianhuang.agent.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.theme.HuangerTheme

/**
 * 列表底部的「加载更多」:滑到露出这一行就自己加载下一页,不用点。
 * 每一页游标([next])只自动要一次:正在加载时转圈;这一页没要到(加载结束游标没变,多半是断网)就退回「加载更多」按钮,点了再要。
 * 用在 verticalScroll 的 Column 里:露没露出来按它在窗口里的可见高度算(滚动容器会把看不见的部分裁掉)。
 */
@Composable
internal fun AutoLoadMore(next: String, loadingMore: Boolean, onMore: () -> Unit, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    var asked by remember(next) { mutableStateOf(false) }
    var sawLoading by remember(next) { mutableStateOf(false) }
    if (loadingMore) sawLoading = true
    LaunchedEffect(visible, next, loadingMore) {
        if (visible && !asked && !loadingMore) { asked = true; onMore() }
    }
    val failed = asked && sawLoading && !loadingMore
    Box(
        modifier.fillMaxWidth().heightIn(min = 40.dp).testTag("auto-load-more")
            .onGloballyPositioned { visible = it.boundsInWindow().height > 0f },
        contentAlignment = Alignment.Center,
    ) {
        if (failed) HuangerButton(stringResource(R.string.rb_plaza_more), onMore, kind = ButtonKind.Text, size = ButtonSize.Small)
        else CircularProgressIndicator(Modifier.size(18.dp), color = HuangerTheme.colors.ink3, strokeWidth = 2.dp)
    }
}
