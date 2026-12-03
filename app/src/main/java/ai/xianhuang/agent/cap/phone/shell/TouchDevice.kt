package ai.xianhuang.agent.cap.phone.shell

import android.view.InputDevice

/**
 * 用户在小窗里亲手点的触摸转给 Huanger 屏时用哪个设备号:和 `input tap` 一样取第一个支持触屏的设备(优先真实的,不是虚拟的)。
 * 设备号为 0 的注入触摸有的系统 App 不收(荣耀 MagicOS 手机管家的电池页,0.6.14 S5),用户看起来就是「点了没反应」。
 * 没有触屏设备时为 0(和以前一样)。
 */
internal object TouchDevice {
    data class Candidate(val id: Int, val sources: Int, val virtual: Boolean)

    fun pick(devices: List<Candidate>): Int {
        val touch = devices.filter { it.id > 0 && (it.sources and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN }
        return (touch.firstOrNull { !it.virtual } ?: touch.firstOrNull())?.id ?: 0
    }
}
