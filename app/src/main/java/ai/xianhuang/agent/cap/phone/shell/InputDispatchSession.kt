package ai.xianhuang.agent.cap.phone.shell

/** One synchronous Binder request. Release events are cleanup, never permission to replay DOWN. */
internal object InputDispatchSessions {
    private val local = ThreadLocal<InputDispatchSession?>()
    fun current(): InputDispatchSession? = local.get()
    fun <T> withSession(session: InputDispatchSession, block: () -> T): T {
        val previous = local.get()
        local.set(session)
        try { return block() } finally {
            if (previous == null) local.remove() else local.set(previous)
        }
    }
}

internal class InputDispatchSession(private val permits: () -> Boolean) {
    var attempted = false
        private set
    var stopped = false
        private set

    private val pressed = mutableSetOf<Int>()

    fun beforeSend(release: Boolean, token: Int = 0, opening: Boolean = true): Boolean {
        if (release) return pressed.remove(token)
        if (stopped || !runCatching(permits).getOrDefault(false)) {
            stopped = true
            return false
        }
        attempted = true
        if (opening) pressed.add(token)
        return true
    }
}
