package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.BuilderRole
import ai.xianhuang.agent.account.PlazaBuilder
import ai.xianhuang.agent.account.PlazaDetail
import ai.xianhuang.agent.account.PlazaPath
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.HuangerCard
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 路书详情(0.6.11 改版):概览 → 路径 → 步骤时间线 → 共建者 → 我的贡献。
 * 网格底纹、橙色光晕、等宽数字;成功率环、贡献占比条、步骤逐条出现、点赞都有轻动效,系统「减少动画」时直接到位。
 * 共建者只写比例,不写点数(产品决策 11-11);新字段老服务端没有时对应分区不显示。
 */
@Composable
fun PlazaDetailBody(d: PlazaDetail, appLabel: (String) -> String, onLike: (() -> Unit)? = null) {
    val c = HuangerTheme.colors
    val b = d.book
    val paths = d.allPaths
    var picked by rememberSaveable(b.id) { mutableIntStateOf(0) }
    val path = paths.getOrNull(picked)
    val steps = path?.stepList ?: d.shownSteps
    Box(Modifier.fillMaxWidth().gridBackdrop(c.grid)) {
        Column(Modifier.fillMaxWidth()) {
            Overview(d, appLabel, onLike, picked)
            if (paths.isNotEmpty()) {
                SectionLabel("PATHS", stringResource(R.string.rb_detail_sec_paths))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("rb-plaza-paths"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    paths.forEachIndexed { i, p -> PathCard(p, i == picked) { picked = i } }
                }
            }
            SectionLabel("STEPS", stringResource(R.string.rb_detail_sec_steps))
            HuangerCard(Modifier.testTag("rb-plaza-steps")) {
                if (steps.isEmpty()) EmptyNote(stringResource(R.string.rb_detail_no_steps))
                else Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                    // 换路径时整条时间线重新逐条出现
                    steps.forEachIndexed { i, s -> key2(path?.id ?: "", i) { TimelineStep(i, s, last = i == steps.lastIndex) } }
                }
            }
            if (b.builders.isNotEmpty()) {
                SectionLabel("BUILDERS", stringResource(R.string.rb_detail_sec_builders))
                Builders(d)
            }
            b.mine?.let { m ->
                SectionLabel("YOU", stringResource(R.string.rb_detail_sec_mine))
                HuangerCard(Modifier.testTag("rb-plaza-mine")) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Avatar(stringResource(R.string.rb_detail_me_short), c.ink, c.bg)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.rb_detail_mine_line, roleName(m.role), m.shares), style = HuangerType.BodyStrong, color = c.ink)
                            Text(stringResource(if (m.role == BuilderRole.VERIFIER) R.string.rb_detail_mine_hint_verifier else R.string.rb_detail_mine_hint),
                                style = HuangerType.Hint, color = c.ink3)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("${m.share}%", style = Mono, color = c.accent)
                        }
                    }
                }
            }
            FooterNote(stringResource(R.string.rb_detail_note_builders))
        }
    }
}

private val Mono = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 18.sp)
private val SectionStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, letterSpacing = 1.sp)

/** 22dp 网格底纹(只这一页用)。 */
private fun Modifier.gridBackdrop(line: Color): Modifier = drawBehind {
    val step = 22.dp.toPx()
    val col = line.copy(alpha = line.alpha * 0.5f)
    var x = 0f
    while (x < size.width) { drawLine(col, Offset(x, 0f), Offset(x, size.height), 1f); x += step }
    var y = 0f
    while (y < size.height) { drawLine(col, Offset(0f, y), Offset(size.width, y), 1f); y += step }
}

@Composable
private fun key2(a: String, b: Int, content: @Composable () -> Unit) = androidx.compose.runtime.key(a, b) { content() }

