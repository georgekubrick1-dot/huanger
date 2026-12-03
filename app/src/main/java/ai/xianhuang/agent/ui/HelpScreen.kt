package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.about.HuangerLinks
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.xh.XhPage
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * 帮助与支持页的固定内容。纯逻辑,单测见 HelpCopyTest。
 * 不放客服电话(0.6.18.4):服务走企业微信交流群活码、应用内反馈、上报对话、邮件。
 */
object HelpCopy {
    const val EMAIL = "service@xianhuang.ai"
    fun emailUrl(subject: String): String = "mailto:$EMAIL?subject=" + java.net.URLEncoder.encode(subject, "UTF-8").replace("+", "%20")
    val FAQ_URL: String get() = HuangerLinks.README

    /** 页面从上到下的分组与行(测试和读屏顺序用)。 */
    enum class Row { Faq, Feedback, ReportConversation, Group, Email }
    val ORDER = listOf(Row.Faq, Row.Feedback, Row.ReportConversation, Row.Group, Row.Email)

    /** 企业微信「闲晃交流群」活码,随包打包(res/drawable-nodpi/help_wecom_group_qr.webp)。 */
    val GROUP_QR: Int get() = R.drawable.help_wecom_group_qr

    val TITLE: String get() = tr(R.string.help_title)
}

/**
 * 帮助与支持(0.6.18 重写,0.6.18.4 去掉电话):一段开场白,三组——自己先看(常见问题)、告诉我们(写反馈、上报出问题的对话)、
 * 联系我们(交流群活码、邮箱);
 * 底部固定一栏「复制诊断信息」(吸底,不随内容滚走),点了先预览再复制,同关于页的诊断面板。
 * 外部链接、拨号、写邮件都交给 [onOpenUrl](系统应用)。
 */
@Composable
fun HelpScreen(
    versionName: String,
    onOpenUrl: (String) -> Unit,
    onBack: () -> Unit,
    diagnostics: () -> String = { "" },
) {
    var feedback by rememberSaveable { mutableStateOf(false) }
    var diag by rememberSaveable { mutableStateOf(false) }
    var group by rememberSaveable { mutableStateOf(false) }
    var reportHint by rememberSaveable { mutableStateOf(false) }
    XhPage {
    val c = HuangerTheme.colors
    PageScaffold(
        HelpCopy.TITLE, onBack, Modifier.testTag("help-screen"),
        bottomBar = {
            Column(
                Modifier.fillMaxWidth().background(c.bg).padding(horizontal = 16.dp, vertical = 10.dp).testTag("help-diagnostics-bar"),
            ) {
                Text(tr(R.string.help_diag_hint), Modifier.padding(bottom = 8.dp), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = c.ink3)
                HuangerButton(tr(R.string.diagnostics_copy), { diag = true }, Modifier.fillMaxWidth().testTag("help-diagnostics"), size = ButtonSize.Large)
            }
        },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(bottom = 16.dp).background(c.accentSoft, RoundedCornerShape(16.dp)).padding(16.dp),
        ) {
            Text(tr(R.string.help_intro_title), style = ai.xianhuang.agent.ui.xh.XhType.Title14, color = c.ink)
            Text(tr(R.string.help_intro_body), Modifier.padding(top = 4.dp), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = c.ink2)
        }
        GroupLabel(tr(R.string.help_group_self))
        GroupCard {
            ListRow(HuangerIcons.Book, tr(R.string.help_faq), tr(R.string.help_faq_sub), first = true,
                onClick = { onOpenUrl(HelpCopy.FAQ_URL) }) { External() }
        }
        GroupLabel(tr(R.string.help_group_tell))
        GroupCard {
            ListRow(null, tr(R.string.feedback_title), tr(R.string.help_feedback_sub), first = true,
                leading = { LibIcon(XhIcon16.EditProfile) }, leadingWidth = 28.dp,
                onClick = { feedback = true }) { RowChevron() }
            ListRow(null, tr(R.string.help_report_conversation), tr(R.string.help_report_conversation_sub),
                leading = { LibIcon(XhIcon16.Message) }, leadingWidth = 28.dp,
                onClick = { reportHint = !reportHint })
        }
        GroupLabel(tr(R.string.help_group_contact))
        GroupCard {
            ListRow(HuangerIcons.Chats, tr(R.string.help_group_join), tr(R.string.help_group_join_sub), first = true,
                onClick = { group = true }) { RowChevron() }
            ListRow(HuangerIcons.Copy, tr(R.string.help_email), HelpCopy.EMAIL,
                onClick = { onOpenUrl(HelpCopy.emailUrl(tr(R.string.help_email_subject, versionName))) }) { External() }
        }
        Text(tr(R.string.help_hours), Modifier.padding(horizontal = 4.dp), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = c.ink3)
    }
    if (feedback) HuangerFeedbackDialog(versionName, onDismiss = { feedback = false })
    if (diag) DiagnosticsSheet(diagnostics, onDismiss = { diag = false })
    if (group) GroupQrSheet(onDismiss = { group = false })
    }
}

/** 交流群活码:整张图显示,可存到相册(微信里从相册识别)。 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun GroupQrSheet(onDismiss: () -> Unit) {
    val c = HuangerTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    ai.xianhuang.agent.ui.components.ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 16.dp).testTag("help-group-sheet"),
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
            Text(tr(R.string.help_group_join), style = ai.xianhuang.agent.ui.xh.XhType.Title14, color = c.ink)
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(HelpCopy.GROUP_QR), tr(R.string.help_group_join),
                Modifier.padding(top = 12.dp).fillMaxWidth(0.82f).aspectRatio(656f / 1024f).testTag("help-group-qr"),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit)
            Text(tr(R.string.help_group_qr_note), Modifier.padding(top = 8.dp), style = ai.xianhuang.agent.ui.xh.XhType.Body12, color = c.ink3)
            HuangerButton(tr(R.string.help_group_qr_save), {
                val ok = runCatching { saveGroupQr(context) }.getOrDefault(false)
                android.widget.Toast.makeText(context, tr(if (ok) R.string.help_group_qr_saved else R.string.help_group_qr_save_failed),
                    android.widget.Toast.LENGTH_SHORT).show()
            }, Modifier.padding(top = 12.dp).fillMaxWidth().testTag("help-group-save"), size = ButtonSize.Large)
        }
    }
}

/** 存进 Pictures/闲晃(MediaStore,Android 10+ 不要存储权限)。 */
private fun saveGroupQr(context: android.content.Context): Boolean {
    val bytes = context.resources.openRawResource(HelpCopy.GROUP_QR).use { it.readBytes() }
    val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
    val values = android.content.ContentValues().apply {
        put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "xianhuang-group-${System.currentTimeMillis()}.png")
        put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/闲晃")
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    return resolver.openOutputStream(uri)?.use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } ?: false
}

/** 图标库 16 系图标放进 MenuRow 的 28 图标位,和同组旧图标一样画 22。 */
@Composable
private fun LibIcon(icon: XhIcon16) {
    androidx.compose.foundation.layout.Box(Modifier.size(28.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
        XhIcon16Image(icon, size = 22.dp)
    }
}

@Composable
private fun External() {
    Icon(HuangerIcons.External, null, Modifier.size(15.dp), tint = HuangerTheme.colors.ink3)
}
