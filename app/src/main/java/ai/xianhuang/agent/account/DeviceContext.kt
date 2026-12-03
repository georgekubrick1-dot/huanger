package ai.xianhuang.agent.account

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.a11y.HuangerAccessibilityService
import ai.xianhuang.agent.cap.phone.PhoneServices
import ai.xianhuang.agent.cap.phone.a11y.ScreenAccessibility
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.settings.Provider
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import java.net.URLEncoder
import java.util.Locale
import java.util.TimeZone

/**
 * 发给闲晃官方网关的「这台手机此刻的状态」请求头(X-Huanger-Device):网关据此在主模型前面加运行环境说明
 * (内置助手连没连上、无障碍开没开……),模型就知道这次能不能在副屏操作 App。
 * 只给闲晃自己的网关发;用户自己配的服务商不带。不含任何个人数据。
 */
object DeviceContext {
    const val HEADER = "X-Huanger-Device"

    /** 内部角色名的请求头(locate、verifier……,见 Prompts.roleOf):网关按它选模型,不再按提示词开头认。 */
    const val ROLE_HEADER = "X-Huanger-Role"

    private fun official(p: Provider) = HuangerAccount.isOfficial(p)

    fun headersFor(context: Context, p: Provider): Map<String, String> =
        if (official(p)) mapOf(HEADER to header(context)) else emptyMap()

    fun roleHeaderFor(p: Provider): String? = if (official(p)) ROLE_HEADER else null

    fun header(context: Context): String {
        val app = context.applicationContext
        val values = linkedMapOf(
            "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
            // 本机安装标识:装上时随机生成、只存在本机,不含任何硬件号;服务端据此区分同一账号的多台设备
            "did" to installId(app),
            "android" to "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
            "a11y" to a11y(app),
            // 无障碍没开时为什么:被系统拒了(denied)、助手不在(no_helper)、用户关了替我打开(off_by_user)……
            "a11y_fix" to runCatching { PhoneServices.of(app).recovery.a11yFix() }.getOrDefault("unknown"),
            "shell" to shell(app),
            "notify" to if (runCatching { app.getSystemService(NotificationManager::class.java).areNotificationsEnabled() }.getOrDefault(false)) "on" else "off",
            "lang" to Locale.getDefault().toLanguageTag(),
            "app" to BuildConfig.VERSION_NAME,
            "tz" to TimeZone.getDefault().id,
        )
        return values.entries.joinToString(";") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8").replace("+", "%20") }
    }

    /** 这次安装的随机标识(卸载重装会变);第一次用时生成。 */
    fun installId(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences("device_identity", Context.MODE_PRIVATE)
        prefs.getString("install_id", null)?.let { return it }
        val id = java.util.UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString("install_id", id).apply()
        return id
    }

    private fun a11y(app: Context): String = runCatching {
        if (ScreenAccessibility.instance.value != null) return "on"
        val enabled = Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            .split(':').mapNotNull { ComponentName.unflattenFromString(it.trim()) }
        if (ComponentName(app, HuangerAccessibilityService::class.java) in enabled) "on" else "off"
    }.getOrDefault("off")

    private fun shell(app: Context): String = runCatching {
        when (PhoneServices.of(app).shellControl.status.value) {
            BuiltinShellStatus.Running -> "running"
            BuiltinShellStatus.NotPaired -> "not_paired"
            BuiltinShellStatus.WirelessDebuggingOff -> "wifi_off"
            BuiltinShellStatus.Connecting -> "connecting"
            is BuiltinShellStatus.Failed -> "failed"
            else -> "idle"
        }
    }.getOrDefault("idle")
}
