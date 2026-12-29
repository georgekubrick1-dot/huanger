package ai.xianhuang.agent.cap.phone.shell

import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log

/**
 * 一块晃儿自有副屏上的三个 huanger-uhid 设备:绝对坐标笔(实话报 Pen,不冒充厂商或手指)、受限键盘、只有 AC Back 的 Consumer。
 * 由 [UhidInputRouter] 在建屏时一次建好;任一设备写失败就整组关掉,不换别的通道重放已经发出的按下。
 */
internal class UhidDisplayDevices private constructor(
    private val displayId: Int,
    private val pen: UhidPen,
    private val keyboard: UhidPen,
    private val consumer: UhidPen,
    private val sizeOf: (Int) -> android.graphics.Point?,
) : UhidInputRouter.Devices {
    private val lock = Any()
    @Volatile private var closed = false

    override val isOpen: Boolean get() = !closed && pen.isOpen && keyboard.isOpen && consumer.isOpen

    override fun stroke(xs: IntArray, ys: IntArray, times: LongArray): Boolean = synchronized(lock) {
        if (!isOpen) return false
        val size = sizeOf(displayId) ?: return false
        if (xs.indices.any { xs[it] !in 0 until size.x || ys[it] !in 0 until size.y }) return false
        var started = false
        try {
            val start = SystemClock.uptimeMillis()
            for (i in xs.indices) {
                val wait = start + times[i] - SystemClock.uptimeMillis()
                if (wait > 0) SystemClock.sleep(wait)
                if (i == 0 && !permit(token = PEN_TOKEN)) return false
                started = true
                pen.report(true, xs[i].toFloat(), ys[i].toFloat())
            }
            pen.report(false, xs.last().toFloat(), ys.last().toFloat())
            release(PEN_TOKEN)
            true
        } catch (t: Exception) {
            Log.w(TAG, "UHID stroke failed: ${t.javaClass.simpleName}")
            close()
            // 按下已经发出就不能判成没发送:调用方据此不改走别的路重放
            started || t is UhidPen.WriteUncertain
        }
    }

    override fun key(keyCode: Int): Boolean? = synchronized(lock) {
        val isConsumer = UhidKeys.consumerUsage(keyCode) != 0
        if (!isConsumer && UhidKeys.keyboardUsage(keyCode) == 0) return null
        if (!isOpen) return null
        if (!permit(keyCode)) return false
        val device = if (isConsumer) consumer else keyboard
        var started = false
        try {
            started = true
            device.navigationReport(keyCode, true, isConsumer)
            SystemClock.sleep(KEY_HOLD_MS)
            device.navigationReport(keyCode, false, isConsumer)
            release(keyCode)
            true
        } catch (e: Exception) {
            Log.w(TAG, "UHID key failed: ${e.javaClass.simpleName}")
            close()
            started
        }
    }

    override fun ctrl(keyCode: Int): Int = synchronized(lock) {
        if (!isOpen || UhidKeys.ctrlTargetUsage(keyCode) == 0) return AsciiTextKeys.NOT_SENT
        if (!permit(keyCode)) return AsciiTextKeys.NOT_SENT
        val result = keyboard.ctrlChord(keyCode)
        release(keyCode)
        if (!keyboard.isOpen) close()
        result
    }

    override fun ascii(text: String, guard: () -> Boolean): Int = synchronized(lock) {
        if (!isOpen) return AsciiTextKeys.NOT_SENT
        if (!permit(ASCII_TOKEN)) return AsciiTextKeys.NOT_SENT
        val result = keyboard.typeAscii(text) { guard() }
        release(ASCII_TOKEN)
        if (!keyboard.isOpen) close()
        result
    }

    override fun close() {
        closed = true
        runCatching { pen.close() }
        runCatching { keyboard.close() }
        runCatching { consumer.close() }
    }

    /** 和 injectInputEvent 一样过一遍受检输入会话(调用方随时能叫停)。 */
    private fun permit(token: Int): Boolean =
        InputDispatchSessions.current()?.beforeSend(release = false, token = token, opening = true) ?: true

    private fun release(token: Int) {
        InputDispatchSessions.current()?.beforeSend(release = true, token = token, opening = false)
    }

    companion object {
        private const val TAG = "HuangerUhid"
        private const val KEY_HOLD_MS = 50L
        private const val PEN_TOKEN = -2
        private const val ASCII_TOKEN = -3

        fun create(displayManager: DisplayManager, owns: (Int) -> Boolean, displayId: Int): UhidDisplayDevices {
            val owner = UhidPen.Owner { owns(it) }
            val opened = ArrayList<UhidPen>(3)
            try {
                // 笔要能定位,所以先建;键盘和 Consumer 跟着建,任一失败整组撤掉
                opened += UhidPen(displayManager, owner, displayId)
                opened += UhidPen.navigation(displayManager, owner, displayId, false)
                opened += UhidPen.navigation(displayManager, owner, displayId, true)
            } catch (t: Throwable) {
                opened.forEach { runCatching { it.close() } }
                throw t
            }
            return UhidDisplayDevices(displayId, opened[0], opened[1], opened[2]) { id ->
                displayManager.getDisplay(id)?.let { d -> android.graphics.Point().also { d.getRealSize(it) } }
            }
        }

        /**
         * 打开开关时的可用性检查:API 35+、shell 身份,能读写打开 /dev/uhid(只开一下就关,不发 UHID_CREATE,不建设备)。
         * 返回 null 表示可用,否则是给用户看的原因代码。
         */
        fun availability(sdk: Int, uid: Int): String? {
            if (sdk < 35) return REASON_SDK
            if (uid != 2000) return REASON_IDENTITY
            return try {
                val fd = Os.open("/dev/uhid", OsConstants.O_RDWR or OsConstants.O_CLOEXEC, 0)
                runCatching { Os.close(fd) }
                null
            } catch (e: android.system.ErrnoException) {
                if (e.errno == OsConstants.ENOENT) REASON_MISSING else REASON_DENIED
            } catch (t: Throwable) {
                REASON_DENIED
            }
        }

        const val REASON_SDK = "sdk"
        const val REASON_IDENTITY = "identity"
        const val REASON_MISSING = "missing"
        const val REASON_DENIED = "denied"
        const val REASON_OLD_HELPER = "old_helper"
    }
}
