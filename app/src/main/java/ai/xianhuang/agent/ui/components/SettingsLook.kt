package ai.xianhuang.agent.ui.components

import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.LocalHuangerColors
import ai.xianhuang.agent.ui.xh.XhTokens
import ai.xianhuang.agent.ui.xh.withXh
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 设置页和它的各级下级页共用的外观(0.7.1.2):
 * - 配色统一用 Figma Tokens(页面底 bg/page、分组卡 drawer/card),下级页和设置首页一致;
 * - 行与行之间不画分隔线,分组靠卡片区分;
 * - 行首图标统一成「主体墨色 + 一笔品牌橙点缀」的线性图标([AccentIcon])。
 * 字号沿用共享组件的正文字阶(15.5 / 13),首页和下级页一样大。
 */
data class SettingsLook(val hairlines: Boolean = false, val accentIcons: Boolean = true)

/** 设置页里行副标题、页底说明的字阶(0.7.1.2 用户:小字小一点、再灰一点)。 */
val SettingsSubStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
val SettingsNoteStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.5.sp, lineHeight = 16.sp)

/** 小字的颜色:ink3 再往底色压一点灰。 */
@Composable
fun settingsSubColor(): androidx.compose.ui.graphics.Color = HuangerTheme.colors.ink3.copy(alpha = 0.72f)

val LocalSettingsLook = staticCompositionLocalOf<SettingsLook?> { null }

/** 把 [content] 按设置页外观画:换 Tokens 配色、去分隔线、行首图标带橙色点缀。 */
@Composable
fun SettingsLookScope(content: @Composable () -> Unit) {
    val base = HuangerTheme.colors
    val colors = base.withXh(if (base.isDark) XhTokens.Dark else XhTokens.Light)
    CompositionLocalProvider(
        LocalHuangerColors provides colors,
        LocalSettingsLook provides SettingsLook(),
        LocalContentColor provides colors.ink,
        content = content,
    )
}

/** 一个图标的两部分路径(24 视窗):主体用墨色,点缀用品牌橙。 */
private class AccentGlyph(ink: List<String>, brand: List<String>) {
    val ink: List<Path> = ink.map { PathParser().parsePathString(it).toPath() }
    val brand: List<Path> = brand.map { PathParser().parsePathString(it).toPath() }
}

