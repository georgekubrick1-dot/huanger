package ai.xianhuang.agent.cap.phone.ime

import android.accessibilityservice.InputMethod
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.annotation.RequiresApi
import ai.xianhuang.agent.cap.phone.a11y.ScreenAccessibility
import ai.xianhuang.agent.core.uistate.ImeSwitch
import ai.xianhuang.agent.core.uistate.ImeTyping
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 输入法通道的安卓一侧(判断和写入步骤在 [ImeTyping]、[ImeSwitch]):
 * 安卓 13 起用无障碍服务自带的输入法能力;安卓 11、12 临时切到「晃儿代打」([HuangerTypingIme]),打完切回。
 * 只在晃儿代打的这一下用;记下的只有用户原来用的是哪个输入法(id),不记任何字。
 */
object ImeChannel {
    private const val TAG = "ImeChannel"
    private const val PREFS = "ime_channel"
    private const val KEY_ORIGINAL = "original_ime"
    private const val KEY_GUIDED = "guided"
    private const val LINK_WAIT_MS = 2_000L
    private const val SWITCH_WAIT_MS = 1_500L
    private const val SETTLE_MS = 250L
    private const val POLL_MS = 50L
    /** 读回框里字的长度上限(前后各这么多);够一个搜索框、一段聊天草稿。 */
    private const val READ_MAX = 10_000

    private val active = AtomicBoolean(false)

    /** 代打会话开着:「晃儿代打」被叫起来时据此知道是晃儿在打。 */
    fun sessionActive(): Boolean = active.get()

    fun ownId(context: Context): String = ComponentName(context, HuangerTypingIme::class.java).flattenToShortString()

    /** 包里带着「晃儿代打」(商店包的清单去掉了它)。 */
    @Suppress("DEPRECATION")
    fun declared(context: Context): Boolean = runCatching {
        context.packageManager.getServiceInfo(ComponentName(context, HuangerTypingIme::class.java), 0)
        true
    }.getOrDefault(false)

    private fun enabledIds(context: Context): List<String> = runCatching {
        context.getSystemService(InputMethodManager::class.java).enabledInputMethodList.map { it.id }
    }.getOrDefault(emptyList())

