package ai.xianhuang.agent.ui

import android.content.ClipData
import ai.xianhuang.agent.ui.components.XhLinearProgress
import android.content.ClipboardManager
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.DevReports
import ai.xianhuang.agent.account.DeveloperArchiveUncompressedTooLarge
import ai.xianhuang.agent.account.DeveloperReportProgress
import ai.xianhuang.agent.account.DeveloperZipTooLarge
import ai.xianhuang.agent.account.RecordCloud
import ai.xianhuang.agent.account.RecordTooLargeLocal
import ai.xianhuang.agent.account.ReportAgain
import ai.xianhuang.agent.account.ReportRecordProblem
import ai.xianhuang.agent.account.ReportRequestException
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.record.ConversationArchive
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.ListRow
import kotlinx.coroutines.*

/** Scope and all transient state end on navigation, run or account changes. */
@Composable
internal fun ConversationExportRow(runId: String) {
    val app = LocalContext.current.applicationContext as HuangerApp
    val user by app.account.user.collectAsState()
    key(runId, user?.accountId) { ConversationExportContent(runId, user?.accountId) }
}

@Composable
private fun ConversationExportContent(runId: String, accountId: String?) {
    val context = LocalContext.current
    val app = context.applicationContext as HuangerApp
    val scope = rememberCoroutineScope()
    val cloud by app.recordCloud.enabledFlow.collectAsState()
    var result by remember { mutableStateOf<String?>(null) }
    var diagnostics by remember { mutableStateOf<String?>(null) }
    var exportResult by remember { mutableStateOf<String?>(null) }
    var retryReport by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<DeveloperReportProgress?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var developerConfirm by remember { mutableStateOf(false) }
    // 上报过、之后没有新进展时用户仍要再报:确认框改问「已上报过,要再报一次吗」,确认后作为新的一条(换新 clientKey)
    var forceAgain by remember { mutableStateOf(false) }
    var description by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var conversation by remember { mutableStateOf<String?>(null) }
    var reported by remember { mutableStateOf<String?>(null) }
    var again by remember { mutableStateOf(ReportAgain.Never) }
    // 任务进展(新一轮开始/结束)时重新比对进度指纹,「上报问题」行随之恢复可点
    val runs by app.taskState.runs.collectAsState()
    val liveStamp = runs.firstOrNull { it.conversationId == conversation }?.key
    fun toast(text: String) { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
    fun copy(id: String): Boolean = runCatching {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Conversation ID", id))
    }.isSuccess
    LaunchedEffect(runId, accountId, liveStamp, busy) {
        if (busy) return@LaunchedEffect
        val id = conversation ?: withContext(Dispatchers.IO) { ConversationArchive(app).conversationFor(runId) }
        conversation = id
        if (id != null && accountId != null) {
            val state = withContext(Dispatchers.IO) { app.recordCloud.reportAgain(accountId, id) }
            if (app.account.user.value?.accountId != accountId) return@LaunchedEffect
            reported = app.recordCloud.latestReport(accountId, id)?.conversation
            again = state
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            exportResult = withContext(Dispatchers.IO) {
                runCatching {
                    val archive = ConversationArchive(app)
                    val id = requireNotNull(archive.conversationFor(runId)) { "对话已不可用" }
                    val points = app.account.conversationPoints(id)
                    var exported = false
                    try {
                        checkNotNull(context.contentResolver.openOutputStream(uri)).buffered(ConversationArchive.STREAM_BUFFER_BYTES).use {
                            archive.save(id, it, points)
                        }
                        exported = true
                    } finally {
                        if (!exported) runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
                    }
                }.fold({ tr(R.string.devreport_exported) }, { tr(R.string.devreport_export_failed, it.message) })
            }
        }
    }
    GroupCard {
        ListRow(null, stringResource(R.string.devreport_export_title), stringResource(R.string.devreport_export_sub), first = true, onClick = { confirm = true })
        exportResult?.let { Text(it) }
        ListRow(null, stringResource(if (cloud) R.string.devreport_report_title else R.string.devreport_upload_title),
            stringResource(when {
                again == ReportAgain.NewProgress && reported != null -> R.string.devreport_again_sub
                cloud -> R.string.devreport_report_sub
                else -> R.string.devreport_upload_sub
            }),
            onClick = if (busy) null else ({
                // 运行中步数在涨时界面上的 again 可能是旧的:点时按当前进度重判一次,真没新进展才问「要再报一次吗」
                val id = conversation
                if (id == null || accountId == null || again != ReportAgain.Same) { forceAgain = false; developerConfirm = true }
                else scope.launch {
                    val now = withContext(Dispatchers.IO) { app.recordCloud.reportAgain(accountId, id) }
                    if (app.account.user.value?.accountId != accountId) return@launch
                    again = now; forceAgain = now == ReportAgain.Same; developerConfirm = true
                }
            }))
        DeveloperReportFeedback(progress, result, retryReport && !busy && again != ReportAgain.Same,
            onCancel = { job?.cancel() }, onRetry = { developerConfirm = true }, details = diagnostics)
        reported?.let { id ->
            ReportedProblemBlock(id) { toast(tr(if (copy(id)) R.string.devreport_copied else R.string.devreport_copy_failed)) }
        }
    }
    if (developerConfirm) AlertDialog(onDismissRequest = { developerConfirm = false; forceAgain = false },
        title = { Text(stringResource(when {
            forceAgain -> R.string.devreport_again_confirm_title
            cloud -> R.string.devreport_report_confirm_title
            else -> R.string.devreport_upload_confirm_title
        })) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            if (forceAgain) Text(stringResource(R.string.devreport_again_confirm_body), Modifier.padding(bottom = 8.dp))
            Text(stringResource(if (cloud) R.string.devreport_report_confirm_body else R.string.devreport_upload_confirm_body))
            OutlinedTextField(value = description, onValueChange = { description = it.take(DevReports.DESCRIPTION_MAX) },
                placeholder = { Text(stringResource(if (forceAgain) R.string.devreport_again_description_hint else R.string.devreport_description_hint)) },
                maxLines = 4, modifier = Modifier.testTag("devreport-description"))
        } },
        confirmButton = { TextButton(enabled = !busy, onClick = {
            if (busy) return@TextButton
            if (accountId == null) { toast(tr(R.string.devreport_login_required)); developerConfirm = false; return@TextButton }
            val forced = forceAgain
            developerConfirm = false; forceAgain = false; busy = true; result = null; diagnostics = null; retryReport = false
            progress = DeveloperReportProgress(DeveloperReportProgress.Stage.Preparing)
            val submittedDescription = description
            job = scope.launch {
                val reportJob = currentCoroutineContext().job
                try {
                    val id = conversation ?: withContext(Dispatchers.IO) { requireNotNull(ConversationArchive(app).conversationFor(runId)) }
                    conversation = id
                    // A persisted marker is accepted only after a matching server report confirmation;
                    // a confirmed report blocks a new one only while the conversation has no new progress.
                    if (!forced && withContext(Dispatchers.IO) { app.recordCloud.reportAgain(accountId, id) } == ReportAgain.Same) {
                        again = ReportAgain.Same; reported = app.recordCloud.latestReport(accountId, id)?.conversation
                        toast(tr(R.string.devreport_already)); return@launch
                    }
                    val r = app.recordCloud.reportDeveloper(id, submittedDescription, accountId, BuildConfig.VERSION_NAME,
                        onProgress = {
                            if (reportJob.isActive && app.account.user.value?.accountId == accountId) progress = it
                        }, again = forced)
                    ensureActive()
                    if (app.account.user.value?.accountId != accountId) return@launch
                    reported = r.conversation
                    again = ReportAgain.Same
                    result = tr(R.string.devreport_reported)
                    toast(tr(if (copy(r.conversation)) R.string.devreport_success_copied else R.string.devreport_success_copy_failed, r.conversation))
                } catch (e: CancellationException) {
                    if (app.account.user.value?.accountId == accountId) {
                        result = tr(R.string.devreport_cancelled)
                        retryReport = true
                    }
                    throw e
                }
                catch (e: Exception) {
                    ensureActive()
                    if (app.account.user.value?.accountId == accountId) {
                        val partial = conversation?.let { app.recordCloud.hasPartialReport(accountId, it) } == true
                        val message = developerReportError(e)
                        result = if (partial) tr(R.string.devreport_partial, message) else message
                        diagnostics = (e as? ReportRequestException)?.message
                        retryReport = e !is RecordTooLargeLocal && (e as? ReportRequestException)?.problem != ReportRecordProblem.Quota
                        toast(result!!)
                    }
                } finally { busy = false; progress = null; job = null }
            }
        }) { Text(stringResource(when {
            forceAgain -> R.string.devreport_again_ok
            cloud -> R.string.devreport_report_ok
            else -> R.string.devreport_upload_ok
        })) } },
        dismissButton = { TextButton(onClick = { developerConfirm = false; forceAgain = false }) { Text(stringResource(R.string.cancel)) } })
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(stringResource(R.string.devreport_export_confirm_title)) },
        text = { Text(stringResource(R.string.devreport_export_confirm_body)) },
        confirmButton = { TextButton(onClick = { confirm = false; launcher.launch("xianhuang-conversation-$runId.zip") }) { Text(stringResource(R.string.devreport_export_pick)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } })
}