/** 按 [ImageVector.name](HuangerIcons 里的名字)找带点缀的画法;路径和 HuangerIcons 同源,只是拆成主体和点缀。 */
private object AccentGlyphs {
    private fun g(ink: List<String>, brand: List<String>) = AccentGlyph(ink, brand)
    val all: Map<String, AccentGlyph> by lazy {
        mapOf(
            "speaker" to g(listOf("M4.2 9.6 h3.6 l4.8 -3.6 v12 l-4.8 -3.6 h-3.6 z"), listOf("M16 9 a4 4 0 0 1 0 6", "M18.6 6.6 a7.5 7.5 0 0 1 0 10.8")),
            "mute" to g(listOf("M4.2 9.6 h3.6 l4.8 -3.6 v12 l-4.8 -3.6 h-3.6 z"), listOf("M16.8 9.6 l4.8 4.8 M21.6 9.6 l-4.8 4.8")),
            "message" to g(listOf("M21 12 a8 8 0 0 1 -11.6 7.1 L4 20 l1 -4.6 A8 8 0 1 1 21 12 z"), listOf("M9 12 h6")),
            "chats" to g(
                listOf("M9.5 5 C5.9 5 3 7.4 3 10.4 c0 1.7 0.9 3.2 2.4 4.2 L5 17 l2.6 -1.4 c0.6 0.2 1.2 0.3 1.9 0.3"),
                listOf("M21 14.5 c0 -2.6 -2.5 -4.7 -5.6 -4.7 s-5.6 2.1 -5.6 4.7 s2.5 4.7 5.6 4.7 c0.6 0 1.2 -0.1 1.7 -0.2 L19.5 20 l-0.4 -2 c1.2 -0.9 1.9 -2.1 1.9 -3.5 z"),
            ),
            "bell" to g(listOf("M18 16 V11 a6 6 0 1 0 -12 0 v5 l-2 2 h16 z"), listOf("M10 20.5 a2 2 0 0 0 4 0")),
            "alarm" to g(listOf("M5 13 a7 7 0 1 0 14 0 a7 7 0 1 0 -14 0", "M5 4 L2.5 6.5 M19 4 l2.5 2.5"), listOf("M12 10 v3 l2 1.5")),
            "link" to g(
                listOf("M10 14 a4.5 4.5 0 0 0 6.4 0 l3 -3 a4.5 4.5 0 0 0 -6.4 -6.4 L12 5.6"),
                listOf("M14 10 a4.5 4.5 0 0 0 -6.4 0 l-3 3 a4.5 4.5 0 0 0 6.4 6.4 l1 -1"),
            ),
            "lock" to g(
                listOf("M7.5 10.5 h9 a2 2 0 0 1 2 2 v5 a2 2 0 0 1 -2 2 h-9 a2 2 0 0 1 -2 -2 v-5 a2 2 0 0 1 2 -2 z", "M8.5 10.5 V8 a3.5 3.5 0 0 1 7 0 v2.5"),
                listOf("M12 14 v2"),
            ),
            "key" to g(listOf("M4 15 a4 4 0 1 0 8 0 a4 4 0 1 0 -8 0", "M10.8 12.2 L20 3"), listOf("M17 6 l3 3 M14.5 8.5 l2 2")),
            "doc" to g(listOf("M14 3 H7 a2 2 0 0 0 -2 2 v14 a2 2 0 0 0 2 2 h10 a2 2 0 0 0 2 -2 V8 z", "M14 3 v5 h5"), listOf("M9 13 h6 M9 17 h4")),
            "book" to g(listOf("M5 4.5 h6 a2 2 0 0 1 2 2 V20 a1.5 1.5 0 0 0 -1.5 -1.5 H5 z", "M19 4.5 h-6 M19 4.5 v14 h-5.5"), listOf("M7.5 8.5 h3")),
            "wrench" to g(
                listOf("M14.7 6.3 a4 4 0 0 0 -5.4 5.4 L3.5 17.5 l3 3 l5.8 -5.8 a4 4 0 0 0 5.4 -5.4 l-2.6 2.6 l-2.4 -0.6 l-0.6 -2.4 z"),
                listOf("M15 20 h5"),
            ),
            "info" to g(listOf("M3 12 a9 9 0 1 0 18 0 a9 9 0 1 0 -18 0"), listOf("M12 11 v5.5 M12 7.8 v0.2")),
            "close" to g(listOf("M6 6 l12 12"), listOf("M18 6 L6 18")),
            "power" to g(listOf("M7 6.8 a7.5 7.5 0 1 0 10 0"), listOf("M12 3.5 v8")),
            "spark" to g(
                listOf("M12 3 l1.9 5.6 L19.5 10.5 L13.9 12.4 L12 18 l-1.9 -5.6 L4.5 10.5 l5.6 -1.9 z"),
                listOf("M19 17 l0.7 2 l2 0.7 l-2 0.7 L19 22.4 l-0.7 -2 l-2 -0.7 l2 -0.7 z"),
            ),
            "terminal" to g(
                listOf("M5.5 4 h13 a2.5 2.5 0 0 1 2.5 2.5 v11 a2.5 2.5 0 0 1 -2.5 2.5 h-13 a2.5 2.5 0 0 1 -2.5 -2.5 v-11 a2.5 2.5 0 0 1 2.5 -2.5 z", "M7 9 l3 3 l-3 3"),
                listOf("M13 15 h4"),
            ),
            "desktop" to g(
                listOf("M5 5 h14 a1.5 1.5 0 0 1 1.5 1.5 v8 a1.5 1.5 0 0 1 -1.5 1.5 H5 a1.5 1.5 0 0 1 -1.5 -1.5 v-8 A1.5 1.5 0 0 1 5 5 z"),
                listOf("M9 20 h6 M12 16 v4"),
            ),
            "screens" to g(
                listOf("M3.5 5.5 h13 a1.5 1.5 0 0 1 1.5 1.5 v7 a1.5 1.5 0 0 1 -1.5 1.5 h-13 a1.5 1.5 0 0 1 -1.5 -1.5 v-7 a1.5 1.5 0 0 1 1.5 -1.5 z", "M7.5 19 h9 M12 15.5 v3"),
                listOf("M19.5 8.5 h1 a1.5 1.5 0 0 1 1.5 1.5 v7 a1.5 1.5 0 0 1 -1.5 1.5 h-1"),
            ),
            "code" to g(listOf("M8 7 l-5 5 l5 5 M16 7 l5 5 l-5 5"), listOf("M13.5 5.5 l-3 13")),
            "trash" to g(listOf("M4 7 h16 M9 7 V4.5 h6 V7", "M6.5 7 l1 13 h9 l1 -13"), listOf("M10 11 v5.5 M14 11 v5.5")),
            "hand" to g(
                listOf(
                    "M8.4 12 V5.4 a1.44 1.44 0 0 1 2.88 0 V10.8 m0 -5.4 v-1.2 a1.44 1.44 0 0 1 2.88 0 V10.8 m0 -4.2 a1.44 1.44 0 0 1 2.88 0 " +
                        "V14.4 a6 6 0 0 1 -6 6 h-0.6 a5.4 5.4 0 0 1 -4.32 -2.16 L4.2 15 a1.56 1.56 0 0 1 2.4 -1.92 L8.4 14.4",
                ),
                listOf("M19.5 4.5 l1.5 -1.5 M20 8 h1.8"),
            ),
            "shield" to g(listOf("M12 3 l7.5 3 v5.5 c0 4.6 -3.2 8.4 -7.5 9.5 c-4.3 -1.1 -7.5 -4.9 -7.5 -9.5 V6 z"), listOf("M9 12 l2.2 2.2 l4 -4")),
            "clock" to g(listOf("M3 12 a9 9 0 1 0 18 0 a9 9 0 1 0 -18 0"), listOf("M12 7 v5 l3 2")),
            "history" to g(listOf("M3.5 12 a8.5 8.5 0 1 0 2.5 -6", "M3 3.5 v4 h4"), listOf("M12 7.5 v4.5 l3 2")),
            "sun" to g(
                listOf("M8.4 12 a3.6 3.6 0 1 0 7.2 0 a3.6 3.6 0 1 0 -7.2 0"),
                listOf("M12 3 v1.8 M12 19.2 v1.8 M3 12 H4.8 M19.2 12 h1.8 M5.64 5.64 l1.2 1.2 M17.16 17.16 l1.2 1.2 M5.64 18.36 l1.2 -1.2 M17.16 6.84 l1.2 -1.2"),
            ),
            "moon" to g(listOf("M20 14.5 A8 8 0 0 1 9.5 4 a8 8 0 1 0 10.5 10.5 z"), listOf("M17 4 v3 M15.5 5.5 h3")),
            "bug" to g(
                listOf("M8 9 h8 v6 a4 4 0 0 1 -8 0 z", "M9 9 a3 3 0 0 1 6 0 M4 13 h4 M16 13 h4 M5 8 l3 2 M19 8 l-3 2 M5 19 l3 -2 M19 19 l-3 -2"),
                listOf("M12 11.5 v5.5"),
            ),
            "route" to g(
                listOf("M8.5 18 H15 a3 3 0 0 0 0 -6 H9 a3 3 0 0 1 0 -6 h6.5"),
                listOf("M3.5 18 a2.5 2.5 0 1 0 5 0 a2.5 2.5 0 1 0 -5 0", "M15.5 6 a2.5 2.5 0 1 0 5 0 a2.5 2.5 0 1 0 -5 0"),
            ),
            "gear" to g(
                listOf(
                    "M19.4 15 a1.7 1.7 0 0 0 0.3 1.8 l0.1 0.1 a2 2 0 1 1 -2.8 2.8 l-0.1 -0.1 a1.7 1.7 0 0 0 -1.8 -0.3 " +
                        "a1.7 1.7 0 0 0 -1 1.5 V21 a2 2 0 1 1 -4 0 v-0.1 a1.7 1.7 0 0 0 -1.1 -1.6 a1.7 1.7 0 0 0 -1.8 0.3 " +
                        "l-0.1 0.1 a2 2 0 1 1 -2.8 -2.8 l0.1 -0.1 a1.7 1.7 0 0 0 0.3 -1.8 a1.7 1.7 0 0 0 -1.5 -1 H3 " +
                        "a2 2 0 1 1 0 -4 h0.1 a1.7 1.7 0 0 0 1.6 -1.1 a1.7 1.7 0 0 0 -0.3 -1.8 l-0.1 -0.1 a2 2 0 1 1 2.8 -2.8 " +
                        "l0.1 0.1 a1.7 1.7 0 0 0 1.8 0.3 H9 a1.7 1.7 0 0 0 1 -1.5 V3 a2 2 0 1 1 4 0 v0.1 a1.7 1.7 0 0 0 1 1.5 " +
                        "a1.7 1.7 0 0 0 1.8 -0.3 l0.1 -0.1 a2 2 0 1 1 2.8 2.8 l-0.1 0.1 a1.7 1.7 0 0 0 -0.3 1.8 V9 " +
                        "a1.7 1.7 0 0 0 1.5 1 H21 a2 2 0 1 1 0 4 h-0.1 a1.7 1.7 0 0 0 -1.5 1 z",
                ),
                listOf("M9 12 a3 3 0 1 0 6 0 a3 3 0 1 0 -6 0"),
            ),
            "check" to g(listOf("M5 12.5 l4.5 4.5"), listOf("M9.5 17 L19 7.5")),
            "edit" to g(listOf("M16.5 3.5 a2.1 2.1 0 0 1 3 3 L7 19 l-4 1 l1 -4 z"), listOf("M14.5 5.5 l4 4")),
            "plus" to g(listOf("M12 5 v14"), listOf("M5 12 h14")),
            "chart" to g(listOf("M4 20 h16"), listOf("M7 16 v-4 M12 16 V6 M17 16 v-7")),
            "globe" to g(
                listOf("M3 12 a9 9 0 1 0 18 0 a9 9 0 1 0 -18 0"),
                listOf("M3 12 h18 M12 3 c2.5 2.6 3.8 5.6 3.8 9 s-1.3 6.4 -3.8 9 c-2.5 -2.6 -3.8 -5.6 -3.8 -9 s1.3 -6.4 3.8 -9 z"),
            ),
            "phone" to g(
                listOf("M9 2.5 h6 a2.5 2.5 0 0 1 2.5 2.5 v14 a2.5 2.5 0 0 1 -2.5 2.5 h-6 a2.5 2.5 0 0 1 -2.5 -2.5 v-14 a2.5 2.5 0 0 1 2.5 -2.5 z"),
                listOf("M11 18.5 h2"),
            ),
            "star" to g(listOf("M12 4.5 l2.3 4.7 l5.2 0.8 l-3.8 3.6 l0.9 5.1 L12 16.3 l-4.6 2.4 l0.9 -5.1 L4.5 10 l5.2 -0.8 z"), listOf("M19.5 17.5 h0.01")),
            "eye" to g(listOf("M2 12 s3.6 -7 10 -7 s10 7 10 7 s-3.6 7 -10 7 S2 12 2 12 z"), listOf("M9 12 a3 3 0 1 0 6 0 a3 3 0 1 0 -6 0")),
            "eye-off" to g(listOf("M2 12 s3.6 -7 10 -7 s10 7 10 7 s-3.6 7 -10 7 S2 12 2 12 z", "M9 12 a3 3 0 1 0 6 0 a3 3 0 1 0 -6 0"), listOf("M4 4 L20 20")),
            "mic" to g(listOf("M9 6 a3 3 0 0 1 6 0 v5 a3 3 0 0 1 -6 0 z", "M12 18 v3"), listOf("M5 11 a7 7 0 0 0 14 0")),
            "archive" to g(listOf("M4 7 h16 v3 h-16 z", "M6 10 v9 a1 1 0 0 0 1 1 h10 a1 1 0 0 0 1 -1 v-9"), listOf("M10 14 h4")),
            "refresh" to g(listOf("M19.5 12 a7.5 7.5 0 1 1 -2.2 -5.3"), listOf("M19.5 4.5 v4 h-4")),
            "external" to g(listOf("M18 14 v5 a1 1 0 0 1 -1 1 H5 a1 1 0 0 1 -1 -1 V7 a1 1 0 0 1 1 -1 h5"), listOf("M14 4 h6 v6 M20 4 l-9 9")),
            "copy" to g(listOf("M10 8 h7 a2 2 0 0 1 2 2 v7 a2 2 0 0 1 -2 2 h-7 a2 2 0 0 1 -2 -2 v-7 a2 2 0 0 1 2 -2 z"), listOf("M5 15 V6 a1 1 0 0 1 1 -1 h9")),
            "person" to g(listOf("M4 21 a8 8 0 0 1 16 0"), listOf("M12 12 a4 4 0 1 0 0 -8 a4 4 0 1 0 0 8")),
            "leaf" to g(listOf("M5 19 c0 -8 5 -13 14 -14 c0 9 -5 14 -13 14"), listOf("M5 19 l7 -7")),
            "apps" to g(
                listOf(
                    "M5.8 4 h2.9 a1.8 1.8 0 0 1 1.8 1.8 v2.9 a1.8 1.8 0 0 1 -1.8 1.8 h-2.9 a1.8 1.8 0 0 1 -1.8 -1.8 v-2.9 a1.8 1.8 0 0 1 1.8 -1.8 z",
                    "M5.8 13.5 h2.9 a1.8 1.8 0 0 1 1.8 1.8 v2.9 a1.8 1.8 0 0 1 -1.8 1.8 h-2.9 a1.8 1.8 0 0 1 -1.8 -1.8 v-2.9 a1.8 1.8 0 0 1 1.8 -1.8 z",
                    "M15.3 13.5 h2.9 a1.8 1.8 0 0 1 1.8 1.8 v2.9 a1.8 1.8 0 0 1 -1.8 1.8 h-2.9 a1.8 1.8 0 0 1 -1.8 -1.8 v-2.9 a1.8 1.8 0 0 1 1.8 -1.8 z",
                ),
                listOf("M15.3 4 h2.9 a1.8 1.8 0 0 1 1.8 1.8 v2.9 a1.8 1.8 0 0 1 -1.8 1.8 h-2.9 a1.8 1.8 0 0 1 -1.8 -1.8 v-2.9 a1.8 1.8 0 0 1 1.8 -1.8 z"),
            ),
            "decision" to g(
                listOf("M7 4 H17 a4 4 0 0 1 4 4 V16 a4 4 0 0 1 -4 4 H7 a4 4 0 0 1 -4 -4 V8 a4 4 0 0 1 4 -4 z", "M12.5 9 H17.3", "M12.5 15 H17.3"),
                listOf("M6.3 9.2 L7.6 10.5 L10.1 7.7", "M6.35 15 a1.65 1.65 0 1 0 3.3 0 a1.65 1.65 0 1 0 -3.3 0"),
            ),
            "home" to g(listOf("M6.5 9.5 V19 h11 V9.5"), listOf("M4 11 l8 -6.5 l8 6.5")),
            "search" to g(listOf("M4 11 a7 7 0 1 0 14 0 a7 7 0 1 0 -14 0"), listOf("M20 20 l-4 -4")),
            "heart" to g(listOf("M12 20.5 s-8 -4.6 -8 -10.4 A4.6 4.6 0 0 1 12 7 a4.6 4.6 0 0 1 8 3.1 c0 5.8 -8 10.4 -8 10.4 z"), listOf("M8 10.5 a2 2 0 0 1 2 -2")),
            "share" to g(listOf("M8 11 H6 v9 h12 v-9 h-2"), listOf("M12 15 V3.5 M7.5 8 L12 3.5 L16.5 8")),
            "ripple" to g(
                listOf("M8.6 8.6 a4.8 4.8 0 0 0 0 6.8 M15.4 8.6 a4.8 4.8 0 0 1 0 6.8", "M5.6 5.6 a9 9 0 0 0 0 12.8 M18.4 5.6 a9 9 0 0 1 0 12.8"),
                listOf("M11.4 12 a0.6 0.6 0 1 0 1.2 0 a0.6 0.6 0 1 0 -1.2 0"),
            ),
            "robot" to g(
                listOf("M5 9 h14 a1.5 1.5 0 0 1 1.5 1.5 v8 a1.5 1.5 0 0 1 -1.5 1.5 h-14 a1.5 1.5 0 0 1 -1.5 -1.5 v-8 a1.5 1.5 0 0 1 1.5 -1.5 z", "M12 9 v-4", "M9.5 17 h5"),
                listOf("M12 4 h0.01", "M9 14 h0.01 M15 14 h0.01"),
            ),
        )
    }
}

