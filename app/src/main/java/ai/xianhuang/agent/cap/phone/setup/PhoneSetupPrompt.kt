package ai.xianhuang.agent.cap.phone.setup

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 任务要用手机、内置助手却没在运行时举一下手:对话页在任务卡片下面放一行「去设置」。
 * 网页、文件类任务不会碰到这里。由 [ai.xianhuang.agent.cap.phone.PhoneServices] 建一份,任务与对话页共用。
 */
class PhoneSetupPrompt(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _needed = MutableStateFlow(false)
    val needed: StateFlow<Boolean> = _needed.asStateFlow()

    fun request() {
        _needed.value = true
    }

    fun clear() {
        _needed.value = false
    }

    /** 首次打开时自动进引导;看过(完成或点了「稍后」)就不再自动进。 */
    fun guideSeen(): Boolean = prefs.getBoolean(SEEN, false)

    fun markGuideSeen() {
        prefs.edit().putBoolean(SEEN, true).apply()
    }

    private val _closes = MutableStateFlow(0)
    /** 引导页关掉(回到对话)的次数:等开通的任务看它变了就马上复查,没开通完出询问卡(0.7.2.12)。 */
    val closes: StateFlow<Int> = _closes.asStateFlow()

    fun closed() {
        _closes.value += 1
    }

    private companion object {
        const val PREFS = "phone_setup"
        const val SEEN = "guide_seen"
    }
}
