package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.components.XhLinearProgress
import ai.xianhuang.agent.core.action.SafetyUnlocks
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 三项解除限制里的一项(0.7.1.2 起各自挪到任务运行 / 安全中心 / 允许闲晃改自己的设置,独立的解除限制页已删)。 */
enum class UnlockItem { System, Secrets, OwnApp;

    fun of(u: SafetyUnlocks): Boolean = when (this) { System -> u.systemSettings; Secrets -> u.secrets; OwnApp -> u.ownApp }
    fun set(u: SafetyUnlocks, on: Boolean): SafetyUnlocks = when (this) {
        System -> u.copy(systemSettings = on); Secrets -> u.copy(secrets = on); OwnApp -> u.copy(ownApp = on)
    }
}

/** 解除限制规则(纯函数,单测见 SafetyUnlockRulesTest):开要看说明、长按、没有任务在跑;关随时一点就关。 */
object SafetyUnlockRules {
    /** 长按多久才生效。 */
    const val HOLD_MS = 1_500L

    fun canTurnOn(taskRunning: Boolean): Boolean = !taskRunning

    /** 拨开关:关直接生效(返回新值);开不直接生效(返回 null,由界面先打开风险说明)。 */
    fun toggle(current: SafetyUnlocks, item: UnlockItem, on: Boolean): SafetyUnlocks? = if (on) null else item.set(current, false)

    /** 长按满 [HOLD_MS]、此刻没有任务在跑才真的打开;否则不变。 */
    fun confirmHold(current: SafetyUnlocks, item: UnlockItem, heldMs: Long, taskRunning: Boolean): SafetyUnlocks =
        if (heldMs >= HOLD_MS && canTurnOn(taskRunning)) item.set(current, true) else current
}

/** 按住约 1.5 秒才算数的按钮:按着时进度条走,中途松手不算。 */
@Composable
fun HoldButton(modifier: Modifier = Modifier, enabled: Boolean = true, onHeld: (Long) -> Unit) {
    val scope = rememberCoroutineScope()
    var progress by remember { mutableFloatStateOf(0f) }
    var holding by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp)).background(HuangerTheme.colors.bad.copy(alpha = if (enabled) 0.15f else 0.05f))
                .testTag("unlock-hold")
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures(onPress = {
                        holding = true
                        val started = System.currentTimeMillis()
                        val ticker = scope.launch {
                            while (true) {
                                progress = ((System.currentTimeMillis() - started).toFloat() / SafetyUnlockRules.HOLD_MS).coerceAtMost(1f)
                                if (progress >= 1f) { onHeld(System.currentTimeMillis() - started); break }
                                delay(16)
                            }
                        }
                        tryAwaitRelease()
                        ticker.cancel()
                        holding = false
                        progress = 0f
                    })
                },
            contentAlignment = Alignment.Center,
        ) { Text(stringResource(if (holding) R.string.unlock_hold_hint else R.string.unlock_hold), color = HuangerTheme.colors.bad) }
        XhLinearProgress({ progress }, Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}