/** 进场动画的进度:减少动画时直接是 1。[delayMs] 用来让几处错开。 */
@Composable
private fun enter(delayMs: Int = 0, durationMs: Int = 700): Float {
    val reduce = HuangerTheme.reduceMotion
    val a = remember { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(reduce) {
        if (reduce) a.snapTo(1f) else a.animateTo(1f, tween(durationMs, delayMillis = delayMs, easing = FastOutSlowInEasing))
    }
    return a.value
}

@Composable
private fun Overview(d: PlazaDetail, appLabel: (String) -> String, onLike: (() -> Unit)?, picked: Int = 0) {
    val c = HuangerTheme.colors
    val b = d.book
    val glow = c.accent.copy(alpha = if (c.isDark) 0.20f else 0.11f)
    HuangerCard(Modifier.padding(top = 4.dp).testTag("rb-plaza-detail")) {
        Box(Modifier.fillMaxWidth().drawBehind {
            drawCircle(Brush.radialGradient(listOf(glow, Color.Transparent), center = Offset(size.width, 0f), radius = 130.dp.toPx()),
                radius = 130.dp.toPx(), center = Offset(size.width, 0f))
        }) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        StatusTag()
                        Text(ai.xianhuang.agent.routebook.RouteShareFlow.slotted(b.task).ifBlank { "—" }, Modifier.padding(top = 10.dp), style = HuangerType.Title.copy(fontSize = 18.sp, lineHeight = 24.sp), color = c.ink)
                        val pioneer = b.pioneer?.takeIf(String::isNotBlank)
                        Text(listOfNotNull(pioneer?.let { stringResource(R.string.rb_plaza_pioneer, it) },
                            b.publishedAt?.let { RouteShareCopy.date(it) }).joinToString(" · "),
                            Modifier.padding(top = 4.dp), style = HuangerType.Hint, color = c.ink3)
                    }
                    b.successRate?.let { SuccessRing(it) }
                }
                // 适用 App + 版本
                val app = AppNames.of(b.appName, b.packageName, appLabel)
                if (app != null) {
                    val ver = b.packageName?.let { b.appVersions[it] }
                    Row(Modifier.padding(top = 10.dp).background(c.fill, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(8.dp).background(c.accent, CircleShape))
                        Text(listOfNotNull(app, ver?.let { "v$it" }).joinToString(" "), style = HuangerType.Hint, color = c.ink2)
                    }
                }
                // 系统相关的路书(各品牌系统设置界面不同):写出是哪台手机录的,选中哪条路径就写哪条的
                if (b.systemRelated) {
                    val p = d.allPaths.getOrNull(picked)
                    val line = PlazaCopy.device(p?.brand ?: b.brand, if (p?.brand != null) p.model else b.model, if (p?.brand != null) p.osVersion else b.osVersion)
                    if (line != null) Row(Modifier.padding(top = 6.dp).background(c.fill, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 5.dp).testTag("rb-detail-device"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PhoneIcon12(c.ink3)
                        Text(stringResource(R.string.rb_detail_device, line), style = HuangerType.Hint, color = c.ink2)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 14.dp).dashedTop(c.hair).padding(top = 12.dp), verticalAlignment = Alignment.Bottom) {
                    Kpi((b.paths ?: d.allPaths.size).toString(), stringResource(R.string.rb_detail_kpi_paths), Modifier.weight(1f))
                    Kpi(b.shownSteps.takeIf { it > 0 }?.toString() ?: "—", stringResource(R.string.rb_detail_kpi_steps), Modifier.weight(1f))
                    Kpi(b.uses.toString(), stringResource(R.string.rb_detail_kpi_uses), Modifier.weight(1f))
                    LikeButton(b.likeCount, b.likedByMe, onLike, Modifier.weight(1f))
                }
            }
        }
    }
}

private fun Modifier.dashedTop(color: Color): Modifier = drawBehind {
    val dash = 4.dp.toPx()
    var x = 0f
    while (x < size.width) { drawLine(color, Offset(x, 0f), Offset((x + dash).coerceAtMost(size.width), 0f), 1.dp.toPx()); x += dash * 2 }
}

