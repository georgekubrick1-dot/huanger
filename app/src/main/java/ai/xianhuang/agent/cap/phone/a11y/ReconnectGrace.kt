package ai.xianhuang.agent.cap.phone.a11y

/**
 * 无障碍服务刚断开时,动作先等它连回再去认投递目标,不把这一下当成「目标变了」。
 *
 * 断开多半是暂时的:系统重绑一两秒;别的无障碍客户端注册(`uiautomator dump`)时系统把别的服务都停掉,那个客户端一走就连回,
 * 页面一直有动画时它要等满 10 秒(0.7.2.1 Redmi 23124RN87C,11-22 07:23–07:25 六次各 10 秒)。读屏本来就等
 * ([ScreenAccessibility.awaitConnected]),动作不等:服务断着时绑不到目标,返回、点按一律在投递前被拦。
 *
 * 等一次没连回(用户真把无障碍关了)就记下,[cooldownMs] 内的动作不再各等一遍,直接照旧不投递;
 * 一连回就清掉,下次再断还会等。只管等,不放行任何动作:目标认不出时投递边界照样拦。
 */
internal class ReconnectGrace(
    private val now: () -> Long,
    private val cooldownMs: Long = COOLDOWN_MS,
) {
    @Volatile private var gaveUpAt: Long? = null

    /** [current] 非空直接返回;否则在冷却期外调 [wait] 等它连回。返回连上的服务,没连回为 null。 */
    suspend fun <T : Any> await(current: () -> T?, wait: suspend () -> T?): T? {
        current()?.let { gaveUpAt = null; return it }
        gaveUpAt?.let { if (now() - it < cooldownMs) return null }
        val connected = wait()
        gaveUpAt = if (connected == null) now() else null
        return connected
    }

    companion object {
        /** 等过一次没连回之后,这么久之内不再等。 */
        const val COOLDOWN_MS = 60_000L
    }
}
