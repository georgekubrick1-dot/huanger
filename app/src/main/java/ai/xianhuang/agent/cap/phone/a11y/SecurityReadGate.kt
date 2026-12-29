package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.vault.SecretText
import ai.xianhuang.agent.core.vault.VaultChatRecipient
import ai.xianhuang.agent.core.vault.VaultFillTarget
import ai.xianhuang.agent.core.vault.VaultFillTargets
import ai.xianhuang.agent.core.vault.VaultKeypad
import java.util.concurrent.atomic.AtomicLong

/**
 * C-2 安全读屏 Fail-Closed 纯函数契约 (Branch C 独占，不修改 AndroidDispatchBoundary.kt / InputFocusKey 签名):
 * 窗口读屏被预算截断 (r.cut == true) 时，绝不把截断后的空 entries 当作“整窗不可读(opaque)”，
 * 必须返回 false，让调用方 inputFocusIdentity -> dispatch_input_focus_unknown / somethingHoldsInputFocus -> NO_FOCUS (DENY)。
 */
internal fun opaqueUnlessCut(r: ScreenRead): Boolean = !r.cut && r.entries.isEmpty()

/**
 * C-2 安全读屏 Fail-Closed 门禁与慢机观测埋点。
 */
internal object SecurityReadGate {
    /** M1 慢机可用性观测埋点名: needsUserWindow / needsUser 因 r.cut==true 保守留在用户屏的触发计数。 */
    const val EVENT_NEEDS_USER_CUT = "needsUser_cut_left_on_user_screen"

    const val VAULT_NO_FIELD = "vault_no_field"
    const val VAULT_KEYPAD_UNREADABLE = "vault_keypad_unreadable"

    private val needsUserCutCounter = AtomicLong(0L)

    fun needsUserCutCount(): Long = needsUserCutCounter.get()

    internal fun resetNeedsUserCutCountForTest() {
        needsUserCutCounter.set(0L)
    }

    /**
     * needsUserWindow (L2307) Fail-Closed 判定:
     * r.cut == true 时绝不拉入后台虚拟屏，必须返回 true (留在用户屏) 并记埋点。
     */
    fun needsUserWindow(r: ScreenRead, onCut: (count: Long) -> Unit = {}): Boolean {
        if (r.cut) {
            onCut(needsUserCutCounter.incrementAndGet())
            return true
        }
        return r.passwordField
    }

    /**
     * needsUser (L2447) 截断检测:
     * r?.cut == true 时立即返回 true (留在用户屏，BLOCK 拉取) 并记埋点。
     */
    fun needsUserCut(r: ScreenRead?, onCut: (count: Long) -> Unit = {}): Boolean {
        if (r?.cut == true) {
            onCut(needsUserCutCounter.incrementAndGet())
            return true
        }
        return false
    }

    /**
     * fillSecret (L982 / L983 / L995) Fail-Closed 读屏协调器:
     * - L982 密码框搜索读屏截断 -> ActionResult.Failed(VAULT_NO_FIELD)，零 unlock / setText / touch;
     * - L983 数字键盘读屏截断 -> ActionResult.Failed(VAULT_KEYPAD_UNREADABLE)，零 unlock / setText / touch;
     * - L995 聊天框收件人读屏截断 -> ActionResult.Failed(VAULT_NO_FIELD)，绝不带 recipient=null 调用 unlock(target)。
     */
    suspend fun <F> prepareFillSecret(
        knownField: F?,
        readFieldScreen: suspend () -> ScreenRead,
        extractSinglePasswordField: (ScreenRead) -> F?,
        readKeypadScreen: suspend () -> ScreenRead,
        isProtected: suspend () -> Boolean,
        screenHeight: Int,
        resolveTarget: (field: F?, keypad: Map<Char, Pair<Int, Int>>?) -> VaultFillTarget?,
        readChatScreen: suspend () -> ScreenRead,
        unlock: suspend (VaultFillTarget) -> SecretText?,
        performFill: suspend (field: F?, keypad: Map<Char, Pair<Int, Int>>?, secret: SecretText) -> ActionResult,
    ): ActionResult {
        val field: F? = knownField ?: run {
            val r = readFieldScreen()
            if (r.cut) return ActionResult.Failed(VAULT_NO_FIELD)
            extractSinglePasswordField(r)
        }
        val keypad: Map<Char, Pair<Int, Int>>? = if (field == null) {
            val r = readKeypadScreen()
            if (r.cut) return ActionResult.Failed(VAULT_KEYPAD_UNREADABLE)
            val found = VaultKeypad.find(r.entries.map { it.element }, screenHeight)
            if (found == null) {
                val someKeys = r.entries.count { Regex("^[0-9]$").matches(it.element.name.trim()) }
                return ActionResult.Failed(if (someKeys > 0 || isProtected()) VAULT_KEYPAD_UNREADABLE else VAULT_NO_FIELD)
            }
            found
        } else null

        var target = resolveTarget(field, keypad) ?: return ActionResult.Failed(VAULT_NO_FIELD)
        if (VaultFillTargets.chatField(target)) {
            val chatRead = readChatScreen()
            if (chatRead.cut) return ActionResult.Failed(VAULT_NO_FIELD)
            target = target.copy(
                recipient = runCatching {
                    VaultChatRecipient.read(chatRead.entries.map { it.element }, screenHeight)
                }.getOrNull(),
            )
        }
        val secret = unlock(target) ?: return ActionResult.Failed("not_authorized")
        return performFill(field, keypad, secret)
    }
}
