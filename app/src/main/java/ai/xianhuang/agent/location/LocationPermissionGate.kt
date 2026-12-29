package ai.xianhuang.agent.location

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** 用户对一次定位授权请求的回答。 */
enum class PermissionAnswer {
    /** 给了(精确或大致位置都算)。 */
    Granted,
    /** 这次没给:拒绝、关掉了授权框,或等到超时也没回答。 */
    Denied,
    /** 拒绝过且系统不会再弹授权框(「不再询问」或拒绝了两次),只能去系统设置里打开。 */
    Blocked,
}

/** [LocationPermissionGate] 用到的安卓一侧;单测里换成假的。 */
interface LocationPermissionHost {
    /** 此刻有没有定位权限(精确或大致)。 */
    fun granted(): Boolean
    /** 晃儿自己的界面此刻看不看得见。 */
    fun foreground(): Boolean
    /** 拉起透明授权页弹系统授权框;后台时系统可能不让弹,不报错。 */
    fun launchPrompt()
    /** 发一条「晃儿需要你的位置」的高优先级通知,点开就是授权页。 */
    fun showNotice()
    /** 撤掉 [showNotice] 发的那条通知。 */
    fun cancelNotice()
    /** 这个用途现在是不是不该再主动问(页面自己要位置、用户已经说过两次不用,见 [LocationRationale.quiet])。 */
    fun quiet(purpose: LocationPurpose): Boolean = false
}

/**
 * 定位授权请求器:没有权限时拉起授权页([LocationPermissionActivity]:先说一句要位置做什么,用户点「继续」再弹系统授权框),
 * 并等用户回答(最多 [timeoutMs],超时按没给算)。
 * 同一时刻只弹一个框,并发的请求共用同一个结果;不在前台时另发一条通知,用户回答或超时后撤掉。
 * 授权页用 [purpose] 取这一次的用途,用 [answer] 把结果交回来,用 [settled] 等超时。
 */
class LocationPermissionGate(
    private val host: LocationPermissionHost,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    private val lock = Any()
    private var pending: CompletableDeferred<PermissionAnswer>? = null
    private var asked: LocationPurpose = LocationPurpose.General

    /**
     * 要定位权限。[interactive] 为 false(定时任务、条件触发这类没人在看的运行)时不弹框不发通知,没权限直接按没给算。
     * [purpose] 是要位置做什么,授权页按它先说一句;页面自己要位置而用户已经说过两次不用([LocationPermissionHost.quiet])时
     * 不再弹,直接按没给算(此刻正有别的请求在问时搭它的结果)。
     */
    suspend fun request(interactive: Boolean, purpose: LocationPurpose = LocationPurpose.General): PermissionAnswer {
        if (host.granted()) return PermissionAnswer.Granted
        if (!interactive) return PermissionAnswer.Denied
        if (!this.waiting && runCatching { host.quiet(purpose) }.getOrDefault(false)) return PermissionAnswer.Denied
        var first = false
        val waiting = synchronized(lock) {
            pending ?: CompletableDeferred<PermissionAnswer>().also { pending = it; asked = purpose; first = true }
        }
        if (first) {
            val visible = host.foreground()
            // 后台时也照样试一次:有悬浮胶囊这类可见窗口时系统允许
            runCatching { host.launchPrompt() }
            if (!visible) {
                runCatching { host.showNotice() }
                // 发通知的这一会儿用户已经答了:撤掉刚发的
                if (waiting.isCompleted) runCatching { host.cancelNotice() }
            }
        }
        return withTimeoutOrNull(timeoutMs) { waiting.await() } ?: run {
            settle(waiting, PermissionAnswer.Denied)
            waiting.await()
        }
    }

    /** 授权页交回用户的回答;没有在等的请求(比如已超时)时只撤掉通知。 */
    fun answer(answer: PermissionAnswer) {
        val waiting = synchronized(lock) { pending }
        if (waiting != null) settle(waiting, answer) else runCatching { host.cancelNotice() }
    }

    /** 此刻是否有请求在等用户回答(给授权页判断要不要自己关)。 */
    val waiting: Boolean get() = synchronized(lock) { pending != null }

    /** 在等的那一次请求要位置做什么(并发的几个请求共用一个框,按最先来的那个说);没有在等的请求时是通用说法。 */
    val purpose: LocationPurpose get() = synchronized(lock) { if (pending != null) asked else LocationPurpose.General }

    /**
     * 等此刻在等的那一次请求有结果(用户答了,或超时按没给算)。授权页用它在超时后把说明框关掉。
     * 没有在等的请求(用户在超时后才点开通知)时立刻返回 false。
     */
    suspend fun settled(): Boolean {
        val waiting = synchronized(lock) { pending } ?: return false
        waiting.join()
        return true
    }

    private fun settle(waiting: CompletableDeferred<PermissionAnswer>, answer: PermissionAnswer) {
        synchronized(lock) {
            if (!waiting.complete(answer)) return
            if (pending === waiting) pending = null
        }
        // 没发过通知时撤一下也无妨
        runCatching { host.cancelNotice() }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 60_000L
    }
}
