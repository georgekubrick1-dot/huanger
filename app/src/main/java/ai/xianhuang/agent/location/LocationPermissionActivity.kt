package ai.xianhuang.agent.location

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * 透明页:先用闲晃自己的一个对话框说一句要位置做什么([LocationRationaleDialog],按 [LocationPurpose] 取字),
 * 用户点「继续」才弹系统的定位授权框,选完把结果交回 [LocationPermissionGate] 并关掉;点「不用」这次按没给算,不弹系统框。
 * 步骤在 [LocationPromptFlow]。助手或页面需要位置而用户还没授权时由请求器直接拉起(任务进行中、有悬浮胶囊时也会从后台拉起),
 * 或用户点「晃儿需要你的位置」通知打开。等的那一次请求超时后,说明框随这一页关掉。
 */
class LocationPermissionActivity : ComponentActivity(), LocationPromptFlow.Screen {
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // 授权框被打断(没有结果)按这次没给算;一问就有结果的是框没弹出来(页面重建过、不知道什么时候问的不算)
        val instant = askedAt > 0 && SystemClock.elapsedRealtime() - askedAt < LocationRationale.INSTANT_MS
        flow.systemAnswered(answerOf(result), interrupted = result.isEmpty(), instant = instant)
    }
    private lateinit var flow: LocationPromptFlow
    private var askedAt = 0L
    private var explaining by mutableStateOf<LocationPurpose?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val gate = AndroidLocationSource.gate(this)
        flow = LocationPromptFlow(
            gate.purpose, LocationPromptPrefs(this), this,
            asking = savedInstanceState?.getBoolean(STATE_ASKING) == true, answer = gate::answer,
        )
        setContent {
            HuangerTheme {
                explaining?.let { LocationRationaleDialog(it, onContinue = flow::proceed, onDecline = flow::decline) }
            }
        }
        // 在等的那一次请求超时(按没给算)后,说明框不留在屏上
        lifecycleScope.launch { if (gate.settled()) flow.settledElsewhere() }
        // 重建(转屏)时系统框已经弹出去的:等它的结果,不再问一遍
        if (!flow.asking) {
            flow.start(
                granted = AndroidLocationSource.granted(this),
                systemWouldExplain = AndroidLocationSource.PERMISSIONS.any { shouldShowRequestPermissionRationale(it) },
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_ASKING, flow.asking)
    }

    override fun explain(purpose: LocationPurpose) {
        explaining = purpose
    }

    override fun askSystem() {
        explaining = null
        askedAt = SystemClock.elapsedRealtime()
        ask.launch(AndroidLocationSource.PERMISSIONS)
    }

    override fun close() {
        explaining = null
        finish()
    }

    private fun answerOf(result: Map<String, Boolean>): PermissionAnswer = when {
        result.values.any { it } || AndroidLocationSource.granted(this) -> PermissionAnswer.Granted
        // 授权框被打断(没有结果)按这次没给算
        result.isEmpty() -> PermissionAnswer.Denied
        // 拒绝了而系统也不打算再解释:下次不会再弹框,只能去设置里开
        AndroidLocationSource.PERMISSIONS.none { shouldShowRequestPermissionRationale(it) } -> PermissionAnswer.Blocked
        else -> PermissionAnswer.Denied
    }

    private companion object {
        const val STATE_ASKING = "asking"
    }
}

/**
 * 弹系统定位授权框之前的那句说明:要位置做什么、不给也能用;「继续」去弹系统框,「不用」这次不给。
 * 按返回等于「不用」;点框外不关(免得手一滑就算成说了不用)。
 */
@Composable
internal fun LocationRationaleDialog(purpose: LocationPurpose, onContinue: () -> Unit, onDecline: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDecline,
        modifier = Modifier.testTag("location-ask"),
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(tr(R.string.location_ask_title)) },
        text = { Text(tr(LocationRationale.text(purpose)), Modifier.testTag("location-ask-why")) },
        confirmButton = {
            TextButton(onClick = onContinue, Modifier.testTag("location-ask-continue")) { Text(tr(R.string.location_ask_continue)) }
        },
        dismissButton = {
            TextButton(onClick = onDecline, Modifier.testTag("location-ask-decline")) { Text(tr(R.string.location_ask_decline)) }
        },
    )
}

/** [LocationPromptMemory] 的本机实现:一个小的 SharedPreferences 文件。 */
internal class LocationPromptPrefs(context: Context) : LocationPromptMemory {
    private val prefs = context.applicationContext.getSharedPreferences("location_permission", Context.MODE_PRIVATE)

    override var blocked: Boolean
        get() = prefs.getBoolean("blocked", false)
        set(value) = prefs.edit().putBoolean("blocked", value).apply()

    override var pageDeclines: Int
        get() = prefs.getInt("page_declines", 0)
        set(value) = prefs.edit().putInt("page_declines", value).apply()
}
