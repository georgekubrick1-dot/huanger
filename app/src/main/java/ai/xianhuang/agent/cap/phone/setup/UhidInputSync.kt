package ai.xianhuang.agent.cap.phone.setup

import android.util.Log
import ai.xianhuang.agent.cap.phone.shell.HelperHub
import ai.xianhuang.agent.shell.IHuangerShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** UHID 副屏输入开关在助手里的状态,设置页据此显示「可用 / 不可用(原因)」。 */
enum class UhidInputAvailability { Unknown, Off, On, UnsupportedSdk, NotShell, NoDevice, Denied, OldHelper }

/**
 * 把「高级 › 副屏输入方式:UHID(实验)」交给内置助手。开关关着时对新助手一次也不调(助手默认就是关的),
 * 只有曾经对这个助手开过、现在关了,才发一次 setUhidInput(false) 让它销毁设备。
 */
class UhidInputSender<S : Any>(private val send: (S, Boolean) -> Int?) {
    private var lastShell: S? = null
    private var lastSent: Boolean? = null
    private val _state = MutableStateFlow(UhidInputAvailability.Unknown)
    val state: StateFlow<UhidInputAvailability> = _state.asStateFlow()

    @Synchronized
    fun update(shell: S?, on: Boolean) {
        if (shell !== lastShell) { lastShell = shell; lastSent = null }
        if (shell == null) { _state.value = if (on) UhidInputAvailability.Unknown else UhidInputAvailability.Off; return }
        val needed = if (on) lastSent != true else lastSent == true
        if (!needed) { if (!on) _state.value = UhidInputAvailability.Off; return }
        val code = send(shell, on)
        lastSent = on
        _state.value = availability(on, code)
    }

    companion object {
        /** 返回码见 IHuangerShell.setUhidInput;null 为调用抛错,0 为旧助手没有这个方法。 */
        fun availability(on: Boolean, code: Int?): UhidInputAvailability = when (code) {
            1 -> UhidInputAvailability.On
            2 -> UhidInputAvailability.Off
            3 -> UhidInputAvailability.UnsupportedSdk
            4 -> UhidInputAvailability.NotShell
            5 -> UhidInputAvailability.NoDevice
            6 -> UhidInputAvailability.Denied
            0, null -> if (on) UhidInputAvailability.OldHelper else UhidInputAvailability.Off
            else -> if (on) UhidInputAvailability.Denied else UhidInputAvailability.Off
        }
    }
}

class UhidInputSync(private val hub: HelperHub, private val enabled: Flow<Boolean>) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sender = UhidInputSender<IHuangerShell> { shell, on ->
        runCatching { shell.setUhidInput(on) }
            .onFailure { Log.w(TAG, "cannot hand the UHID input switch to the helper", it) }
            .getOrNull()
    }
    val state: StateFlow<UhidInputAvailability> get() = sender.state

    fun start() {
        scope.launch { combine(hub.shell, enabled, ::Pair).collect { (shell, on) -> sender.update(shell, on) } }
    }

    private companion object { const val TAG = "HuangerUhid" }
}
