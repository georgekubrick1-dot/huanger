package ai.xianhuang.agent.ui.xh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Canvas

/**
 * 无设计稿页面里的表单小件,规格取自组件库:
 * 单选/多选按 DecisionCard(4448:1540)的选项(16dp、0.8 描边 text/tertiary,选中品牌橙);
 * 输入框按 FormRow(4536:7094)的 04 正文 13 与 text/tertiary 占位。
 */
@Composable
fun XhRadioMark(selected: Boolean, enabled: Boolean = true) {
    val t = XhTokens.current
    Box(
        Modifier.alpha(if (enabled) 1f else 0.48f).size(16.dp)
            .border(0.8.dp, if (selected) t.brand else t.textTertiary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.size(6.dp).background(t.brand, CircleShape))
    }
}

@Composable
fun XhCheckMark(checked: Boolean, enabled: Boolean = true) {
    val t = XhTokens.current
    val shape = RoundedCornerShape(4.dp)
    Box(
        Modifier.alpha(if (enabled) 1f else 0.48f).size(16.dp)
            .then(if (checked) Modifier.background(t.brand, shape) else Modifier.border(0.8.dp, t.textTertiary, shape)),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Canvas(Modifier.size(10.dp)) {
            val p = Path().apply {
                moveTo(size.width * 0.12f, size.height * 0.52f)
                lineTo(size.width * 0.42f, size.height * 0.8f)
                lineTo(size.width * 0.9f, size.height * 0.2f)
            }
            drawPath(p, androidx.compose.ui.graphics.Color.White, style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** 多选行:16dp 勾选框 + 13 正文,整行可点。 */
@Composable
fun XhCheckRow(title: String, checked: Boolean, onChecked: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val t = XhTokens.current
    Row(
        modifier.fillMaxWidth().heightIn(min = 44.dp)
            .toggleable(checked, role = Role.Checkbox, onValueChange = onChecked),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        XhCheckMark(checked)
        Text(title, style = XhType.Body13, color = t.textPrimary)
    }
}

/**
 * 弹窗、卡片外的独立输入框:上方 12 Bold 字段名,下面 44 高、r8、1px border 的输入区,
 * 13 正文,占位 text/tertiary。[minLines] > 1 时为多行。
 */
@Composable
fun XhField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String = "",
    minLines: Int = 1,
    isError: Boolean = false,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    /** 输入框底色;页面上与同页分组卡同色(传 GroupCard 的底色),弹窗里默认 card。 */
    container: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
) {
    val t = XhTokens.current
    val shape = XhRadius.ButtonShape
    Column(modifier.fillMaxWidth()) {
        if (label != null) Text(label, Modifier.padding(bottom = 6.dp), style = XhType.Section, color = t.textSecondary)
        Box(
            Modifier.fillMaxWidth().heightIn(min = if (minLines > 1) (20 * minLines + 24).dp else 44.dp)
                .background(if (container == androidx.compose.ui.graphics.Color.Unspecified) t.card else container, shape)
                .border(1.dp, if (isError) t.badgeRed else t.border, shape)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            contentAlignment = if (minLines > 1) Alignment.TopStart else Alignment.CenterStart,
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, style = XhType.Body13, color = t.textTertiary)
            BasicTextField(
                value, onChange, Modifier.fillMaxWidth(),
                singleLine = minLines == 1, minLines = minLines,
                textStyle = XhType.Body13.copy(color = t.textPrimary),
                cursorBrush = SolidColor(t.brand),
                keyboardOptions = keyboard,
                visualTransformation = visualTransformation,
            )
        }
    }
}