/** Upload completion is not report confirmation; only the caller's server receipt shows success. */
@Composable
internal fun DeveloperReportFeedback(
    progress: DeveloperReportProgress?, result: String?, canRetry: Boolean,
    onCancel: () -> Unit, onRetry: () -> Unit, details: String? = null,
) {
    if (progress == null && result == null) return
    val context = LocalContext.current
    var showDetails by remember(details) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        progress?.let { p ->
            Text(stringResource(when (p.stage) {
                DeveloperReportProgress.Stage.Preparing -> R.string.devreport_preparing
                DeveloperReportProgress.Stage.Waiting -> R.string.devreport_waiting
                DeveloperReportProgress.Stage.Uploading -> R.string.devreport_uploading
                DeveloperReportProgress.Stage.Confirming -> R.string.devreport_confirming
            }))
            val bar = Modifier.fillMaxWidth().testTag("devreport-progress")
            if (p.stage == DeveloperReportProgress.Stage.Uploading && p.totalBytes > 0) {
                val sent = p.sentBytes.coerceIn(0, p.totalBytes)
                val fraction = sent.toDouble() / p.totalBytes
                val percent = if (sent == p.totalBytes) 100 else (fraction * 100).toInt().coerceIn(0, 99)
                XhLinearProgress({ fraction.toFloat() }, bar)
                Text(stringResource(R.string.devreport_upload_progress,
                    Formatter.formatShortFileSize(context, sent), Formatter.formatShortFileSize(context, p.totalBytes), percent),
                    Modifier.testTag("devreport-byte-count"), style = MaterialTheme.typography.bodySmall)
            } else XhLinearProgress(null, bar)
            Text(stringResource(R.string.devreport_leave_cancels), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.cancel)) }
        }
        result?.let { Text(it) }
        details?.let {
            TextButton(onClick = { showDetails = !showDetails }) {
                Text(stringResource(if (showDetails) R.string.devreport_hide_details else R.string.devreport_show_details))
            }
            if (showDetails) Text(it, Modifier.testTag("devreport-error-details"), style = MaterialTheme.typography.bodySmall)
        }
        if (progress == null && canRetry) {
            TextButton(onClick = onRetry, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.retry)) }
        }
    }
}

