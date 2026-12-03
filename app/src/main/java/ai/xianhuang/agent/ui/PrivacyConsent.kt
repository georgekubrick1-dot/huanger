package ai.xianhuang.agent.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.window.DialogProperties
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType

/**
 * 应用商店精简包首次运行的「用户协议与隐私政策」弹窗(小米上架要求「首次运行有隐私政策弹窗」)。
 * 同意之前 [MainActivity] 不画 App 界面;同意记在本机,以后不再弹;不同意就退出 App,下次打开再问。
 * 官网包不用这个弹窗(登录页的勾选框照旧)。
 */
object PrivacyConsent {
    private const val PREFS = "store_privacy_consent"
    private const val KEY = "agreed_v1"

    fun needed(context: Context): Boolean =
        ai.xianhuang.agent.BuildConfig.STORE &&
            !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun agree(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, true).apply()
    }
}

@Composable
fun PrivacyConsentDialog(onAgree: () -> Unit, onDecline: () -> Unit) {
    val links = TextLinkStyles(SpanStyle(color = HuangerTheme.colors.accent, textDecoration = TextDecoration.Underline))
    val body = buildAnnotatedString {
        append("欢迎使用闲晃！在你使用前，请仔细阅读")
        withLink(LinkAnnotation.Url(ai.xianhuang.agent.about.HuangerLinks.APP_TERMS, links)) { append("《用户协议》") }
        append("和")
        withLink(LinkAnnotation.Url(ai.xianhuang.agent.about.HuangerLinks.APP_PRIVACY, links)) { append("《隐私政策》") }
        append("。\n\n")
        append("1. 为了让你登录和与晃儿对话，我们会收集你的手机号（用于短信验证码登录）以及你发给晃儿的对话内容；回答由人工智能生成。\n")
        append("2. 本应用只申请联网权限，不读取通讯录、相册、位置等其他信息，不集成第三方 SDK。\n")
        append("3. 你可以在 App 内查看、删除对话与记忆，也可以注销账号。\n\n")
        append("点击「同意」即表示你已阅读并同意上述协议；点击「不同意」将退出 App。")
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        modifier = Modifier.testTag("privacy-consent"),
        title = { Text("用户协议与隐私政策") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(body, style = HuangerType.Body, color = HuangerTheme.colors.ink)
            }
        },
        confirmButton = {
            TextButton(onClick = onAgree, modifier = Modifier.testTag("privacy-agree")) { Text("同意") }
        },
        dismissButton = {
            TextButton(onClick = onDecline, modifier = Modifier.testTag("privacy-decline")) { Text("不同意") }
        },
    )
}
