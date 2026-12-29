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
 * (内置助手连没连上、无障碍开没开……),模型就知道这次能不能在副屏操作 App;登录时据安装标识 did 做设备绑定。
 * 只给闲晃自己的网关发;用户自己配的服务商不带。
 *
 * 同意《隐私政策》之前([PrivacyGate.granted] 为假:官网包登录页还没勾协议点登录、商店包还没在弹窗点「同意」)
 * 只带版本号(`app=`):服务端认版本(强制升级、商店渠道)用 User-Agent 就够,这一项只是兜底;
 * 安装标识、机型、系统版本、无障碍 / 助手 / 通知状态、语言、时区同意之后才带,安装标识同意前也不生成。
 * 同意前会发的只有不登录的接口(登录方式、版本清单、启动配置、页面规则、业务工具清单等),服务端对缺这些项都兼容
 * (缺 did 时不做设备绑定、不查设备封禁)。登录要用 did 绑定设备,所以登录页勾了协议点发码 / 登录那一刻就记下同意。
 */
object DeviceContext {
    const val HEADER = "X-Huanger-Device"

    /** 内部角色名的请求头(locate、verifier……,见 Prompts.roleOf):网关按它选模型,不再按提示词开头认。 */
    const val ROLE_HEADER = "X-Huanger-Role"

    private fun official(p: Provider) = HuangerAccount.isOfficial(p)

    fun headersFor(context: Context, p: Provider): Map<String, String> = deviceHeaders(context, p) + attestHeaders(context, p)

    private fun deviceHeaders(context: Context, p: Provider): Map<String, String> =
        if (official(p)) mapOf(HEADER to header(context)) else emptyMap()

    /** 正版凭证(后端 ADR 0062):和设备头一样,同意《隐私政策》之后才带(0.7.3.10)。 */
    private fun attestHeaders(context: Context, p: Provider): Map<String, String> =
        if (official(p) && PrivacyGate.granted(context.applicationContext)) AppAttest.header()?.let { mapOf(AppAttest.HEADER to it) }.orEmpty()
        else emptyMap()

    fun roleHeaderFor(p: Provider): String? = if (official(p)) ROLE_HEADER else null

    fun header(context: Context): String {
        val app = context.applicationContext
        return headerFor(PrivacyGate.granted(app)) { fields(app) }
    }

    /** 拼请求头(纯逻辑,单测覆盖):没同意时不读 [fields](不生成安装标识、不查无障碍等状态),只给版本号。 */
    internal fun headerFor(consented: Boolean, fields: () -> Map<String, String>): String {
        val values = if (consented) fields() else linkedMapOf("app" to BuildConfig.VERSION_NAME)
        return values.entries.joinToString(";") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8").replace("+", "%20") }
    }

    private fun fields(app: Context): Map<String, String> =
        linkedMapOf(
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
