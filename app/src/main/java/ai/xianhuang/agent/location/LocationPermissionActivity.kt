package ai.xianhuang.agent.location

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * 透明页:只弹系统的定位授权框,选完就把结果交回 [LocationPermissionGate] 并关掉。
 * 助手需要位置而用户还没授权时由请求器直接拉起,或用户点「晃儿需要你的位置」通知打开。
 */
class LocationPermissionActivity : ComponentActivity() {
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        AndroidLocationSource.gate(this).answer(answerOf(result))
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when {
            AndroidLocationSource.granted(this) -> {
                AndroidLocationSource.gate(this).answer(PermissionAnswer.Granted)
                finish()
            }
            savedInstanceState == null -> ask.launch(AndroidLocationSource.PERMISSIONS)
        }
    }

    private fun answerOf(result: Map<String, Boolean>): PermissionAnswer = when {
        result.values.any { it } || AndroidLocationSource.granted(this) -> PermissionAnswer.Granted
        // 授权框被打断(没有结果)按这次没给算
        result.isEmpty() -> PermissionAnswer.Denied
        // 拒绝了而系统也不打算再解释:下次不会再弹框,只能去设置里开
        AndroidLocationSource.PERMISSIONS.none { shouldShowRequestPermissionRationale(it) } -> PermissionAnswer.Blocked
        else -> PermissionAnswer.Denied
    }
}
