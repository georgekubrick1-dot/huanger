package ai.xianhuang.agent.cap.phone.ime

import android.inputmethodservice.InputMethodService
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import ai.xianhuang.agent.R

/**
 * 「晃儿代打」:安卓 11、12 上晃儿替用户往打不进的输入框里打字时临时切到的输入法(见 [ImeChannel]、
 * docs/decisions/0067-打不进的输入框走输入法通道.md)。安卓 13 起用无障碍自带的输入法能力,用不到它。
 *
 * - 只在晃儿代打的这一下工作:[ImeChannel] 开了代打会话才把输入连接交出去;不处理按键、不读、不记用户自己打的字。
 * - 没有代打会话却被叫起来(进程被杀没来得及切回、用户自己在设置里选了它):马上切回记下的原输入法;
 *   切不回就露出一行说明和「换输入法」按钮,不让用户没有键盘可用。
 */
class HuangerTypingIme : InputMethodService() {

    override fun onCreate() {
        super.onCreate()
        current = this
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        if (!ImeChannel.sessionActive()) leave()
    }

    /** 代打时不弹任何界面;只有切不回原输入法时才露出说明。 */
    override fun onEvaluateInputViewShown(): Boolean = stuck && !ImeChannel.sessionActive()

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreateInputView(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val pad = (12 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
        addView(TextView(context).apply { setText(R.string.ime_not_a_keyboard) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(Button(context).apply {
            setText(R.string.ime_switch_keyboard)
            setOnClickListener {
                runCatching { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
            }
        })
    }

    @Volatile private var stuck = false

    /** 没有代打会话:回到记下的原输入法(没有记录就回上一个)。 */
    private fun leave() {
        val back = ImeChannel.savedOriginal(this)
        val switched = runCatching {
            when {
                back != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> { switchInputMethod(back); true }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> switchToPreviousInputMethod()
                else -> false
            }
        }.getOrDefault(false)
        stuck = !switched
        Log.i(TAG, "started without a typing session: switched back=$switched")
        if (switched) ImeChannel.clearSaved(this)
    }

    companion object {
        private const val TAG = "HuangerTypingIme"

        /** 系统当前绑着的实例;没被切到时为 null。 */
        @Volatile var current: HuangerTypingIme? = null
            private set
    }
}