@Composable
private fun StatusTag() {
    val c = HuangerTheme.colors
    val reduce = HuangerTheme.reduceMotion
    // 状态点慢慢呼吸(减少动画时不动)
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "pulse")
    val breathing by t.animateFloat(0.45f, 1f, androidx.compose.animation.core.infiniteRepeatable(tween(1400), androidx.compose.animation.core.RepeatMode.Reverse), label = "a")
    val pulse = if (reduce) 1f else breathing
    Row(Modifier.border(1.dp, c.accent.copy(alpha = 0.45f), RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(6.dp).graphicsLayer { alpha = pulse }.background(c.accent, CircleShape))
        Text(stringResource(R.string.rb_detail_status_tag), style = SectionStyle, color = c.accent)
    }
}

@Composable
private fun SuccessRing(rate: Double) {
    val c = HuangerTheme.colors
    val pct = RouteShareCopy.percentValue(rate)
    val p = enter(150, 900)
    Box(Modifier.size(60.dp).semantics { contentDescription = "success $pct%" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 3.5.dp.toPx()
            drawArc(c.hair, 0f, 360f, false, style = Stroke(w))
            drawArc(c.ok, -90f, 360f * pct / 100f * p, false, style = Stroke(w, cap = StrokeCap.Round))
        }
        Text("${(pct * p).toInt()}%", style = Mono.copy(fontSize = 13.sp), color = c.ink)
    }
}

@Composable
private fun Kpi(value: String, label: String, modifier: Modifier) {
    val c = HuangerTheme.colors
    Column(modifier) {
        Text(value, style = Mono, color = c.ink, maxLines = 1)
        Text(label, style = ai.xianhuang.agent.ui.xh.XhType.Body11, color = c.ink3, maxLines = 1)
    }
}

/** 点赞:点下去心形弹一下;已赞时实心橙色。没有 [onLike](没登录、老服务端)时只显示数字。 */
@Composable
private fun LikeButton(count: Int, liked: Boolean, onLike: (() -> Unit)?, modifier: Modifier) {
    val c = HuangerTheme.colors
    val reduce = HuangerTheme.reduceMotion
    val pop = remember { Animatable(1f) }
    var taps by remember { mutableIntStateOf(0) }
    LaunchedEffect(taps) {
        if (taps > 0 && !reduce) { pop.snapTo(0.7f); pop.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium)) }
    }
    val label = stringResource(if (liked) R.string.rb_detail_unlike else R.string.rb_detail_like)
    Column(modifier.clip(RoundedCornerShape(10.dp))
        .then(if (onLike != null) Modifier.clickable(onClickLabel = label) { taps++; onLike() } else Modifier)
        .testTag("rb-like")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            FavoritesIcon(Modifier.scale(pop.value).semantics { contentDescription = label }, tint = if (liked) c.accent else ai.xianhuang.agent.ui.xh.XhTokens.current.iconInk, size = 20.dp)
            Text(count.toString(), style = Mono, color = if (liked) c.accent else c.ink, maxLines = 1)
        }
        Text(stringResource(R.string.rb_detail_kpi_likes), style = ai.xianhuang.agent.ui.xh.XhType.Body11, color = c.ink3, maxLines = 1)
    }
}

@Composable
private fun SectionLabel(en: String, zh: String) {
    val c = HuangerTheme.colors
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$en / $zh", style = SectionStyle, color = c.ink3)
        Box(Modifier.padding(start = 8.dp).weight(1f).height(1.dp).background(c.hair))
    }
}

