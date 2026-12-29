package ai.xianhuang.agent.ui

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.about.HuangerLinks
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 路书授权升到 lushu-v5(0.7.3.9,路书不设步数门槛,短的也自动发到广场)后的重新同意弹窗:回到前台、换账号、自动分享开关变了时
 * 看一眼该不该问([ai.xianhuang.agent.lushu.LushuReconsent.shouldAsk]),每个账号这一轮只问一次。点外面不算回答,要点「同意」或「暂不」。
 *
 * 正文口语、只说要点(沿用 0.7.3.8 的写法):一步办成的也算路书、开着自动发布都会发到路书广场、输入的内容用 ___ 代替、
 * 去个人信息、不带截图和其他聊天、分享的路书经我们验证后才用来让晃儿更会用各个 App、去哪关、点「暂不」会怎样;
 * 细节在末尾「了解更多」打开的隐私政策第六部分([HuangerLinks.LUSHU_RULES])。
 */
@Composable
internal fun LushuReconsentPrompt(app: HuangerApp) {
    val reconsent = remember(app) { runCatching { app.lushuUi.reconsent }.getOrNull() } ?: return
    val visible by app.foreground.visible.collectAsState()
    val user by app.account.user.collectAsState()
    val auto by app.lushuUi.prefs.autoShare.flow.collectAsState()
    var ask by remember { mutableStateOf(false) }
    LaunchedEffect(visible, user?.accountId, auto) {
        if (!visible) return@LaunchedEffect
        // 开关随页面规则在启动后才拉到:稍等再看,别和启动时的其他弹窗挤在一起
        delay(CHECK_DELAY_MS)
        ask = withContext(Dispatchers.IO) { runCatching { reconsent.shouldAsk() }.getOrDefault(false) }
    }
    if (!ask) return
    val context = LocalContext.current
    val links = TextLinkStyles(SpanStyle(color = HuangerTheme.colors.accent, textDecoration = TextDecoration.Underline))
    val body = reconsentBody(stringResource(R.string.rb_reconsent_text), stringResource(R.string.rb_reconsent_more), links) {
        openInBrowser(context, HuangerLinks.LUSHU_RULES)
    }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.rb_reconsent_title)) },
        text = { Text(body, Modifier.verticalScroll(rememberScrollState()).testTag("rb-reconsent-text")) },
        confirmButton = {
            TextButton({ ask = false; runCatching { reconsent.accept() } }, Modifier.testTag("rb-reconsent-agree")) {
                Text(stringResource(R.string.rb_reconsent_agree))
            }
        },
        dismissButton = {
            TextButton({ ask = false; runCatching { reconsent.later() } }, Modifier.testTag("rb-reconsent-later")) {
                Text(stringResource(R.string.rb_reconsent_later))
            }
        },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    )
}

private const val CHECK_DELAY_MS = 3_000L

/** 正文后面接一个「了解更多」链接(点了打开隐私政策里路书那一部分)。 */
internal fun reconsentBody(text: String, more: String, links: TextLinkStyles?, onMore: () -> Unit): AnnotatedString =
    buildAnnotatedString {
        append(text)
        append(' ')
        withLink(LinkAnnotation.Clickable(RECONSENT_MORE_TAG, links) { onMore() }) { append(more) }
    }

internal const val RECONSENT_MORE_TAG = "rb-reconsent-more"
