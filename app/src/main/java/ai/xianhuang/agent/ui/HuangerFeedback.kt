package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import androidx.compose.runtime.collectAsState
import ai.xianhuang.agent.account.ReportRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** 写反馈:内容连同机型、系统、版本发到闲晃服务器。 */
@Composable
fun HuangerFeedbackDialog(versionName: String, onDismiss: () -> Unit) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as ai.xianhuang.agent.HuangerApp
    val user by app.account.user.collectAsState()
    androidx.compose.runtime.key(user?.accountId) { FeedbackContent(versionName, user?.accountId, onDismiss) }
}

@Composable
private fun FeedbackContent(versionName: String, owner: String?, onDismiss: () -> Unit) {
    val c = HuangerTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var state by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val dismiss = { job?.cancel(); onDismiss() }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(tr(R.string.feedback_title)) },
        text = {
            Column {
                Box(Modifier.fillMaxWidth().heightIn(min = 120.dp).background(c.fill, RoundedCornerShape(14.dp)).padding(12.dp)) {
                    if (text.isEmpty()) Text(tr(R.string.feedback_hint), color = c.ink3, fontSize = 15.sp)
                    BasicTextField(text, { text = it.take(2000) }, Modifier.fillMaxWidth(),
                        textStyle = TextStyle(fontSize = 15.sp, color = c.ink), cursorBrush = SolidColor(c.accent))
                }
                state?.let { Text(it, Modifier.padding(top = 8.dp), fontSize = 13.sp, color = c.ink2) }
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank() && !busy, onClick = {
                if (busy) return@TextButton
                busy = true; state = null
                val content = text
                job = scope.launch {
                    try {
                        send(context, content, versionName, owner)
                        ensureActive()
                        if (HuangerAccount.get(context).user.value?.accountId != owner) return@launch
                        android.widget.Toast.makeText(context, tr(R.string.feedback_received), android.widget.Toast.LENGTH_LONG).show()
                        onDismiss()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        ensureActive()
                        if (HuangerAccount.get(context).user.value?.accountId != owner) return@launch
                        state = tr(R.string.feedback_failed, e.message)
                        android.widget.Toast.makeText(context, state, android.widget.Toast.LENGTH_LONG).show()
                    } finally { busy = false }
                }
            }) { Text(tr(if (busy) R.string.devreport_sending else R.string.feedback_send)) }
        },
        dismissButton = { TextButton(dismiss) { Text(tr(R.string.cancel)) } },
    )
}

private suspend fun send(context: android.content.Context, content: String, versionName: String, owner: String?) = withContext(Dispatchers.IO) {
    val account = HuangerAccount.get(context)
    val token = account.submissionToken(owner)
    check(account.user.value?.accountId == owner) { "账号已切换" }
    val body = buildJsonObject {
        put("content", content.trim())
        putJsonObject("device") {
            put("manufacturer", Build.MANUFACTURER); put("model", Build.MODEL); put("android", Build.VERSION.RELEASE)
            put("sdk", Build.VERSION.SDK_INT); put("version", versionName); put("build", BuildConfig.GIT_HASH)
        }
    }
    val req = Request.Builder().url(HuangerAccount.base() + "/feedback")
        .apply { if (token != null) header("Authorization", "Bearer $token") }
        .post(body.toString().toRequestBody("application/json".toMediaType())).build()
    val response = ReportRequest.execute(HuangerAccount.plainHttp, req, "feedback")
    check(response["ok"] == kotlinx.serialization.json.JsonPrimitive(true)) { "Invalid feedback confirmation" }
    check(account.user.value?.accountId == owner && account.session.peekAccessToken() == token) { "账号或登录状态已切换" }
}
