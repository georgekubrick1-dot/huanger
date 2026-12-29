package ai.xianhuang.agent.account

import android.content.Context
import ai.xianhuang.agent.ui.PrivacyConsent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 同意《隐私政策》之前,会自己在后台运行、读屏或处理个人信息的能力一律不运行;同意后按各自原来的设置启动。官网包、商店包一样。
 *
 * 管着的入口(各自先问 [granted]):
 * - 自动跳过开屏广告(无障碍读屏、点按钮):`ScreenAccessibility` 里给 `MainSplashSkip` 的判断;
 * - 定期整理(把记忆、对话标题、任务摘要发给模型):不排系统周期任务,系统拉起了也不整理(`DreamRuntime`);
 * - 定时任务、提醒到点执行(读屏、发给模型):`TriggerRuntime.fire`;
 * - 开机、覆盖安装后的自动恢复(重开无线调试、重起内置助手)和开机重起电脑连接:`BootRestoreReceiver`;
 * - 内置助手连上后补开无障碍等几项能力、无障碍自动修复:`HuangerApp` 里同意后才 `recovery.start`。
 * 要登录才有的同步(云端同步、安排同步、路书设置、私聊实时连接)不另外判断:商店包同意前整个联网部分不起,
 * 官网包要先勾同意才登得上。
 *
 * 同意从哪来:商店包是首次运行的隐私弹窗([PrivacyConsent]);官网包是登录页勾选协议后点发码、登录、一键登录或微信登录,
 * 请求发出之前记下([recordLoginAgreement]);升级上来已经登录着的算同意过(当时就是勾了才登上的)。
 * 发往闲晃后端的设备头也看它:同意之前只带版本号(`DeviceContext.header`)。
 *
 * 撤回和退出登录照现有隐私契约(政策第七部分「撤回同意、关闭功能」):撤回是关掉相应的权限或功能,各功能自己的开关照旧管用;
 * App 里没有撤回整份政策的入口,退出登录、注销账号都不算撤回。同意记在本机、不随账号封存(和商店包的弹窗同意一样),
 * 退出后定时任务、记忆这些个人数据随账号封存,本来就不跑。清除 App 数据后要重新同意。
 */
object PrivacyGate {
    private const val PREFS = "privacy_gate"
    private const val KEY_LOGIN_AGREED = "login_agreed_v1"

    /** 每次同意(弹窗点「同意」、官网包登录)加一,[flow] 跟着重算。 */
    private val bumps = MutableStateFlow(0)

    /**
     * 判断本身(纯函数):用弹窗的包只看弹窗;官网包看登录时记下的同意,没记过但正登录着也算([signedIn] 只在需要时读)。
     */
    fun decide(popupApplies: Boolean, popupAgreed: Boolean, loginAgreed: Boolean, signedIn: () -> Boolean): Boolean =
        if (popupApplies) popupAgreed else loginAgreed || signedIn()

    /** 此刻同意了没有。账号状态要等个人数据解开后才准,调用处都在 AccountData 就绪之后。 */
    fun granted(context: Context): Boolean {
        val app = context.applicationContext
        return decide(PrivacyConsent.applies, PrivacyConsent.agreed(app), prefs(app).getBoolean(KEY_LOGIN_AGREED, false)) {
            runCatching { HuangerAccount.get(app).user.value != null }.getOrDefault(false)
        }
    }

    /** 官网包登录页勾了协议、点了发码或登录(登录成功时也补记一次):记下已同意,退出登录后也还在。商店包不用。 */
    fun recordLoginAgreement(context: Context) {
        if (PrivacyConsent.applies) return
        val p = prefs(context.applicationContext)
        if (p.getBoolean(KEY_LOGIN_AGREED, false)) return
        p.edit().putBoolean(KEY_LOGIN_AGREED, true).apply()
        changed()
    }

    /** 同意状态可能变了(弹窗点了「同意」、记下了登录同意)。 */
    fun changed() { bumps.update { it + 1 } }

    /** 同意与否,随登录和 [changed] 重算;先给当前值。 */
    fun flow(context: Context, user: Flow<Any?>): Flow<Boolean> =
        combine(user, bumps) { _, _ -> granted(context) }.distinctUntilChanged()

    /** [gate] 成了 true 才跑 [block](一开始就是 true 就马上跑),只跑一次:同意后按原来的设置启动。 */
    fun launchWhenGranted(scope: CoroutineScope, gate: Flow<Boolean>, block: suspend () -> Unit): Job =
        scope.launch { gate.first { it }; block() }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
