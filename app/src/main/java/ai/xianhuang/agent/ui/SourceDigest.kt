package ai.xianhuang.agent.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 来源里一条观察的人话摘要。工具结果(业务工具一行一条 JSON、网页搜索的编号列表)换成几行能读懂的字;
 * 认不出的返回 null,界面退回折叠的原始数据。
 */
sealed interface DigestLine {
    /** 天气:[city] [date];[now] 实况,[day] 当天预报。 */
    data class Weather(val city: String?, val date: String?, val now: Now?, val day: Day?) : DigestLine {
        data class Now(val weather: String?, val tempC: Int?, val wind: String?, val humidity: Int?, val reportTime: String?)
        data class Day(val dayWeather: String?, val nightWeather: String?, val highC: Int?, val lowC: Int?, val wind: String?)
    }

    /** 地点:名称/地址 [title],所在 [area](省市区去重)。 */
    data class Place(val title: String, val area: String?) : DigestLine

    /** 路程:[mode] 方式,[minutes] 分钟,[km] 公里,[summary] 换乘线路,[taxiYuan] 打车约多少元。 */
    data class Route(val mode: String?, val minutes: Int?, val km: Double?, val summary: String?, val taxiYuan: Double?) : DigestLine

    /** 网页搜索的一条结果。 */
    data class WebResult(val title: String, val host: String?, val snippet: String?) : DigestLine

    /** 其他业务结果(店、景点、酒店、团购…):只给标题。 */
    data class Titled(val title: String) : DigestLine
}

object SourceDigest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** [source] 是给出观察的能力名,[text] 是记下的原文。认不出返回 null。 */
    fun of(source: String?, text: String?): List<DigestLine>? {
        val body = text?.trim().orEmpty()
        if (body.isEmpty()) return null
        if (source == "search") return webResults(body)
        if (!body.startsWith("{")) return null
        val lines = body.lines().filter { it.isNotBlank() }.map { line ->
            val o = runCatching { json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return null
            item(o) ?: return null
        }
        return lines.takeIf { it.isNotEmpty() }
    }

    private fun item(o: JsonObject): DigestLine? = when (o.s("entityType")) {
        "weather" -> DigestLine.Weather(
            city = o.s("city"), date = o.s("date"),
            now = (o["now"] as? JsonObject)?.let { n ->
                DigestLine.Weather.Now(n.s("weather"), n.i("temperatureC"), wind(n.s("windDirection"), n.s("windPower")), n.i("humidity"), n.s("reportTime"))
            },
            day = (o["forecast"] as? JsonObject)?.let { f ->
                DigestLine.Weather.Day(f.s("dayWeather"), f.s("nightWeather"), f.i("dayTempC"), f.i("nightTempC"), wind(f.s("dayWind"), f.s("dayPower")))
            },
        )
        "place" -> o.s("title")?.let { t ->
            val area = listOfNotNull(o.s("province"), o.s("city"), o.s("district")).distinct().filter { it !in t }.joinToString("").ifEmpty { null }
            DigestLine.Place(t, area)
        }
        "transit" -> DigestLine.Route(
            mode = o.s("mode"),
            minutes = o.l("durationSec")?.let { ((it + 59) / 60).toInt() },
            km = o.d("distanceM")?.let { Math.round(it / 100.0) / 10.0 },
            summary = o.s("summary"),
            taxiYuan = o.d("taxiCostYuan"),
        )
        null -> null
        else -> o.s("title")?.let { DigestLine.Titled(it) }
    }

    /** 网页搜索记下的格式:「n. 标题 网址」一行,下一行是摘要。 */
    private fun webResults(body: String): List<DigestLine>? {
        val head = Regex("""^\d+\.\s+(.*?)\s*(https?://\S+)?\s*$""")
        val out = mutableListOf<DigestLine.WebResult>()
        val lines = body.lines()
        var i = 0
        while (i < lines.size) {
            val m = head.find(lines[i])
            if (m == null) { i++; continue }
            val snippet = lines.getOrNull(i + 1)?.takeIf { head.find(it) == null }?.trim()?.ifEmpty { null }
            val host = m.groupValues[2].ifEmpty { null }?.let { runCatching { java.net.URI(it).host?.removePrefix("www.") }.getOrNull() }
            out += DigestLine.WebResult(m.groupValues[1].ifEmpty { host ?: "" }, host, snippet)
            i += if (snippet != null) 2 else 1
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun wind(dir: String?, power: String?): String? =
        listOfNotNull(dir?.let { if (it.endsWith("风") || it == "无风向") it else it + "风" }, power?.let { if (it.endsWith("级")) it else it + "级" })
            .joinToString(" ").ifEmpty { null }

    private fun JsonObject.p(k: String): JsonPrimitive? = this[k] as? JsonPrimitive
    private fun JsonObject.s(k: String): String? = p(k)?.takeIf { it.isString }?.contentOrNull?.trim()?.ifEmpty { null }
    private fun JsonObject.i(k: String): Int? = p(k)?.let { it.intOrNull ?: it.doubleOrNull?.let(Math::round)?.toInt() ?: it.contentOrNull?.toIntOrNull() }
    private fun JsonObject.l(k: String): Long? = p(k)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
    private fun JsonObject.d(k: String): Double? = p(k)?.doubleOrNull

}
