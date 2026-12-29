package ai.xianhuang.agent.cap.phone.a11y

/**
 * 刚读完的一屏。读一次屏慢的 App 上(vivo 抖音、航旅纵横每次吃满 3 秒),一次点按之前判定不可逆、先问用户、电话、下单这几道核对
 * 各自要「此刻的屏」,连着现读四次,光读屏就 12 秒,读到的还是同一屏。前一道刚读完、窗口没换、中间没有派发过动作时,后一道直接用它。
 *
 * 只收读得慢的([SLOW_MS]):读得快的每道照旧现读。只在读完之后 [FRESH_MS] 之内给:隔了停顿、问过用户的,重新读。
 */
internal class JustRead<S : Any>(private val now: () -> Long) {
    private class Kept<S>(val screen: S, val doneAt: Long, val windows: List<Int>)
    @Volatile private var kept: Kept<S>? = null

    /** 读完一屏后调:[startedAt] 是开始读的时刻,[windows] 是读完时这块屏上的窗口号。 */
    fun keep(screen: S, startedAt: Long, windows: List<Int>) {
        val done = now()
        kept = if (done - startedAt >= SLOW_MS) Kept(screen, done, windows) else null
    }

    fun reuse(windows: List<Int>): S? = kept?.takeIf { now() - it.doneAt <= FRESH_MS && it.windows == windows }?.screen

    fun clear() { kept = null }

    companion object {
        const val SLOW_MS = 800L
        const val FRESH_MS = 1_000L
    }
}