    private fun currentId(context: Context): String? =
        runCatching { Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) }.getOrNull()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun savedOriginal(context: Context): String? = prefs(context).getString(KEY_ORIGINAL, null)

    fun clearSaved(context: Context) { prefs(context).edit().remove(KEY_ORIGINAL).commit() }

    /** 第一次遇到「晃儿代打」没启用:返回 true 并记下,之后为 false。 */
    private fun firstGuide(context: Context): Boolean {
        val p = prefs(context)
        if (p.getBoolean(KEY_GUIDED, false)) return false
        p.edit().putBoolean(KEY_GUIDED, true).apply()
        return true
    }

    private fun isPassword(info: EditorInfo?): Boolean {
        val t = info?.inputType ?: return false
        val cls = t and InputType.TYPE_MASK_CLASS
        val variation = t and InputType.TYPE_MASK_VARIATION
        return (cls == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )) || (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    /**
     * 往 [expectedPackage] 里拿着输入焦点的框写 [text]。[beforeWrite] 在真正交出字之前调(任务停了、目标变了就抛出,不写)。
     * [onTarget]:系统输入法此刻服务的是晃儿正操作的那块屏、目标窗口;不是就整条不走(见 [ImeTyping.route]),读、写之前也再核对。
     * 编辑器的任何信息(包名、类型、框里的字)都只在这一下拿来比对,不记日志、不存、不上报。
     */
    fun type(
        context: Context, expectedPackage: String, text: String, replace: Boolean, check: Boolean,
        onTarget: () -> Boolean, beforeWrite: () -> Unit,
    ): ImeTyping.Attempt {
        val serves = onTarget()
        val a11yIme = if (serves && Build.VERSION.SDK_INT >= ImeTyping.A11Y_IME_SDK) ScreenAccessibility.inputMethod() else null
        val ours = ownId(context)
        val route = ImeTyping.route(Build.VERSION.SDK_INT, a11yIme != null, declared(context), serves && ours in enabledIds(context), serves)
        Log.i(TAG, "route=$route check=$check")
        return when (route) {
            ImeTyping.Route.A11Y -> {
                val link = A11yLink(a11yIme!!, onTarget, beforeWrite)
                ImeTyping.Attempt(route, ImeTyping.write(link, expectedPackage, text, replace, check))
            }
            ImeTyping.Route.SWITCH -> {
                // 只核对时不为读回去切输入法
                if (check) return ImeTyping.Attempt(route, ImeTyping.Outcome.Unread)
                val outcome = ImeSwitch.run(SwitchPort(context), ours, ImeTyping.Outcome.NoEditor as ImeTyping.Outcome) { link ->
                    ImeTyping.write(GuardedLink(link, onTarget, beforeWrite), expectedPackage, text, replace)
                }
                ImeTyping.Attempt(route, outcome)
            }
            ImeTyping.Route.NOT_ENABLED -> ImeTyping.Attempt(route, null, guideFirst = firstGuide(context))
            ImeTyping.Route.UNAVAILABLE -> ImeTyping.Attempt(route, null)
        }
    }

    /** 无障碍连上时:上次切到「晃儿代打」没切回的,切回去。代打会话开着时不动。 */
    fun recover(context: Context) {
        if (active.get() || Build.VERSION.SDK_INT < ImeTyping.SWITCH_SDK) return
        if (savedOriginal(context) == null) return
        runCatching { ImeSwitch.recover(SwitchPort(context), ownId(context)) }
            .onFailure { Log.w(TAG, "recover failed: ${it.javaClass.simpleName}") }
    }

    /** 交出字之前先过 [beforeWrite]。 */
    private class GuardedLink(
        private val link: ImeTyping.EditorLink, private val target: () -> Boolean, private val beforeWrite: () -> Unit,
    ) : ImeTyping.EditorLink by link {
        override fun onTarget(): Boolean = target()
        override fun commit(text: String): Boolean { beforeWrite(); return link.commit(text) }
    }

    @RequiresApi(33)
    private class A11yLink(private val im: InputMethod, private val target: () -> Boolean, private val beforeWrite: () -> Unit) : ImeTyping.EditorLink {
        override fun onTarget(): Boolean = target()
        private val ic get() = im.currentInputConnection.takeIf { im.currentInputStarted }
        override val packageName: String? get() = im.currentInputEditorInfo?.takeIf { im.currentInputStarted }?.packageName
        override val password: Boolean get() = isPassword(im.currentInputEditorInfo)
        override fun read(): ImeTyping.Surrounding? = ic?.getSurroundingText(READ_MAX, READ_MAX, 0)?.let {
            ImeTyping.Surrounding(it.text.toString(), it.offset + it.selectionStart, it.offset + it.selectionEnd, it.offset)
        }
        override fun select(start: Int, end: Int): Boolean = ic?.setSelection(start, end) != null
        override fun selectAll(): Boolean = ic?.performContextMenuAction(android.R.id.selectAll) != null
        override fun commit(text: String): Boolean {
            val c = ic ?: return false
            beforeWrite()
            c.commitText(text, 1, null)
            return true
        }
        override fun settle() = Thread.sleep(SETTLE_MS)
    }

    /** 「晃儿代打」自己的输入连接。 */
    private class ImsLink(private val ime: HuangerTypingIme) : ImeTyping.EditorLink {
        private val ic: InputConnection? get() = ime.currentInputConnection.takeIf { ime.currentInputStarted }
        override val packageName: String? get() = ime.currentInputEditorInfo?.takeIf { ime.currentInputStarted }?.packageName
        override val password: Boolean get() = isPassword(ime.currentInputEditorInfo)
        /** 由 [GuardedLink] 换成真正的核对;单独用时一律不认。 */
        override fun onTarget(): Boolean = false
        override fun read(): ImeTyping.Surrounding? {
            val c = ic ?: return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                c.getSurroundingText(READ_MAX, READ_MAX, 0)?.let {
                    return ImeTyping.Surrounding(it.text.toString(), it.offset + it.selectionStart, it.offset + it.selectionEnd, it.offset)
                }
            }
            val before = c.getTextBeforeCursor(READ_MAX, 0)?.toString() ?: return null
            val selected = c.getSelectedText(0)?.toString().orEmpty()
            val after = c.getTextAfterCursor(READ_MAX, 0)?.toString() ?: return null
            if (before.length >= READ_MAX) return null
            return ImeTyping.Surrounding(before + selected + after, before.length, before.length + selected.length, 0)
        }
        override fun select(start: Int, end: Int): Boolean = ic?.setSelection(start, end) == true
        override fun selectAll(): Boolean = ic?.performContextMenuAction(android.R.id.selectAll) == true
        override fun commit(text: String): Boolean = ic?.commitText(text, 1) == true
        override fun settle() = Thread.sleep(SETTLE_MS)
    }

    private class SwitchPort(private val context: Context) : ImeSwitch.Port {
        override fun current(): String? = currentId(context)
        override fun enabled(): List<String> = enabledIds(context)
        override fun switchTo(id: String): Boolean = ScreenAccessibility.switchInputMethod(id)
        override fun awaitCurrent(id: String): Boolean {
            val deadline = SystemClock.uptimeMillis() + SWITCH_WAIT_MS
            while (true) {
                if (currentId(context) == id) return true
                if (SystemClock.uptimeMillis() >= deadline) return false
                Thread.sleep(POLL_MS)
            }
        }
        override fun awaitLink(): ImeTyping.EditorLink? {
            val deadline = SystemClock.uptimeMillis() + LINK_WAIT_MS
            while (true) {
                val ime = HuangerTypingIme.current
                if (ime != null && ime.currentInputStarted && ime.currentInputConnection != null) return ImsLink(ime)
                if (SystemClock.uptimeMillis() >= deadline) return null
                Thread.sleep(POLL_MS)
            }
        }
        override fun saved(): String? = savedOriginal(context)
        override fun save(id: String) { prefs(context).edit().putString(KEY_ORIGINAL, id).commit() }
        override fun clear() = clearSaved(context)
        override fun session(on: Boolean) = active.set(on)
    }
}
