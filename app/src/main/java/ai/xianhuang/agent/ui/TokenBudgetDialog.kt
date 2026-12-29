package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.usage.TokenBudgetLimits
import ai.xianhuang.agent.ui.components.RadioRow
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.text.NumberFormat

/** 上限显示完整的数(带千分位),不用紧凑写法,免得把上限四舍五入成另一个数。 */
internal fun tokenBudgetNumber(value: Long): String = NumberFormat.getIntegerInstance().format(value)

/** 自己填的上限输入框里只留数字,最多 9 位(上限 [TokenBudgetLimits.MAX] 是 9 位数)。 */
internal fun tokenBudgetInput(raw: String): String = raw.filter(Char::isDigit).take(9)

/**
 * 每任务和每个服务商每天的 Token 上限共用的选择框:不限、几个现成的数,或范围内自己填的整数。
 * 主动能力的每日预算没有「不限」([unlimited] 为 false),预设档位另给([presets])。
 */
@Composable
internal fun TokenBudgetDialog(
    title: String,
    description: String,
    current: Long?,
    custom: String,
    onCustom: (String) -> Unit,
    onPick: (Long?) -> Unit,
    onDismiss: () -> Unit,
    saveError: String? = null,
    presets: List<Long> = TokenBudgetLimits.PRESETS,
    unlimited: Boolean = true,
) {
    val customValue = custom.toLongOrNull()?.takeIf(TokenBudgetLimits::valid)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(description, Modifier.padding(bottom = 8.dp))
                if (unlimited) RadioRow(
                    stringResource(R.string.settings_token_budget_unlimited),
                    selected = current == null, onClick = { onPick(null) }, first = true,
                )
                presets.forEachIndexed { i, n ->
                    RadioRow(tokenBudgetNumber(n), selected = current == n, onClick = { onPick(n) }, first = !unlimited && i == 0)
                }
                OutlinedTextField(
                    value = custom, onValueChange = { onCustom(tokenBudgetInput(it)) }, singleLine = true,
                    label = { Text(stringResource(R.string.settings_token_budget_custom)) },
                    isError = custom.isNotEmpty() && customValue == null,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                if (custom.isNotEmpty() && customValue == null) {
                    Text(
                        stringResource(R.string.settings_token_budget_invalid,
                            tokenBudgetNumber(TokenBudgetLimits.MIN), tokenBudgetNumber(TokenBudgetLimits.MAX)),
                        Modifier.padding(top = 4.dp),
                    )
                }
                saveError?.let { Text(it, Modifier.padding(top = 4.dp), color = HuangerTheme.colors.bad) }
            }
        },
        confirmButton = {
            TextButton(onClick = { customValue?.let(onPick) }, enabled = customValue != null) {
                Text(stringResource(R.string.settings_step_limit_custom_apply))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
