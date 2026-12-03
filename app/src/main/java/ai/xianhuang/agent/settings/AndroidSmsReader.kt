package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.action.SmsReader
import ai.xianhuang.agent.core.action.VerifyCode
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 读短信(0.7.1.2 验证卡):只在用户在验证卡上选了「本次 / 以后都允许读短信」之后才被调用。
 * 没有 READ_SMS 时拉起透明页 [SmsPermissionActivity] 弹系统授权框;只读发码之后收到的收件箱短信,取验证码,不留原文。
 */
class AndroidSmsReader(context: Context) : SmsReader {
    private val app = context.applicationContext

    override fun granted(): Boolean = app.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    override suspend fun request(): Boolean {
        if (granted()) return true
        val waiting = CompletableDeferred<Boolean>()
        pending = waiting
        runCatching {
            app.startActivity(Intent(app, SmsPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }.onFailure { return false }
        return (withTimeoutOrNull(PROMPT_TIMEOUT_MS) { waiting.await() } ?: false).also { if (pending === waiting) pending = null } || granted()
    }

    override suspend fun since(sinceMs: Long, waitMs: Long): List<VerifyCode.Sms> {
        if (!granted()) return emptyList()
        val deadline = System.currentTimeMillis() + waitMs
        while (true) {
            val got = withContext(Dispatchers.IO) { runCatching { inbox(sinceMs - VerifyCode.SKEW_MS) }.getOrDefault(emptyList()) }
            if (VerifyCode.newest(got, sinceMs) != null || System.currentTimeMillis() >= deadline) return got
            delay(POLL_MS)
        }
    }

    private fun inbox(after: Long): List<VerifyCode.Sms> {
        val out = mutableListOf<VerifyCode.Sms>()
        app.contentResolver.query(Uri.parse("content://sms/inbox"), arrayOf("body", "date"), "date >= ?", arrayOf(after.toString()), "date DESC")?.use { c ->
            while (c.moveToNext() && out.size < MAX_MESSAGES) out += VerifyCode.Sms(c.getString(0).orEmpty(), c.getLong(1))
        }
        return out
    }

    companion object {
        const val POLL_MS = 2_000L
        const val PROMPT_TIMEOUT_MS = 60_000L
        const val MAX_MESSAGES = 30
        @Volatile internal var pending: CompletableDeferred<Boolean>? = null
    }
}

/** 透明页:只弹系统的读短信授权框,选完把结果交回 [AndroidSmsReader] 并关掉。 */
class SmsPermissionActivity : ComponentActivity() {
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        AndroidSmsReader.pending?.complete(granted)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) ask.launch(Manifest.permission.READ_SMS)
    }
}
