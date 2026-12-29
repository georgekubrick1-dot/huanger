package ai.xianhuang.agent.ui.components

import ai.xianhuang.agent.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerSpace

/**
 * 子页面的骨架:页面底 + 带返回的顶栏 + 一列可滚动的内容(左右留 [HuangerSpace.Page],避开导航栏)。
 * 内容里直接放 [GroupLabel] / [GroupCard] / [FooterNote]。
 */
@Composable
fun PageScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** 页面的滚动位置;要在页面之间记住时由调用方给(主动能力的认识页)。 */
    scrollState: ScrollState = rememberAnchoredScrollState(),
    /** 固定在页面底部、不随内容滚走的一栏(吸底按钮);给了时内容区底部不再单独避导航栏,由这一栏避。 */
    bottomBar: (@Composable () -> Unit)? = null,
    /** 顶栏右侧的按钮(如「连接应用」的「+」);为 null 时右侧留空。 */
    actions: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    PageBackground(modifier) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title, HuangerIcons.Back, onBack, stringResource(R.string.back), right = actions)
            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(scrollState)
                    .then(if (bottomBar == null) Modifier.windowInsetsPadding(WindowInsets.navigationBars) else Modifier)
                    .padding(horizontal = HuangerSpace.Page),
            ) {
                Spacer(Modifier.height(HuangerSpace.S4))
                content()
                Spacer(Modifier.height(HuangerSpace.S24))
            }
            if (bottomBar != null) Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)) { bottomBar() }
        }
    }
}
