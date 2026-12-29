package ai.xianhuang.agent.ui

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.chat.ConversationPdf
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.components.AlertDialog
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 导出对话能选的格式:PDF(对话正文排版后交给系统打印另存)、ZIP(整份记录,同运行记录页的「导出」)。 */
internal enum class ConversationExportFormat(val tag: String) { Pdf("conversation-export-pdf"), Zip("conversation-export-zip") }

/**
 * 侧栏 / 历史记录里长按一条对话 ›「导出」打开的对话框(移植自上游 Mika 58c031215 的对话页「⋯ › 导出」;
 * 闲晃对话页没有「⋯」菜单,对话级操作都在长按菜单里)。全程在本机,不上传,不开云端同步。
 */
@Composable
internal fun ConversationExportDialog(conversationId: String, title: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as HuangerApp
    val scope = rememberCoroutineScope()
    var format by remember(conversationId) { mutableStateOf(ConversationExportFormat.Pdf) }
    var busy by remember(conversationId) { mutableStateOf(false) }
    fun toast(text: String) { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
    val name = ConversationPdf.jobName(title, "xianhuang-conversation")
    val zipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // 写完再关对话框:先关的话这个回调收不到,写的协程也跟着取消
        busy = true
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { saveConversationZip(app, uri, conversationId) }
                    .fold({ tr(R.string.devreport_exported) }, { tr(R.string.devreport_export_failed, it.message) })
            }
            busy = false
            toast(text)
            onDismiss()
        }
    }

    fun printPdf() {
        val activity = context.findActivity() ?: return
        busy = true
        scope.launch {
            val html = runCatching {
                withContext(Dispatchers.IO) {
                    val body = app.conversations.shownBody(conversationId)
                    if (body.none { it.text.isNotBlank() }) null
                    else ConversationPdf.html(title, body, ConversationPdf.Labels(
                        user = tr(R.string.conversation_export_you), agent = tr(R.string.conversation_export_agent),
                        exportedAt = { tr(R.string.conversation_export_at, it) }), now = System.currentTimeMillis())
                }
            }
            busy = false
            html.fold(
                { h ->
                    if (h == null) toast(tr(R.string.conversation_export_empty))
                    else { ConversationPdf.print(activity, h, name); onDismiss() }
                },
                { toast(tr(R.string.devreport_export_failed, it.message ?: it.javaClass.simpleName)) },
            )
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        modifier = Modifier.testTag("conversation-export"),
        title = { Text(stringResource(R.string.conversation_export_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                FormatOption(ConversationExportFormat.Pdf, format, R.string.conversation_export_pdf, R.string.conversation_export_pdf_note) { format = it }
                FormatOption(ConversationExportFormat.Zip, format, R.string.conversation_export_zip, R.string.devreport_export_confirm_body) { format = it }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, modifier = Modifier.testTag("conversation-export-go"), onClick = {
                when (format) {
                    ConversationExportFormat.Pdf -> printPdf()
                    ConversationExportFormat.Zip -> zipLauncher.launch("$name.zip")
                }
            }) {
                Text(stringResource(if (format == ConversationExportFormat.Zip) R.string.devreport_export_pick else R.string.conversation_export_go))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun FormatOption(
    option: ConversationExportFormat, selected: ConversationExportFormat, label: Int, note: Int,
    onSelect: (ConversationExportFormat) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().selectable(option == selected, role = Role.RadioButton) { onSelect(option) }
            .testTag(option.tag).padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = option == selected, onClick = null, modifier = Modifier.padding(end = 10.dp, top = 2.dp))
        Column {
            Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(note), style = MaterialTheme.typography.bodySmall)
        }
    }
}
