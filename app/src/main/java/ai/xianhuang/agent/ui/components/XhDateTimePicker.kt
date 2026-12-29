package ai.xianhuang.agent.ui.components

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.theme.HuangerColors
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 日期时间选择器的颜色。默认取 [HuangerTheme] 的令牌([of]),深浅色跟着设置里的外观走;
 * 页面有自己的一套色板时(安排页的 `SuperAgendaPalette`)由页面换成那一套,组件里不写死任何色值。
 */
@Immutable
data class XhPickerColors(
    /** 弹窗底。 */
    val container: Color,
    /** 选中行的字、标题。 */
    val text: Color,
    /** 没选中的行。 */
    val textDim: Color,
    /** 不能选(早于最低时间)的行、列标题。 */
    val textOff: Color,
    /** 中间选中那一条的底。 */
    val band: Color,
    /** 品牌色:顶上那行已选时间、确定按钮。 */
    val accent: Color,
) {
    companion object {
        fun of(c: HuangerColors): XhPickerColors = XhPickerColors(
            container = c.surface, text = c.ink, textDim = c.ink2, textOff = c.ink3,
            band = c.fill, accent = c.accent,
        )
    }
}

/** 打开那一刻的现在(默认的最低时间);重组时不变,免得每帧换一个下限。 */
@Composable
fun rememberNowMs(): Long = remember { System.currentTimeMillis() }

/** 当前主题下的默认颜色。 */
@Composable
fun xhPickerColors(): XhPickerColors = XhPickerColors.of(HuangerTheme.colors)

/** 当前界面语言下拼文字用的字。 */
@Composable
fun dateTimeWords(): DateTimePick.Words {
    val tag = stringResource(R.string.ui_locale)
    return DateTimePick.Words(
        today = stringResource(R.string.picker_today),
        tomorrow = stringResource(R.string.picker_tomorrow),
        monthDay = stringResource(R.string.picker_month_day),
        yearMonthDay = stringResource(R.string.picker_year_month_day),
        answer = stringResource(R.string.picker_answer),
        locale = remember(tag) { Locale.forLanguageTag(tag) },
    )
}

private val RowHeight = 40.dp
private const val VISIBLE_ROWS = 5
private val BandShape = RoundedCornerShape(10.dp)
private val RowText = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, textAlign = TextAlign.Center)
private val HeadText = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
private val SummaryText = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)

/**
 * 可内嵌的日期时间选择器:三列滚轮「日期(今天 / 明天 / 周几 + 月日)」「时」「分(每 [minuteStep] 分钟一档)」,
 * 顶上一行写出已选的时间。滚动停下自动对齐到最近一行;点某一行也能直接滚过去。
 * 早于 [minMs] 的行灰掉,停在上面会被钳回 [minMs] 往上的下一个档位(见 [DateTimePick.select])。
 * [valueMs] 由调用方持有,选了就经 [onChange] 回传(已钳过、对齐过)。
 */
@Composable
fun XhDateTimePicker(
    valueMs: Long,
    onChange: (Long) -> Unit,
    modifier: Modifier = Modifier,
    minMs: Long? = rememberNowMs(),
    zone: ZoneId = ZoneId.systemDefault(),
    minuteStep: Int = 5,
    days: Int = DateTimePick.DEFAULT_DAYS,
    colors: XhPickerColors = xhPickerColors(),
    showSummary: Boolean = true,
) {
    val words = dateTimeWords()
    val nowMs = remember { System.currentTimeMillis() }
    val today = remember(zone) { DateTimePick.day(nowMs, zone) }
    // 不在档位上的初始分钟(10:07)保留一档,别人看到的就是原来的时间
    val initialMinute = remember { DateTimePick.time(valueMs, zone).minute }
    val dates = remember(minMs, zone, days, DateTimePick.day(valueMs, zone)) { DateTimePick.dates(nowMs, minMs, valueMs, zone, days) }
    val minutes = remember(minuteStep, initialMinute) { DateTimePick.minutes(minuteStep, initialMinute) }
    val hours = remember { (0..23).toList() }
    val date = DateTimePick.day(valueMs, zone)
    val time = DateTimePick.time(valueMs, zone)
    // 每次选完加一:钳回原值(值没变)时滚轮也要滚回去
    var nonce by remember { mutableIntStateOf(0) }
    val change = rememberUpdatedState(onChange)
    fun pick(d: java.time.LocalDate, h: Int, m: Int) {
        nonce++
        val next = DateTimePick.select(d, h, m, minMs, minuteStep, zone)
        if (next != valueMs) change.value(next)
    }
    Column(modifier.fillMaxWidth().testTag("xh-datetime-picker"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showSummary) {
            Text(
                DateTimePick.answer(valueMs, nowMs, zone, words), Modifier.fillMaxWidth().testTag("xh-datetime-summary"),
                style = SummaryText, color = colors.accent, textAlign = TextAlign.Center,
            )
        }
        Row(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.picker_date), Modifier.weight(2.2f), style = HeadText, color = colors.textOff)
            Text(stringResource(R.string.picker_hour), Modifier.weight(1f), style = HeadText, color = colors.textOff)
            Text(stringResource(R.string.picker_minute), Modifier.weight(1f), style = HeadText, color = colors.textOff)
        }
        Box(Modifier.fillMaxWidth().height(RowHeight * VISIBLE_ROWS), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth().height(RowHeight).background(colors.band, BandShape))
            Row(Modifier.fillMaxWidth()) {
                Wheel(
                    labels = dates.map { DateTimePick.dateLabel(it, today, words) },
                    selected = dates.indexOf(date).coerceAtLeast(0),
                    enabled = { DateTimePick.dateEnabled(dates[it], minMs, zone) },
                    onSelect = { pick(dates[it], time.hour, time.minute) },
                    colors = colors, nonce = nonce, name = stringResource(R.string.picker_date),
                    modifier = Modifier.weight(2.2f).testTag("xh-picker-date"),
                )
                Wheel(
                    labels = hours.map(DateTimePick::twoDigits),
                    selected = time.hour,
                    enabled = { DateTimePick.hourEnabled(date, it, minMs, zone) },
                    onSelect = { pick(date, it, time.minute) },
                    colors = colors, nonce = nonce, name = stringResource(R.string.picker_hour),
                    modifier = Modifier.weight(1f).testTag("xh-picker-hour"),
                )
                Wheel(
                    labels = minutes.map(DateTimePick::twoDigits),
                    selected = DateTimePick.nearestIndex(minutes, time.minute),
                    enabled = { DateTimePick.minuteEnabled(date, time.hour, minutes[it], minMs, zone) },
                    onSelect = { pick(date, time.hour, minutes[it]) },
                    colors = colors, nonce = nonce, name = stringResource(R.string.picker_minute),
                    modifier = Modifier.weight(1f).testTag("xh-picker-minute"),
                )
            }
        }
    }
}

