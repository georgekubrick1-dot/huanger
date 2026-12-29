package ai.xianhuang.agent.ui

import ai.xianhuang.agent.cap.phone.PhoneServices
import ai.xianhuang.agent.settings.SystemStatusMonitor
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

/**
 * 只在 debug 包里有:不登录直接打开「设置手机操作」引导页,接真实的系统状态和真实的跳转(去无障碍、去放开受限制的设置),
 * 给真机验证系统设置跳转用(公共机/维护机上不能登录、不能点获取验证码)。
 *   adb shell am start -n xianhuang.mobile.dev/ai.xianhuang.agent.ui.PhoneSetupFixtureActivity --ez dark false
 */
class PhoneSetupFixtureActivity : ComponentActivity() {
    private lateinit var monitor: SystemStatusMonitor

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        monitor = SystemStatusMonitor(this, PhoneServices.of(this).shellControl)
        val dark = intent.getBooleanExtra("dark", false)
        setContent {
            HuangerTheme(dark = dark) {
                val status by monitor.status.collectAsState()
                PhoneSetupScreen(status, repair = false, onFix = { fix ->
                    when (fix) {
                        Fix.OpenAccessibility -> {
                            ai.xianhuang.agent.cap.phone.a11y.GrantReturn.arm(this)
                            openAccessibilitySettings()
                        }
                        Fix.OpenAppInfo -> openAppPermissions()
                        else -> Unit
                    }
                }) { finish() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        monitor.start()
        monitor.refresh()
    }

    override fun onStop() {
        monitor.stop()
        super.onStop()
    }
}