/** Response bodies stay out of user copy; only the account layer's finite error category is translated. */
internal fun developerReportError(error: Exception): String {
    when (error) {
        is DeveloperZipTooLarge -> return tr(R.string.devreport_error_zip_too_large, (RecordCloud.DEVELOPER_ZIP_MAX_BYTES / (1024L * 1024)).toInt())
        is DeveloperArchiveUncompressedTooLarge -> return tr(R.string.devreport_error_uncompressed_too_large, (ConversationArchive.MAX_BYTES / (1024L * 1024)).toInt())
        is RecordTooLargeLocal -> return tr(R.string.devreport_error_too_large)
    }
    val request = error as? ReportRequestException
    val text = when (request?.problem) {
        ReportRecordProblem.Consent -> R.string.devreport_error_consent
        ReportRecordProblem.Conversation -> R.string.devreport_error_conversation
        ReportRecordProblem.Archive -> R.string.devreport_error_archive
        ReportRecordProblem.TooLarge -> R.string.devreport_error_too_large
        ReportRecordProblem.Quota -> R.string.devreport_error_quota
        null -> when {
            request == null -> R.string.devreport_error_unknown
            request.status == 401 || request.status == 403 -> R.string.devreport_error_auth
            request.status == 413 -> R.string.devreport_error_too_large
            request.status == 429 -> R.string.devreport_error_busy
            request.status == null -> R.string.devreport_error_network
            request.status >= 500 -> R.string.devreport_error_service
            else -> R.string.devreport_error_unknown
        }
    }
    return tr(text)
}
