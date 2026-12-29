package ai.xianhuang.agent.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.toPath
import ai.xianhuang.agent.ui.xh.XhTokens

/** 闲晃/图标/抽屉/backstage-28(电脑)，Figma 4779:25734 / 4779:25740 原始 SVG；后台屏与连接电脑页使用，内描边转中心线。 */
@Composable
internal fun BackstageIcon() {
    val t = XhTokens.current
    Canvas(Modifier.size(28.dp)) {
        scale(size.width / 28f, size.height / 28f, pivot = Offset.Zero) {
            val stroke = Stroke(1.50038f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawRoundRect(t.iconInk, Offset(5.49785f, 7.49823f), Size(12.003f, 8.50215f), CornerRadius(.75019f), style = stroke)
            val base = Path().apply {
                moveTo(8.99874f, 21.2517f); lineTo(12.9997f, 21.2517f)
                moveTo(11.4994f, 17.0006f); lineTo(11.4994f, 21.2517f)
            }
            drawPath(base, t.iconInk, style = stroke)
            drawRoundRect(t.brand, Offset(18.50109f, 12.49949f), Size(4.00101f, 8.00202f), CornerRadius(.50013f), style = stroke)
        }
    }
}

/** Figma check-16 5567:15179 / 5567:15182，状态语义染色，不改变路径。 */
@Composable
internal fun SetupCheckIcon() {
    val t = XhTokens.current
    XhIcon16Image(XhIcon16.Check, color = t.successText)
}

/** 图标库 16 线性图标(1 描边、圆头圆角),路径照 Figma 导出的 SVG。 */
internal enum class XhIcon16(val path: String, val viewBox: Float = 16f, val stroke: Float = 1f) {
    /** 闲晃/图标/通用/plus-16 4460:2704 / 4541:6211 */
    Plus("M8 3V13M3 8H13"),
    /** 闲晃/图标/通用/close-16 5567:15193 / 5567:15196 */
    Close("M4.5 4.5L11.5 11.5M11.5 4.5L4.5 11.5"),
    /** 闲晃/图标/通用/check-16 5567:15179 / 5567:15182 */
    Check("M3.5 8.4L6.5 11.4L12.5 5"),
    /** 闲晃/图标/通用/chevron-right-16 4460:2719 / 4541:6227 */
    Chevron("M6 4L10 8L6 12"),
    /** 闲晃/图标/个人主页/message-16(导出画板 18,描边 0.9) */
    Message("M4.5 3.25H11.5C11.7652 3.25 12.0196 3.35536 12.2071 3.54289C12.3946 3.73043 12.5 3.98478 12.5 4.25V9.25C12.5 9.51522 12.3946 9.76957 12.2071 9.95711C12.0196 10.1446 11.7652 10.25 11.5 10.25H7L4 12.75V10.25H3.5V4.25C3.5 3.98478 3.60536 3.73043 3.79289 3.54289C3.98043 3.35536 4.23478 3.25 4.5 3.25Z M5.5 5.75H10.5M5.5 7.75H9", viewBox = 18f, stroke = 0.9f),
    /** 闲晃/图标/个人主页/edit-profile-16(描边 1.05) */
    EditProfile("M12.6667 6.13341L6.48337 12.3167L3.33337 12.6667L3.91671 9.75008L10.1 3.56675M3.33337 12.6667L5.72504 12.0834M10.1 3.56675L11.2667 2.40008C11.5778 2.08897 11.8889 2.08897 12.2 2.40008L13.8334 4.03341C14.1445 4.34453 14.1445 4.65564 13.8334 4.96675L12.6667 6.13341M10.1 3.56675L12.6667 6.13341M8.58337 13.2501H13.8334", stroke = 1.05f),
    ;
    internal val parsed: Path by lazy { androidx.compose.ui.graphics.vector.PathParser().parsePathString(path).toPath() }
}

/** 画一个 16 图标;[color] 默认图标库主体色 icon ink。 */
@Composable
internal fun XhIcon16Image(icon: XhIcon16, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 16.dp, color: androidx.compose.ui.graphics.Color? = null) {
    val ink = color ?: XhTokens.current.iconInk
    Canvas(modifier.size(size)) {
        scale(this.size.width / icon.viewBox, this.size.height / icon.viewBox, pivot = Offset.Zero) {
            drawPath(icon.parsed, ink, style = Stroke(icon.stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** SearchField 4545:8070 自带放大镜(4448:917),浅 #C0C0C0 / 深 #656565 = text/disabled。 */
@Composable
internal fun SearchFieldIcon() {
    val t = XhTokens.current
    Canvas(Modifier.size(16.dp)) {
        scale(size.width / 17f, size.height / 17f, pivot = Offset.Zero) {
            val stroke = Stroke(1.89701f, cap = StrokeCap.Round)
            drawCircle(t.textDisabled, 5.61807f, Offset(6.56658f, 6.56658f), style = stroke)
            drawLine(t.textDisabled, Offset(10.9444f, 10.2147f), Offset(16.0517f, 15.3221f), 1.89701f, cap = StrokeCap.Round)
        }
    }
}

/** SearchField「清除输入 / 8px」4448:921:16 框里 8×8 的叉,1.5 描边,icon ink。 */
@Composable
internal fun SearchFieldClearIcon() {
    val t = XhTokens.current
    Canvas(Modifier.size(16.dp)) {
        scale(size.width / 16f, size.height / 16f, pivot = Offset.Zero) {
            drawLine(t.iconInk, Offset(4f, 4f), Offset(12f, 12f), 1.5f, cap = StrokeCap.Round)
            drawLine(t.iconInk, Offset(12f, 4f), Offset(4f, 12f), 1.5f, cap = StrokeCap.Round)
        }
    }
}

/** 闲晃/图标/抽屉/browser-28 4779:25709 / 4779:25715:圆 r8.25 + 竖椭圆(内描边 1.5 转中线 rx3.25 ry8.25) + 品牌橙横线。 */
@Composable
internal fun BrowserIcon28(modifier: Modifier = Modifier) {
    val t = XhTokens.current
    Canvas(modifier.size(28.dp)) {
        scale(size.width / 28f, size.height / 28f, pivot = Offset.Zero) {
            val s = Stroke(1.50038f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawCircle(t.iconInk, 8.25209f, Offset(14f, 13.9999f), style = s)
            drawOval(t.iconInk, Offset(14f - 3.25082f, 13.9999f - 8.25209f), Size(6.50164f, 16.50418f), style = s)
            drawLine(t.brand, Offset(4.99772f, 13.9999f), Offset(23.0023f, 13.9999f), 1.50038f, cap = StrokeCap.Round)
        }
    }
}

/** 闲晃/图标/资料行/favorites-28 的心形路径(1.5 描边);[tint] 给点赞态,强调弧线固定品牌橙。 */
@Composable
internal fun FavoritesIcon(modifier: Modifier = Modifier, tint: androidx.compose.ui.graphics.Color, size: androidx.compose.ui.unit.Dp = 28.dp) {
    val t = XhTokens.current
    val heart = androidx.compose.runtime.remember { androidx.compose.ui.graphics.vector.PathParser().parsePathString("M14 22.4988C14 22.4988 5.00116 16.4996 5.00116 10.5004C5.00116 8.01572 6.9859 6.00098 9.50058 6.00098C11.2404 6.00098 12.7502 6.97085 13.5001 8.38067C13.77 7.85074 14.18 7.4008 14.6999 7.08084C15.2198 6.76088 15.8398 6.5709 16.4997 6.5709C18.9844 6.5709 20.9991 8.58564 20.9991 11.0703C20.9991 17.0695 14 22.4988 14 22.4988Z").toPath() }
    val arc = androidx.compose.runtime.remember { androidx.compose.ui.graphics.vector.PathParser().parsePathString("M11.5003 12.5002C11.5003 12.5002 12.2003 11.0002 14.0003 11.0002C15.8003 11.0002 16.5003 12.5002 16.5003 12.5002").toPath() }
    Canvas(modifier.size(size)) {
        scale(this.size.width / 28f, this.size.height / 28f, pivot = Offset.Zero) {
            drawPath(heart, tint, style = Stroke(1.49981f, join = StrokeJoin.Round))
            drawPath(arc, t.brand, style = Stroke(1.19985f, cap = StrokeCap.Round))
        }
    }
}

/** 闲晃/图标/标签/phone-12 5546:25263 / 5546:25269。 */
@Composable
internal fun PhoneIcon12(tint: androidx.compose.ui.graphics.Color) {
    val t = XhTokens.current
    val body = androidx.compose.runtime.remember { androidx.compose.ui.graphics.vector.PathParser().parsePathString("M2.45003 1.79992L4.45003 1.41992L5.40003 3.79992L4.20003 4.77992C4.85003 6.09992 5.80003 7.09992 7.25003 7.81992L8.05003 6.61992L10.55 7.54992L10.38 9.59992C9.75003 10.4999 8.85003 10.6199 8.00003 10.3499C4.95003 9.54992 2.45003 6.99992 1.70003 3.94992C1.48003 2.89992 1.62003 2.11992 2.45003 1.79992Z M2.5 2.75L2.95 4.4").toPath() }
    val waves = androidx.compose.runtime.remember { androidx.compose.ui.graphics.vector.PathParser().parsePathString("M7.34998 1.2002L7.61998 2.6502 M8.55005 2.2998L9.55005 1.5498 M9.19995 3.4502L10.6 3.7202").toPath() }
    Canvas(Modifier.size(12.dp)) {
        scale(size.width / 12f, size.height / 12f, pivot = Offset.Zero) {
            drawPath(body, tint, style = Stroke(0.585f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(waves, t.brand, style = Stroke(0.75f, cap = StrokeCap.Round))
        }
    }
}
