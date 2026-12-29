package ai.xianhuang.agent.cap.phone.shell

/**
 * 「高级 › 副屏输入方式:UHID(实验)」在助手里的路由(见 docs/decisions/0024-UHID副屏输入.md)。
 *
 * - 关闭([enabled]=false,默认)时什么都不做:不探测、不打开 /dev/uhid、不建设备,[route] 永远是 null,
 *   所有输入照旧走 injectInputEvent / input 命令。
 * - 打开后只在普通注入通道被系统拒绝时才启用:建屏时先对这块屏发一次无害的 KEYCODE_UNKNOWN 探测
 *   ([probeDenied]),被拒(SecurityException,如小米拦 INJECT_EVENTS)或本助手进程里已经见过拒绝时,
 *   在这块屏上提前建好笔、键盘、Consumer 三个 huanger-uhid 设备,此后这块屏的输入改走它们;
 *   没被拒就不建,行为与关闭时一致。
 * - 只给晃儿自己建的可信副屏([eligible]:displayId>0、TRUSTED、OWN_FOCUS、STEAL_TOP_FOCUS_DISABLED);
 *   主屏、接管屏、退回不可信的屏一律不建。
 * - 不在第一笔输入时惰性建设备:实验里新加输入硬件会让前台 Activity 重建,已经开出来的屏不再补建,下块屏(下次任务)生效。
 * - 放屏、关开关、助手销毁时关掉对应设备。
 */
internal class UhidInputRouter(
    private val factory: Factory,
    private val eligible: (displayId: Int) -> Boolean,
    private val probeDenied: (displayId: Int) -> Boolean,
    private val log: (String) -> Unit = {},
) {
    /** 一块屏上的 huanger-uhid 设备组。所有方法都要自己和 [close] 串行。 */
    interface Devices {
        fun stroke(xs: IntArray, ys: IntArray, times: LongArray): Boolean
        /** 只接受导航/编辑键白名单;返回 null 表示这个键 UHID 不支持(未发送)。 */
        fun key(keyCode: Int): Boolean?
        fun ctrl(keyCode: Int): Int
        fun ascii(text: String, guard: () -> Boolean): Int
        val isOpen: Boolean
        fun close()
    }

    fun interface Factory {
        /** 建设备组;失败抛出,不留半个设备。 */
        fun create(displayId: Int): Devices
    }

    @Volatile var enabled: Boolean = false
        private set

    /** 本助手进程里普通注入已被系统拒绝过。只在开关打开时记。 */
    @Volatile var injectDenied: Boolean = false
        private set

    private val sets = HashMap<Int, Devices>()

    fun setEnabled(on: Boolean) {
        if (enabled == on) return
        enabled = on
        log("uhid secondary input ${if (on) "enabled" else "disabled"}")
        if (!on) {
            injectDenied = false
            closeAll()
        }
    }

    /** 普通注入抛了 SecurityException。开关关着时不记,保证关闭时零副作用。 */
    fun noteInjectDenied() {
        if (enabled && !injectDenied) {
            injectDenied = true
            log("injectInputEvent denied; later secondary displays will use UHID")
        }
    }

    /** 新建好一块屏、还没往上启动 App 时调用。 */
    fun onDisplayCreated(displayId: Int) {
        if (!enabled) return
        if (displayId <= 0 || !eligible(displayId)) {
            log("display $displayId not eligible for UHID")
            return
        }
        if (!injectDenied) {
            if (!runCatching { probeDenied(displayId) }.getOrDefault(false)) return
            injectDenied = true
            log("injectInputEvent denied on display $displayId")
        }
        val devices = try {
            factory.create(displayId)
        } catch (t: Throwable) {
            log("UHID unavailable on display $displayId: ${t.javaClass.simpleName}")
            return
        }
        val old = synchronized(sets) {
            if (!enabled) devices else sets.put(displayId, devices)
        }
        old?.close()
    }

    /** 这块屏的输入要不要改走 UHID;null 走原来的路。 */
    fun route(displayId: Int): Devices? {
        if (!enabled || displayId <= 0) return null
        return synchronized(sets) {
            val d = sets[displayId] ?: return null
            if (d.isOpen) d else { sets.remove(displayId); null }
        }
    }

    fun onDisplayReleased(displayId: Int) {
        synchronized(sets) { sets.remove(displayId) }?.close()
    }

    fun closeAll() {
        val all = synchronized(sets) { sets.values.toList().also { sets.clear() } }
        all.forEach { runCatching { it.close() } }
    }

    fun activeDisplays(): Set<Int> = synchronized(sets) { sets.keys.toSet() }

    companion object {
        /** Display.getFlags() 读回的位(和建屏时的 VIRTUAL_DISPLAY_FLAG_* 位号不同):TRUSTED、OWN_FOCUS、STEAL_TOP_FOCUS_DISABLED 都要有。 */
        internal fun readBackEligible(displayId: Int, flags: Int, trusted: Int, ownFocus: Int, stealDisabled: Int): Boolean =
            displayId > 0 && trusted != 0 && ownFocus != 0 && stealDisabled != 0 &&
                flags and trusted != 0 && flags and ownFocus != 0 && flags and stealDisabled != 0
    }
}
