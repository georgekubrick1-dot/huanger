package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import ai.xianhuang.agent.ui.components.Dialog
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.TopBar
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerType

/** 一次答复的来源:每条是「第几步 · 在哪 · 标题」,下面是当时的画面;没有画面的(后台读的网页正文、文件、命令输出)是摘录原文。 */
@Composable
fun SourceScreen(vm: SourceViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val ui by produceState<SourceUi?>(null, vm) { value = withContext(Dispatchers.IO) { vm.load() } }
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val c = HuangerTheme.colors
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            TopBar(stringResource(R.string.source_label), left = HuangerIcons.Back, leftLabel = stringResource(R.string.back), onLeft = onBack)
            ui?.let { source ->
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottom + 16.dp),
                ) {
                    source.legacyText?.takeIf(String::isNotBlank)?.let { legacy ->
                        item("legacy") { GroupCard { Text(legacy, Modifier.padding(16.dp), style = HuangerType.Body, color = c.ink) } }
                    }
                    source.entries.forEachIndexed { index, entry ->
                        item("source-$index") {
                            GroupCard {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                                    Text(
                                        listOfNotNull(stringResource(R.string.step_number, entry.step), entry.place, entry.title).joinToString(" · "),
                                        style = HuangerType.BodyStrong, color = c.ink,
                                    )
                                    entry.readAtMs?.let { at ->
                                        Text(stringResource(R.string.source_read_at, readAtLabel(at)), Modifier.padding(top = 2.dp), style = HuangerType.Caption, color = c.ink3)
                                    }
                                    // 有画面就只给画面:识别出的文字和画面重复;没有画面时摘录就是唯一的依据
                                    if (entry.screenshots.isEmpty()) {
                                        val digest = entry.digest
                                        if (digest != null) digest.forEach { SourceDigestRow(it) }
                                        else entry.text?.let { RawSource(it) }
                                    }
                                    entry.screenshots.forEach { id -> SourceShot(vm, id) }
                                }
                            }
                        }
                    }
                    if (source.legacyText.isNullOrBlank() && source.entries.isEmpty()) {
                        item("empty") { EmptyNote(stringResource(R.string.source_none)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceShot(vm: SourceViewModel, id: Int) {
    val image by produceState<ImageBitmap?>(null, vm, id) {
        value = withContext(Dispatchers.IO) { vm.screen(id)?.let { BitmapFactory.decodeFile(it.path) }?.asImageBitmap() }
    }
    var zoomed by remember { mutableStateOf(false) }
    image?.let {
        Image(it, stringResource(R.string.source_image), Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = stringResource(R.string.zoom_in)) { zoomed = true },
            contentScale = ContentScale.FillWidth)
        if (zoomed) ZoomedShot(it) { zoomed = false }
    }
}

/** 全屏看一张画面,点一下或按返回收起。 */
@Composable
internal fun ZoomedShot(image: ImageBitmap, onClose: () -> Unit) {
    // 0.7.3.10:窗口按整屏放(见 EdgeToEdgeDialogWindow),Android 15+ 上不再下移一个状态栏高、底部被裁
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ai.xianhuang.agent.ui.components.EdgeToEdgeDialogWindow(lightSystemBars = false)
        Box(
            Modifier.fillMaxSize().background(Color.Black).clickable(onClickLabel = stringResource(R.string.collapse), onClick = onClose)
                .testTag("source-zoom"),
            contentAlignment = Alignment.Center,
        ) {
            Image(image, stringResource(R.string.source_image), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}

/** 读取时刻:今天只写时分,别的日子带上月日。 */
internal fun readAtLabel(atMs: Long, now: Long = System.currentTimeMillis()): String {
    val zone = java.time.ZoneId.systemDefault()
    val t = java.time.Instant.ofEpochMilli(atMs).atZone(zone)
    val sameDay = t.toLocalDate() == java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return t.format(java.time.format.DateTimeFormatter.ofPattern(if (sameDay) "HH:mm" else "M/d HH:mm"))
}

/** 认不出的工具结果:默认收起,点开看原文。 */
@Composable
private fun RawSource(text: String) {
    val c = HuangerTheme.colors
    var open by remember { mutableStateOf(false) }
    Text(
        stringResource(if (open) R.string.source_raw_hide else R.string.source_raw),
        Modifier.padding(top = 8.dp).clickable { open = !open }, style = HuangerType.Caption, color = c.accent,
    )
    if (open) Text(text, Modifier.padding(top = 4.dp), style = HuangerType.Caption, color = c.ink2)
}

@Composable
private fun SourceDigestRow(line: DigestLine) {
    val c = HuangerTheme.colors
    @Composable fun main(t: String) = Text(t, Modifier.padding(top = 8.dp), style = HuangerType.Body, color = c.ink)
    @Composable fun sub(t: String) = Text(t, Modifier.padding(top = 2.dp), style = HuangerType.Caption, color = c.ink2)
    when (line) {
        is DigestLine.Weather -> {
            main(listOfNotNull(line.city, line.date).joinToString(" ").ifEmpty { stringResource(R.string.source_label) })
            line.now?.let { n ->
                val body = listOfNotNull(n.weather, n.tempC?.let { "$it°C" }, n.wind, n.humidity?.let { stringResource(R.string.source_humidity, it) }).joinToString(" · ")
                if (body.isNotEmpty()) sub(stringResource(R.string.source_weather_now, body))
                n.reportTime?.let { sub(stringResource(R.string.source_report_time, it)) }
            }
            line.day?.let { d ->
                val sky = listOfNotNull(d.dayWeather, d.nightWeather).distinct().joinToString(" / ")
                val temp = listOfNotNull(d.lowC, d.highC).takeIf { it.isNotEmpty() }?.joinToString(" ~ ", postfix = "°C")
                val body = listOfNotNull(sky.ifEmpty { null }, temp, d.wind).joinToString(" · ")
                if (body.isNotEmpty()) sub(stringResource(R.string.source_weather_day, body))
            }
        }
        is DigestLine.Place -> { main(line.title); line.area?.let { sub(it) } }
        is DigestLine.Route -> {
            val mode = when (line.mode) {
                "driving" -> stringResource(R.string.source_mode_driving)
                "walking" -> stringResource(R.string.source_mode_walking)
                "riding", "bicycling", "cycling" -> stringResource(R.string.source_mode_riding)
                "transit", "bus" -> stringResource(R.string.source_mode_transit)
                "taxi" -> stringResource(R.string.source_mode_taxi)
                else -> line.mode
            }
            main(listOfNotNull(mode, line.minutes?.let { stringResource(R.string.source_minutes, it) },
                line.km?.let { stringResource(R.string.source_km, it.toString().removeSuffix(".0")) }).joinToString(" · "))
            line.summary?.let { sub(it) }
            line.taxiYuan?.let { sub(stringResource(R.string.source_taxi, it.toString().removeSuffix(".0"))) }
        }
        is DigestLine.WebResult -> { main(line.title); line.host?.let { sub(it) }; line.snippet?.let { sub(it) } }
        is DigestLine.Titled -> main(line.title)
    }
}
