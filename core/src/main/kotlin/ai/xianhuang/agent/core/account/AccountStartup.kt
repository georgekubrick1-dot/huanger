package ai.xianhuang.agent.core.account

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 进程启动时的封存/解开([AccountVault.onStartup])只跑一次的闸门(0.7.2.8,大封存包解包 ANR)。
 *
 * 有封存/解开要做时由 App 交给后台线程跑([start] 传入的执行器),主线程不等;依赖个人数据的启动步骤、界面、
 * 服务都挂在 [whenReady] 上或在后台线程 [await],做完之前谁都不读存储,不会读到解到一半的文件。
 * 没有要做的事时执行器直接在调用线程跑,行为和以前一样。
 *
 * - 只跑一次:多次 [start] 只认第一次;多个线程同时 [await] 都拿到同一个结果。
 * - [work] 抛异常也算做完(结果为 [AccountVault.Startup.Failed]),不让等的人永远等下去;数据怎么留由 [AccountVault] 决定。
 * - 做到一半进程被杀:这里不记任何东西,续做还是放弃由 [AccountVault] 的防循环保险丝决定。
 */
class AccountStartup(
    private val work: () -> AccountVault.Startup,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
) {
    private val started = AtomicBoolean(false)
    private val done = CountDownLatch(1)
    private val waiters = ArrayList<(AccountVault.Startup) -> Unit>()
    @Volatile private var result: AccountVault.Startup? = null

    /** 做完了(成功、失败都算)。 */
    val ready: Boolean get() = result != null

    /** 做完后的结果;还没做完为 null。 */
    fun result(): AccountVault.Startup? = result

    /** 开始做。[executor] 决定在哪个线程跑(后台线程,或没活时直接 `it.run()`)。只有第一次调用生效。 */
    fun start(executor: (Runnable) -> Unit) {
        if (!started.compareAndSet(false, true)) return
        executor(Runnable {
            val r = try {
                work()
            } catch (e: Throwable) {
                log("account data startup failed; data left as is", e)
                AccountVault.Startup.Failed("?", "startup", e.message ?: e.javaClass.simpleName)
            }
            finish(r)
        })
    }

    private fun finish(r: AccountVault.Startup) {
        val toCall = synchronized(waiters) {
            result = r
            ArrayList(waiters).also { waiters.clear() }
        }
        done.countDown()
        toCall.forEach { cb -> runCatching { cb(r) }.onFailure { log("ready callback failed", it) } }
    }

    /** 做完时回调(已做完则当场回调,在调用线程);否则在做完的那个线程回调,要回主线程由调用方自己转。 */
    fun whenReady(callback: (AccountVault.Startup) -> Unit) {
        val now = synchronized(waiters) {
            result ?: run { waiters += callback; null }
        }
        if (now != null) callback(now)
    }

    /** 在后台线程等做完,最多 [timeoutMs];超时返回 null(调用方按「还没准备好」处理,不要读存储)。 */
    fun await(timeoutMs: Long): AccountVault.Startup? {
        if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) return null
        return result
    }
}
