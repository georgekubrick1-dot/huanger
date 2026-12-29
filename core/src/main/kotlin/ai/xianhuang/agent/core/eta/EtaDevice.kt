package ai.xianhuang.agent.core.eta

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.math.ln
import kotlin.math.max

/**
 * 这台手机自己学到的:比估算表里快慢多少([pace],对数),和最近办成的任务([runs])。只存在本机,不上传;
 * 任务只记原话的特征代号、App 包名、步数和每步用时,不记原话。
 */
class EtaDevice(val pace: Double = 0.0, val count: Int = 0, val runs: List<Run> = emptyList()) {
    /** 本机办成的一次任务。 */
    data class Run(val pkg: String?, val steps: Int, val stepMs: Long, val codes: Set<String>)

    /** 同 [EtaTable.guess];本机跑过的也当历史题用(每步用时先折算成表里的快慢),结果再按本机快慢折回来。 */
    fun guess(table: EtaTable, goal: String, app: Int?): EtaGuess {
        val own = runs.map { EtaItem(table.indexOf(it.pkg), ln(it.steps.toDouble()), ln(it.stepMs.toDouble()) - pace, it.codes) }
        return table.guess(goal, app, own).let { it.copy(logPace = it.logPace + pace) }
    }

    /** 办成了一次([steps] 步、干活 [activeMs] 毫秒):学一次快慢,记下这道题。快慢只和表里的比,不和掺了本机历史的比(后者会越学越偏)。 */
    fun learn(table: EtaTable, goal: String, app: Int?, steps: Int, activeMs: Long): EtaDevice {
        if (steps < 1 || activeMs < steps) return this
        val off = (ln(activeMs.toDouble() / steps) - table.guess(goal, app).logPace).coerceIn(-CLAMP, CLAMP)
        val n = count + 1
        val run = Run(table.packageAt(app), steps, activeMs / steps, EtaTable.codes(goal))
        return EtaDevice(pace + (off - pace) * max(RATE, 1.0 / (n + 2)), n, (runs + run).takeLast(MAX_RUNS))
    }

    fun toJson(): String = buildJsonObject {
        put("format", FORMAT)
        put("pace", pace)
        put("count", count)
        putJsonArray("runs") {
            runs.forEach { r -> addJsonArray { add(r.pkg?.let(::JsonPrimitive) ?: JsonNull); add(r.steps); add(r.stepMs); add(r.codes.sorted().joinToString("")) } }
        }
    }.toString()

    companion object {
        private const val FORMAT = 1
        /** 每办成一次,快慢往这次的方向挪一成;头几次挪得多。 */
        private const val RATE = 0.1
        private const val CLAMP = 1.4
        const val MAX_RUNS = 200

        /** 读回来;坏了为 null(从头学)。 */
        fun parse(text: String): EtaDevice? = runCatching {
            val o = Json.parseToJsonElement(text) as JsonObject
            require((o["format"] as JsonPrimitive).intOrNull == FORMAT)
            val runs = (o["runs"] as JsonArray).map { row ->
                row as JsonArray
                Run((row[0] as JsonPrimitive).contentOrNull, (row[1] as JsonPrimitive).intOrNull!!.also { require(it >= 1) },
                    (row[2] as JsonPrimitive).longOrNull!!.also { require(it >= 1) }, (row[3] as JsonPrimitive).content.chunked(4).toSet())
            }
            EtaDevice((o["pace"] as JsonPrimitive).doubleOrNull!!.coerceIn(-CLAMP, CLAMP), (o["count"] as JsonPrimitive).intOrNull!!, runs)
        }.getOrNull()
    }
}