/**
 * 一列滚轮:上下各留两行空白,当前行永远在正中那条底上。滚动停下对齐到最近一行再回报;
 * 外面的值变了([selected] 或 [nonce] 变)就滚过去。普通 Column + verticalScroll,放进弹窗也不碰 Lazy 的固有尺寸限制。
 */
@Composable
private fun Wheel(
    labels: List<String>,
    selected: Int,
    enabled: (Int) -> Boolean,
    onSelect: (Int) -> Unit,
    colors: XhPickerColors,
    nonce: Int,
    name: String,
    modifier: Modifier = Modifier,
) {
    val itemPx = with(LocalDensity.current) { RowHeight.toPx() }
    val scroll = rememberScrollState((selected * itemPx).roundToInt())
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(selected)
    val report by rememberUpdatedState(onSelect)
    val last = labels.lastIndex
    val center by remember(itemPx, last) { derivedStateOf { (scroll.value / itemPx).roundToInt().coerceIn(0, last.coerceAtLeast(0)) } }
    LaunchedEffect(selected, nonce, last) {
        val target = (selected * itemPx).roundToInt()
        if (!scroll.isScrollInProgress && scroll.value != target) scroll.animateScrollTo(target)
    }
    LaunchedEffect(scroll, itemPx, last) {
        snapshotFlow { scroll.isScrollInProgress }.collect { moving ->
            if (moving || last < 0) return@collect
            val i = (scroll.value / itemPx).roundToInt().coerceIn(0, last)
            val target = (i * itemPx).roundToInt()
            if (scroll.value != target) scroll.animateScrollTo(target)
            if (i != current) report(i)
        }
    }
    Column(
        modifier.height(RowHeight * VISIBLE_ROWS).verticalScroll(scroll)
            .semantics { contentDescription = name; stateDescription = labels.getOrElse(selected) { "" } },
    ) {
        Spacer(Modifier.height(RowHeight * (VISIBLE_ROWS / 2)))
        labels.forEachIndexed { i, label ->
            val on = enabled(i)
            val picked = i == center
            Box(
                Modifier.fillMaxWidth().height(RowHeight)
                    .graphicsLayer {
                        // 离中间越远越淡,像实物滚轮
                        val d = abs(scroll.value / itemPx - i)
                        alpha = (1f - 0.28f * d).coerceIn(0.2f, 1f)
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button,
                    ) { scope.launch { scroll.animateScrollTo((i * itemPx).roundToInt()) } },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, Modifier.padding(horizontal = 4.dp),
                    style = RowText.copy(fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal),
                    color = when { !on -> colors.textOff; picked -> colors.text; else -> colors.textDim },
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(RowHeight * (VISIBLE_ROWS / 2)))
    }
}

/**
 * 选时间的弹窗:[title]、内嵌的 [XhDateTimePicker]、下面可选的 [footer](拿到当前选中的时间,比如「接下来几次触发」),
 * 取消 / 确定两个按钮。初始值 [initialMs] 先按 [minMs] 钳过、对齐到档位;确定把选中的时间交给 [onConfirm]。
 * 底色、字色都来自 [colors](默认跟主题),深色模式下不会出现白底。
 */
@Composable
fun XhDateTimePickerDialog(
    title: String,
    initialMs: Long,
    minMs: Long? = rememberNowMs(),
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
    zone: ZoneId = ZoneId.systemDefault(),
    minuteStep: Int = 5,
    colors: XhPickerColors = xhPickerColors(),
    confirmLabel: String = stringResource(R.string.picker_confirm),
    footer: @Composable (selectedMs: Long) -> Unit = {},
) {
    var selected by rememberSaveable(initialMs) {
        mutableLongStateOf(DateTimePick.clamp(initialMs, minMs, minuteStep, zone))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.container,
        titleContentColor = colors.text,
        textContentColor = colors.textDim,
        title = { Text(title, style = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold), color = colors.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                XhDateTimePicker(selected, { selected = it }, minMs = minMs, zone = zone, minuteStep = minuteStep, colors = colors)
                footer(selected)
            }
        },
        confirmButton = {
            TextButton({
                // 弹窗开着时过了最低时间(开着放了几分钟):交出去前再钳一次
                onConfirm(DateTimePick.clamp(selected, minMs, minuteStep, zone))
            }, Modifier.testTag("xh-picker-confirm")) { Text(confirmLabel, color = colors.accent) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = colors.textDim) } },
    )
}
