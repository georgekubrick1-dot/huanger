package ai.xianhuang.agent.cap.phone.shell

/**
 * 交回时要不要先把输入法收起来:读 `dumpsys input_method`,输入法正显示、而且连着的是接管屏上的窗口
 * (`mCurClient=… mSelfReportedDisplayId=<接管屏>`)。
 *
 * 不收就直接把任务挪回原屏、放掉接管屏时,App 那边还记着「要键盘」,输入法留在一个已经不在的窗口上:
 * 主屏上 mInputShown 一直是 true(模拟器实测,dumpsys 见 docs/dev/architecture.md「小画面」一节),
 * 下次接管再点输入框,App 以为键盘已经要过了,不再请求,键盘弹不出来。
 */
internal object TakeoverIme {
    fun shownOn(dump: String, displayId: Int): Boolean =
        dump.lineSequence().any { it.trim() == "mInputShown=true" } && clientOn(dump, displayId)

    /** 2 = 连着 [displayId] 上的窗口且键盘显示着,1 = 连着、还没显示,0 = 没连着它。 */
    fun state(dump: String, displayId: Int): Int = when {
        !clientOn(dump, displayId) -> 0
        dump.lineSequence().any { it.trim() == "mInputShown=true" } -> 2
        else -> 1
    }

    /** 输入法连着的客户端(`mCurClient=… mSelfReportedDisplayId=N`)报的是 [displayId]。 */
    fun clientOn(dump: String, displayId: Int): Boolean {
        val client = dump.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("mCurClient=") } ?: return false
        return Regex("mSelfReportedDisplayId=(-?\\d+)").find(client)?.groupValues?.get(1)?.toIntOrNull() == displayId
    }

    /** 输入法连着的客户端的 uid;读不到为 -1。 */
    fun clientUid(dump: String): Int {
        val client = dump.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("mCurClient=") } ?: return -1
        return Regex("mUid=(\\d+)").find(client)?.groupValues?.get(1)?.toIntOrNull() ?: -1
    }
}
