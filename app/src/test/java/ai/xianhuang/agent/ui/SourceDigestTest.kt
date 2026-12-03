package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourceDigestTest {
    @Test fun weatherBecomesNowAndForecast() {
        val text = """{"entityType":"weather","entityId":"武汉市:2026-11-11","title":"武汉市 2026-11-11","city":"武汉市","date":"2026-11-11","now":{"weather":"晴","temperatureC":14,"windDirection":"东北","windPower":"≤3","humidity":62,"reportTime":"2026-11-11 08:30:00"},"forecast":{"date":"2026-11-11","dayWeather":"晴","nightWeather":"多云","dayTempC":19,"nightTempC":9,"dayWind":"东北","dayPower":"1-3"}}"""
        val w = SourceDigest.of("biz_weather", text)!!.single() as DigestLine.Weather
        assertEquals("武汉市", w.city)
        assertEquals(DigestLine.Weather.Now("晴", 14, "东北风 ≤3级", 62, "2026-11-11 08:30:00"), w.now)
        assertEquals(DigestLine.Weather.Day("晴", "多云", 19, 9, "东北风 1-3级"), w.day)
    }

    @Test fun placeKeepsTitleAndAreaNotRepeated() {
        val text = """{"entityType":"place","entityId":"30.54,114.30","title":"湖北省武汉市武昌区黄鹤楼","location":{"lat":30.54,"lng":114.3},"province":"湖北省","city":"武汉市","district":"武昌区"}
{"entityType":"place","entityId":"x","title":"汉口江滩","province":"湖北省","city":"武汉市","district":"江岸区"}"""
        val lines = SourceDigest.of("biz_place", text)!!
        assertEquals(DigestLine.Place("湖北省武汉市武昌区黄鹤楼", null), lines[0])
        assertEquals(DigestLine.Place("汉口江滩", "湖北省武汉市江岸区"), lines[1])
    }

    @Test fun routeInMinutesAndKm() {
        val text = """{"entityType":"transit","entityId":"driving","title":"约 23 分钟","mode":"driving","durationSec":1361,"distanceM":12043,"summary":null}"""
        assertEquals(DigestLine.Route("driving", 23, 12.0, null, null), SourceDigest.of("biz_transit", text)!!.single())
    }

    @Test fun webSearchListBecomesResults() {
        val text = "1. 黄鹤楼开放时间 https://www.example.com/a\n每天 8:00-18:00\n2. 汉口江滩 https://m.example.org/b\n沿江公园"
        val lines = SourceDigest.of("search", text)!!
        assertEquals(DigestLine.WebResult("黄鹤楼开放时间", "example.com", "每天 8:00-18:00"), lines[0])
        assertEquals(DigestLine.WebResult("汉口江滩", "m.example.org", "沿江公园"), lines[1])
    }

    @Test fun otherBizKeepsTitle() {
        assertEquals(DigestLine.Titled("老乡鸡(光谷店)"), SourceDigest.of("biz_shops", """{"entityType":"shop","entityId":"1","title":"老乡鸡(光谷店)"}""")!!.single())
    }

    @Test fun unknownFallsBackToRaw() {
        assertNull(SourceDigest.of("read_screen", "屏幕上的文字"))
        assertNull(SourceDigest.of("biz_x", """{"foo":1}"""))
        assertNull(SourceDigest.of("biz_x", "{not json"))
        assertNull(SourceDigest.of("search", "没有编号的文字"))
        assertNull(SourceDigest.of(null, null))
    }
}