/** 退出一类的图标名:设置首页「完全退出」用电源样式。 */
const val AccentPower = "power"

/**
 * 设置页的行首图标:24dp 线性图标,主体 [XhTokens.iconInk],一笔 [XhTokens.brand] 点缀;
 * 没有拆好点缀的图标退回「墨色图标 + 右上一个橙点」,保证每个图标都有一点主题色。
 * [glyph] 指定画法名(如 [AccentPower]),为空时按 [icon] 的名字找。
 */
@Composable
fun AccentIcon(icon: ImageVector?, modifier: Modifier = Modifier, glyph: String? = null) {
    val t = XhTokens.current
    val g = AccentGlyphs.all[glyph ?: icon?.name]
    if (g == null) {
        Box(modifier.size(24.dp)) {
            if (icon != null) Icon(icon, null, Modifier.size(22.dp).align(Alignment.Center), tint = t.iconInk)
            Box(Modifier.align(Alignment.TopEnd).size(6.dp).background(t.brand, CircleShape))
        }
        return
    }
    Canvas(modifier.size(24.dp)) {
        val k = size.minDimension / 24f
        val stroke = Stroke(width = 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(k, k, pivot = Offset.Zero) {
            g.ink.forEach { drawPath(it, t.iconInk, style = stroke) }
            g.brand.forEach { drawPath(it, t.brand, style = stroke) }
        }
    }
}

/** 设置页外观开着时行与行之间不画分隔线。 */
internal val drawSettingsHairlines: Boolean
    @Composable get() = LocalSettingsLook.current?.hairlines ?: true
