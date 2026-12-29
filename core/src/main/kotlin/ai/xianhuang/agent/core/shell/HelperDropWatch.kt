package ai.xianhuang.agent.core.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/**
 * 手机助手掉线后让用户知道(0.7.0.2 任务组真机回归:dev 包「手机助手已停止」,没人提示,要靠手动跑 usb-start.sh 才恢复)。
 *
 * App 本来就能检测:[BuiltinShellEngine] 在助手没了时把状态写成 Failed,界面横幅和设置页都会说。
 * 缺的是用户不在闲晃里(在别的 App、锁屏)时没有任何东西叫他:任务一开始才发现助手没了。这里补一条通知,
 * 规则全在这个纯函数对象里,安卓一侧只负责发和撤。
 *
 * 自动重连不在这里:配对过无线调试的,[BuiltinShellEngine] 看门狗本来就按退避重连;
 * 只用 USB 启动命令起的,App 起不了助手(没有 adb 钥匙),只能提示再运行命令。
 */
object HelperDropWatch {
    /** 掉线后等多久才通知:只对「看门狗还在试」的失败,免得每次重连失败都弹一下;USB 起的助手停了不会自己回来,不用等。 */
    const val RETRY_GRACE_MS = 60_000L

    /** 通知说什么。 */
    enum class Kind {
        /** 只用 USB 启动命令起的助手停了(手机重启、闲晃被更新或重装、拔线后系统杀掉):请再运行一次启动命令。 */
        RunUsbCommand,
        /** 配对过无线调试、看门狗试了一阵还连不上:请回闲晃重新连接。 */
        Reconnect,
    }

    /** [status] 要不要通知、等多久;不用通知为 null。 */
    fun plan(status: BuiltinShellStatus): Pair<Kind, Long>? {
        val failed = status as? BuiltinShellStatus.Failed ?: return null
        val reason = failed.reason
        return when {
            reason == BuiltinShellFailure.UsbHelperStopped -> Kind.RunUsbCommand to 0L
            // 配对阶段的失败有自己的配对通知;没 Wi-Fi、Wi-Fi 不允许由系统连上后自动再试或引导页专门说,都不算「掉线」
            reason.duringPairing || reason == BuiltinShellFailure.NoWifi || reason == BuiltinShellFailure.WifiNotAllowed -> null
            else -> Kind.Reconnect to RETRY_GRACE_MS
        }
    }

    /**
     * 跟着 [status] 走:该通知的状态持续够久就 [post](闲晃界面在前台时不发,横幅已经说了),状态变了就撤掉等着的、
     * 助手回来(Running)时 [cancel] 已发的。同一次掉线只发一条。[wait] 默认是协程的 delay,单测里换成虚拟时间。
     */
    suspend fun run(
        status: Flow<BuiltinShellStatus>,
        foreground: () -> Boolean,
        post: (Kind) -> Unit,
        cancel: () -> Unit,
        wait: suspend (Long) -> Unit = { delay(it) },
    ) {
        var posted: Kind? = null
        status.collectLatest { s ->
            val plan = plan(s)
            if (plan == null) {
                // 连接中(重试里)不撤:一条「已停止」通知在重试时闪没闪出都不对;只有真的回到运行才撤
                if (s == BuiltinShellStatus.Running && posted != null) { posted = null; cancel() }
                return@collectLatest
            }
            val (kind, after) = plan
            if (posted == kind) return@collectLatest
            if (after > 0) wait(after)
            if (!foreground()) {
                posted = kind
                post(kind)
            }
        }
    }
}
