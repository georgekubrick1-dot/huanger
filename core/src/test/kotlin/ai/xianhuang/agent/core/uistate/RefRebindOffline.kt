package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 离线量编号过期后的重新定位([RefRebind.find]):不调模型、不连手机。没设清单时跳过。
 *
 *   HUANGER_EXPIRED=/path/expired.jsonl HUANGER_EXPIRED_OUT=/path/out.tsv ./gradlew :core:test --tests '*RefRebindOffline*' --rerun
 *
 * 清单每行一个 JSON:`key`、`step`、`ref`、`last`(前一屏是不是模型最近看到的)、`before` 和 `now`(两屏的控件)。
 * 输出每行:键、步、原来的名字、认成的名字(没认出为空)、是不是换了名字、两处的框。
 */
class RefRebindOffline {
    private fun shot(o: JsonObject, key: String) = ScreenSnapshot(key, "p", o.getValue(key).jsonArray.map { n ->
        val e = n.jsonObject
        fun s(k: String) = e.getValue(k).jsonPrimitive.content
        fun f(k: String) = e.getValue(k).jsonPrimitive.boolean
        val b = e.getValue("b").jsonArray.map { it.jsonPrimitive.int }
        UiElement(s("ref"), s("role"), s("name"), (b[0] + b[2]) * 1080 / 1998, (b[1] + b[3]) * 2400 / 1998, b, s("id").ifEmpty { null }, f("click"), f("edit"), f("scroll"))
    }, 1080, 2400)

    @Test fun measure() {
        val list = System.getenv("HUANGER_EXPIRED")?.let(::File)
        assumeTrue("HUANGER_EXPIRED not set", list != null && list.isFile)
        val rows = list!!.readLines().filter { it.isNotBlank() }.map { line ->
            val o = Json.parseToJsonElement(line).jsonObject
            fun s(k: String) = o.getValue(k).jsonPrimitive.content
            val before = shot(o, "before")
            val target = before.elements.first { it.ref == s("ref") }
            val hit = RefRebind.find(target, before, shot(o, "now"), s("last").toBoolean())
            listOf(s("key"), s("step"), target.name, hit?.element?.let { "[${it.name}]" }.orEmpty(), hit?.renamed ?: "", target.resourceId.isNullOrBlank(), target.bounds, hit?.element?.bounds ?: "")
                .joinToString("\t") { it.toString().replace(Regex("[\\t\\n]"), " ") }
        }
        File(System.getenv("HUANGER_EXPIRED_OUT") ?: (list.path + ".out")).writeText(rows.joinToString("\n", postfix = "\n"))
    }
}