@Composable
private fun PathCard(p: PlazaPath, selected: Boolean, onClick: () -> Unit) {
    val c = HuangerTheme.colors
    val shape = RoundedCornerShape(12.dp)
    val rate = p.successRate?.let { RouteShareCopy.percentValue(it) }
    val fill = enter(250, 800)
    Column(Modifier.width(138.dp).clip(shape).background(c.surface, shape)
        .border(if (selected) 1.5.dp else 1.dp, if (selected) c.accent else c.hair, shape)
        .clickable(onClick = onClick).padding(10.dp)) {
        Text(p.stepCount?.let { stringResource(R.string.rb_path_steps, it) } ?: "—", style = Mono.copy(fontSize = 14.sp), color = c.ink)
        Box(Modifier.padding(top = 8.dp, bottom = 4.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(3.dp)).background(c.fill)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(((rate ?: 0) / 100f) * fill)
                .background(Brush.horizontalGradient(listOf(c.accent, c.accent.copy(alpha = 0.55f)))))
        }
        // 成功率、用过次数各占一行,卡片窄时不会把次数截成「用过 15…」
        Text(rate?.let { stringResource(R.string.rb_plaza_success, "$it%") } ?: "—",
            style = HuangerType.Hint, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        p.uses.takeIf { it > 0 }?.let {
            Text(stringResource(R.string.rb_plaza_uses, it), style = HuangerType.Hint, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        p.builder?.let { Text("${roleName(it.role)} ${it.nick}", Modifier.padding(top = 4.dp), style = HuangerType.Hint, color = c.ink3, maxLines = 1) }
    }
}

@Composable
private fun TimelineStep(i: Int, s: ai.xianhuang.agent.account.PlazaStep, last: Boolean) {
    val c = HuangerTheme.colors
    val fixed = s.fixedBy != null
    // 逐条出现:每步晚 60ms,最多晚到第 8 步
    val p = enter(60 * i.coerceAtMost(8), 380)
    Row(Modifier.fillMaxWidth().graphicsLayer { alpha = p; translationY = (1 - p) * 10.dp.toPx() }.drawBehind {
        if (!last) drawLine(c.hair, Offset(11.dp.toPx(), 29.dp.toPx()), Offset(11.dp.toPx(), size.height + 7.dp.toPx()), 1.dp.toPx())
    }.padding(vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val dot = RoundedCornerShape(7.dp)
        Box(Modifier.size(22.dp).clip(dot).background(if (fixed) c.accentSoft else c.fill)
            .then(if (fixed) Modifier.border(1.dp, c.accent, dot) else Modifier), contentAlignment = Alignment.Center) {
            Text("${i + 1}", style = Mono.copy(fontSize = 11.sp), color = if (fixed) c.accent else c.ink2)
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ai.xianhuang.agent.routebook.RouteShareFlow.slotted(s.label.ifBlank { s.action }), Modifier.weight(1f, fill = false), style = ai.xianhuang.agent.ui.xh.XhType.Body14, color = c.ink)
                if (fixed) Text(stringResource(R.string.rb_detail_fixed_badge), Modifier.padding(start = 6.dp).background(c.accentSoft, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
                    style = ai.xianhuang.agent.ui.xh.XhType.Body11, color = c.accent)
            }
            s.fixedBy?.let { f ->
                Text(listOfNotNull(stringResource(R.string.rb_detail_fixed_by, f.nick), f.note?.takeIf(String::isNotBlank)).joinToString(" · "),
                    Modifier.padding(top = 2.dp), style = HuangerType.Hint, color = c.ink3)
            }
        }
    }
}

@Composable
private fun Builders(d: PlazaDetail) {
    val c = HuangerTheme.colors
    val b = d.book
    val palette = listOf(c.accent, c.accent.copy(alpha = 0.62f), c.accent.copy(alpha = 0.36f), c.accent.copy(alpha = 0.2f), c.accent.copy(alpha = 0.12f))
    val grow = enter(200, 900)
    HuangerCard(Modifier.testTag("rb-plaza-builders")) {
        Column(Modifier.padding(14.dp)) {
            Text(stringResource(R.string.rb_detail_split_title), style = HuangerType.Hint, color = c.ink3)
            // 贡献占比条:各人占比,从左往右长出来
            Row(Modifier.padding(top = 6.dp, bottom = 8.dp).fillMaxWidth().height(8.dp).clip(RoundedCornerShape(5.dp)).background(c.fill)) {
                val parts = b.builders.map { it.share } + listOfNotNull(b.others?.share)
                val total = parts.sum().coerceAtLeast(1)
                Row(Modifier.fillMaxWidth(grow).fillMaxHeight()) {
                    parts.forEachIndexed { i, s -> if (s > 0) Box(Modifier.weight(s.toFloat() / total).fillMaxHeight().background(palette[i.coerceAtMost(palette.lastIndex)])) }
                }
            }
            b.builders.forEachIndexed { i, x -> BuilderRow(x, palette[i.coerceAtMost(palette.lastIndex)], first = i == 0) }
            b.others?.takeIf { it.count > 0 }?.let { o ->
                Row(Modifier.fillMaxWidth().padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Avatar("+", c.ink3, c.surface)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.rb_detail_others, o.count), style = ai.xianhuang.agent.ui.xh.XhType.Title14, color = c.ink)
                        Text(stringResource(R.string.rb_detail_others_hint), style = HuangerType.Hint, color = c.ink3)
                    }
                    Text("${o.share}%", style = Mono.copy(fontSize = 14.sp), color = c.ink2)
                }
            }
        }
    }
}

