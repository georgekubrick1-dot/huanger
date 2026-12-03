package ai.xianhuang.agent.cap.phone.shell

import android.os.Build

/**
 * 让晃儿的屏在系统看来「有触摸屏」,App 换屏时页面不被销毁重建(0.7.1.2「我来操作」后回首页)。
 *
 * 系统按「能把事件派到这块屏的真实输入设备」算每块屏的配置(DisplayContent.computeScreenConfiguration):
 * 虚拟屏上没有触摸屏,配置是 touchscreen=notouch;主屏是 finger。任务从虚拟屏挪到主屏(或挪回)时
 * 配置差了 CONFIG_TOUCHSCREEN,多数 App 的页面没声明自己处理它(B 站、美团等),系统就把页面销毁重建:
 * 任务号、进程都没变,但页面栈只剩重建出来的那一页、输入框和滚动位置都没了,看着就是「回首页 / 重新启动了」。
 * (PLD110、AGI-AN00 实测 `Checking to restart … not-handles={CONFIG_TOUCHSCREEN}`;PLD110 另有 CONFIG_COLOR_MODE。)
 *
 * 做法:建屏时(还没往上开 App)给这块屏建一个 huanger-uhid 触摸笔,只绑这一块屏、从不写报告、不会有任何点按。
 * 这块屏的配置随之变成 finger,和主屏一致。只建笔,不建键盘(键盘会把 keyboard 配置变成 qwerty,又多出一项差异)。
 * 必须在建屏时建:屏上已经有页面时加设备,本身就会让页面重建一次。建不出来(没有 /dev/uhid 权限等)就照旧,只记日志。
 * 放屏时先关笔(fd → 解绑),再放屏。和「副屏输入方式:UHID(实验)」互不相干。
 */
internal class ConfigTouch(
    private val factory: (displayId: Int) -> AutoCloseable,
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val log: (String) -> Unit = {},
) {
    private val pens = HashMap<Int, AutoCloseable>()

    /** 新建好一块屏、还没往上开 App 时调。返回这块屏上有没有建成笔。 */
    fun onDisplayCreated(displayId: Int): Boolean {
        if (!supported(sdk) || displayId <= 0) return false
        val pen = try {
            factory(displayId)
        } catch (t: Throwable) {
            log("config touch unavailable on display $displayId: ${t.javaClass.simpleName}: ${t.message}")
            return false
        }
        synchronized(pens) { pens.put(displayId, pen) }?.let { runCatching { it.close() } }
        log("config touch pen on display $displayId")
        return true
    }

    fun onDisplayReleased(displayId: Int) {
        synchronized(pens) { pens.remove(displayId) }?.let { runCatching { it.close() } }
    }

    fun closeAll() {
        val all = synchronized(pens) { pens.values.toList().also { pens.clear() } }
        all.forEach { runCatching { it.close() } }
    }

    fun displays(): Set<Int> = synchronized(pens) { pens.keys.toSet() }

    companion object {
        /** UhidPen 只在 API 35+ 上建(按端口绑屏的接口)。 */
        fun supported(sdk: Int): Boolean = sdk >= 35
    }
}
