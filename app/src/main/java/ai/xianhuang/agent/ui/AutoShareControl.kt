package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.lushu.AutoShareChange
import ai.xianhuang.agent.lushu.AutoShareSetting
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.widget.Toast
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import kotlinx.coroutines.launch

/**
 * 「路书自动分享」开关在界面上的统一做法(设置 › 路书分享、我的路书、结果卡片下):
 * 开启先弹确认;关闭直接报服务端,服务端回 409 enrollment_active 时警告本届大赛报名和积分作废、本届不能再报名,确认后带 confirmVoid 重发。
 * 开启确认框的说明就是授权文字(0.7.3.8 起 lushu-v4;0.7.3.9 起 lushu-v5:一步办成的也算路书、都自动发到广场、去个人信息、
 * 不带截图和聊天、分享的路书经我们验证后才用来改进晃儿),末尾「了解更多」开隐私政策第六部分;
 * 点「开启」即记当前版本、不再弹重新同意窗(`LushuReconsent.enabledAutoShare`)。
 * 三个入口都走这里,说明和授权一致。
 */
class AutoShareControl internal constructor(val on: Boolean, val busy: Boolean, private val request: (Boolean) -> Unit) {
    /** 用户要开([want] = true,先确认)或关。 */
    fun toggle(want: Boolean) = request(want)
}

@Composable
fun rememberAutoShareControl(setting: AutoShareSetting): AutoShareControl {
    val context = LocalContext.current
    val app = context.applicationContext as? ai.xianhuang.agent.HuangerApp
    val on by setting.flow.collectAsState()
    var busy by remember(setting) { mutableStateOf(false) }
    var confirmOn by remember(setting) { mutableStateOf(false) }
    var confirmVoid by remember(setting) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun send(want: Boolean, void: Boolean) {
        busy = true
        scope.launch {
            when (val r = setting.change(want, void)) {
                AutoShareChange.Done -> Unit
                AutoShareChange.NeedsVoidConfirm -> confirmVoid = true
                is AutoShareChange.Failed -> Toast.makeText(context, context.getString(R.string.rb_auto_share_failed), Toast.LENGTH_SHORT).show()
            }
            busy = false
        }
    }
    if (confirmOn) AlertDialog(
        onDismissRequest = { confirmOn = false },
        title = { Text(stringResource(R.string.rb_auto_share_confirm_title)) },
        text = {
            val links = TextLinkStyles(SpanStyle(color = HuangerTheme.colors.accent, textDecoration = TextDecoration.Underline))
            val body = reconsentBody(stringResource(R.string.rb_auto_share_confirm_text), stringResource(R.string.rb_reconsent_more), links) {
                openInBrowser(context, ai.xianhuang.agent.about.HuangerLinks.LUSHU_RULES)
            }
            Text(body, Modifier.verticalScroll(rememberScrollState()).testTag("rb-auto-share-confirm-text"))
        },
        // 点「开启」:确认框里的说明就是当前版本(lushu-v5)的授权,请求发出之前记下(总开关关着时不记、也不替他打开)
        confirmButton = { TextButton({ confirmOn = false; app?.let { runCatching { it.lushuUi.reconsent.enabledAutoShare() } }; send(true, false) },
            Modifier.testTag("rb-auto-share-confirm")) { Text(stringResource(R.string.rb_auto_share_enable)) } },
        dismissButton = { TextButton({ confirmOn = false }) { Text(stringResource(R.string.cancel)) } },
    )
    if (confirmVoid) AlertDialog(
        onDismissRequest = { confirmVoid = false },
        title = { Text(stringResource(R.string.rb_auto_share_void_title)) },
        text = { Text(stringResource(R.string.rb_auto_share_void_text)) },
        confirmButton = { TextButton({ confirmVoid = false; send(false, true) }, Modifier.testTag("rb-auto-share-void")) {
            Text(stringResource(R.string.rb_auto_share_void_confirm), color = HuangerTheme.colors.bad) } },
        dismissButton = { TextButton({ confirmVoid = false }) { Text(stringResource(R.string.cancel)) } },
    )
    return AutoShareControl(on, busy) { want -> if (busy) Unit else if (want) confirmOn = true else send(false, false) }
}