@Composable
private fun BuilderRow(x: PlazaBuilder, tone: Color, first: Boolean) {
    val c = HuangerTheme.colors
    Row(Modifier.fillMaxWidth().then(if (first) Modifier else Modifier.dashedTop(c.hair)).padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Avatar(x.nick.take(1).ifBlank { "·" }, tone, if (tone.alpha > 0.5f) c.onAccent else c.ink)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(x.nick, style = ai.xianhuang.agent.ui.xh.XhType.Title14, color = c.ink)
                RoleChip(x.role)
            }
            Text(builderLine(x), Modifier.padding(top = 2.dp), style = HuangerType.Hint, color = c.ink3, maxLines = 2)
        }
        Text("${x.share}%", Modifier.widthIn(min = 40.dp), style = Mono.copy(fontSize = 14.sp), color = c.ink)
    }
}

@Composable
private fun builderLine(x: PlazaBuilder): String = when (x.role) {
    BuilderRole.PIONEER -> stringResource(R.string.rb_detail_line_pioneer)
    BuilderRole.FIXER -> if (x.fixedSteps.isNotEmpty()) stringResource(R.string.rb_detail_line_fixer, x.fixedSteps.take(6).joinToString("、"))
        else stringResource(R.string.rb_detail_line_fixer_path)
    else -> stringResource(R.string.rb_detail_line_verifier)
}

@Composable
private fun roleName(role: String): String = stringResource(when (role) {
    BuilderRole.PIONEER -> R.string.rb_role_pioneer
    BuilderRole.FIXER -> R.string.rb_role_fixer
    else -> R.string.rb_role_verifier
})

@Composable
private fun RoleChip(role: String) {
    val c = HuangerTheme.colors
    val pioneer = role == BuilderRole.PIONEER
    val shape = RoundedCornerShape(5.dp)
    Text(roleName(role), Modifier.padding(start = 6.dp).then(if (pioneer) Modifier.background(c.accent, shape) else Modifier.border(1.dp, c.ink3, shape))
        .padding(horizontal = 6.dp, vertical = 1.dp), style = ai.xianhuang.agent.ui.xh.XhType.Body11, color = if (pioneer) c.onAccent else c.ink2)
}

@Composable
private fun Avatar(text: String, bg: Color, fg: Color) {
    Box(Modifier.size(34.dp).background(bg, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
        Text(text, style = HuangerType.BodyStrong, color = fg)
    }
}

