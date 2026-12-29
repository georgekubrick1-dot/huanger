package ai.xianhuang.agent.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 离线量条数核对([ListAnswerGuard.countGap])的命中和误标:不调模型、不连手机。没设清单时跳过。
 *
 *   HUANGER_LIST_ANSWERS=/path/answers.jsonl HUANGER_LIST_OUT=/path/out.tsv ./gradlew :core:test --tests '*ListAnswerOffline*' --rerun
 *
 * 清单每行一个 JSON:`key`、`want`(all / first / pick)、`count`(可空)、`answer`、`earlier`(可空,之前写过的话,从新到旧);`want` 为空按没归成列表算。输出每行:键、对不上的说明(对得上为空)。
 */
class ListAnswerOffline {
    @Test fun measure() {
        val list = System.getenv("HUANGER_LIST_ANSWERS")?.let(::File)
        assumeTrue("HUANGER_LIST_ANSWERS not set", list != null && list.isFile)
        val rows = list!!.readLines().filter { it.isNotBlank() }.map { line ->
            val o = Json.parseToJsonElement(line).jsonObject
            fun s(k: String) = o[k]?.jsonPrimitive?.content.orEmpty()
            val ask = ListAsk.parse(s("want") + " " + s("count"))
            val answer = s("answer")
            val earlier = (o["earlier"] as? JsonArray).orEmpty().asSequence().map { it.jsonPrimitive.content }
            val off = if (ask == null) ListAnswerGuard.totalGap(answer)
                else if (ListAnswerGuard.missing(ask, answer, earlier)) "missing" else ListAnswerGuard.countGap(ask, answer)
            s("key") + "\t" + off.orEmpty()
        }
        File(System.getenv("HUANGER_LIST_OUT") ?: (list.path + ".out")).writeText(rows.joinToString("\n", postfix = "\n"))
    }
}
