package ai.xianhuang.agent.core.eval

import ai.xianhuang.agent.core.agent.RunJudge
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.model.Usage
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO

/**
 * 0724 判分器离线重判:用存下的运行记录和截图,按人核数据集重判一遍,算和人核的一致率、放过率、错杀率,和旧判分器对比。不连手机。
 *
 *   HUANGER_JUDGE_DATASET=<数据集.tsv> HUANGER_JUDGE_SET=tune|holdout HUANGER_JUDGE_ROOT=<工作区根> \
 *   HUANGER_JUDGE_KEY=<DashScope Key> [HUANGER_JUDGE_MODEL=qwen3.7-plus] [HUANGER_JUDGE_CACHE=<缓存.jsonl>] \
 *   ./gradlew :core:test --tests '*RescoreJudgeDataset*' --rerun
 *
 * 数据集(列 run、set、human、old、exclude、dir…);只用 exclude 为空的行。
 * 判定模型的回复按运行名缓存(HUANGER_JUDGE_CACHE),再跑只读缓存、不花钱;换提示词或模型时换缓存文件。
 * 新判分器的结论按 [Scoring] 的规则:看屏判 done/uncertain 算办成,wrong 算办错,not_done 算没办成;没判成退回旧判分器的结论。
 * 输出 <缓存>.rescore.tsv(逐条明细)并在标准输出打印汇总。没设数据集时跳过。
 */
class RescoreJudgeDataset {
    @Test fun rescore() {
        val dataset = System.getenv("HUANGER_JUDGE_DATASET")?.let(::File)
        assumeTrue("HUANGER_JUDGE_DATASET not set", dataset != null && dataset.isFile)
        val set = System.getenv("HUANGER_JUDGE_SET") ?: "tune"
        val root = File(System.getenv("HUANGER_JUDGE_ROOT") ?: ".")
        val modelName = System.getenv("HUANGER_JUDGE_MODEL") ?: "qwen3.7-plus"
        val cacheFile = File(System.getenv("HUANGER_JUDGE_CACHE") ?: "${dataset!!.parent}/judge-cache-$modelName.jsonl")
        val cache = HashMap<String, JsonObject>()
        if (cacheFile.isFile) cacheFile.readLines().filter { it.isNotBlank() }.forEach { l ->
            runCatching { Json.parseToJsonElement(l).jsonObject }.getOrNull()?.let { o -> o.s("run")?.let { cache[it] = o } }
        }
        val lines = dataset!!.readLines()
        val head = lines.first().split('\t')
        val rows = lines.drop(1).map { l -> head.zip(l.split('\t')).toMap() }.filter { it["set"] == set && it["exclude"].isNullOrEmpty() }
        val key = System.getenv("HUANGER_JUDGE_KEY")
        val model = key?.let { DashScope(it, modelName) }
        val inTok = AtomicLong(); val outTok = AtomicLong(); val ms = AtomicLong()
        val gate = Semaphore((System.getenv("HUANGER_JUDGE_PARALLEL") ?: "8").toInt())
        val results = runBlocking(Dispatchers.IO) {
            rows.map { r ->
                async {
                    val run = r.getValue("run")
                    cache[run]?.let { return@async r to it }
                    if (model == null) return@async r to null
                    gate.withPermit {
                        val o = judgeOne(r, root, model)
                        synchronized(cacheFile) { cacheFile.appendText(o.toString() + "\n") }
                        r to o
                    }
                }
            }.awaitAll()
        }
        val out = StringBuilder("run\tset\tapp\ttask\thuman\told\tnew\tscreen_verdict\tsuperlative\treason\n")
        val pairsOld = mutableListOf<Pair<String, String>>(); val pairsNew = mutableListOf<Pair<String, String>>()
        for ((r, o) in results) {
            val verdict = o?.s("verdict")
            o?.let { inTok.addAndGet(it.s("in")?.toLong() ?: 0); outTok.addAndGet(it.s("out")?.toLong() ?: 0); ms.addAndGet(it.s("ms")?.toLong() ?: 0) }
            val new = when (verdict) { "done", "uncertain" -> "done"; "wrong" -> "wrong"; "not_done" -> "not_done"; else -> r.getValue("old") }
            pairsOld += r.getValue("human") to r.getValue("old"); pairsNew += r.getValue("human") to new
            out.append(listOf(r["run"], set, r["app"], r["task"], r["human"], r["old"], new, verdict.orEmpty(), o?.s("superlative").orEmpty(),
                o?.s("reason").orEmpty().replace('\t', ' ').replace('\n', ' ')).joinToString("\t")).append('\n')
        }
        File(cacheFile.path.removeSuffix(".jsonl") + ".$set.rescore.tsv").writeText(out.toString())
        val n = results.count { it.second != null }
        println("[$set] 判了 $n/${rows.size};旧:${metrics(pairsOld)};新:${metrics(pairsNew)}")
        if (n > 0) println("[$set] 平均每次 输入 ${inTok.get() / n} token、输出 ${outTok.get() / n} token、${ms.get() / n} ms(只算本次真调的,缓存里的照记)")
    }

    private fun metrics(p: List<Pair<String, String>>): String {
        val agree = p.count { it.first == it.second }
        val passed = p.filter { it.second == "done" }; val rejected = p.filter { it.second != "done" }
        val leak = passed.count { it.first != "done" }; val kill = rejected.count { it.first == "done" }
        fun pct(a: Int, b: Int) = if (b == 0) "-" else "%d/%d=%.1f%%".format(a, b, 100.0 * a / b)
        return "一致 ${pct(agree, p.size)} 放过 ${pct(leak, passed.size)} 错杀 ${pct(kill, rejected.size)}"
    }

    private suspend fun judgeOne(r: Map<String, String>, root: File, model: DashScope): JsonObject {
        val run = r.getValue("run")
        val evalDir = File(root, r.getValue("dir"))
        val scores = File(evalDir, "scores.jsonl").readLines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }
        val ids = scores.mapNotNull { it.s("id") }
        val id = r["task"]?.takeIf { it in ids } ?: ids.last()
        val dir = File(evalDir, "$id/run")
        val events = File(dir, "events.jsonl").takeIf { it.isFile }?.readLines()?.mapNotNull { runCatching { RunEvent.decode(it) }.getOrNull() }.orEmpty()
        if (events.isEmpty()) return buildJsonObject { put("run", run); put("verdict", "") ; put("reason", "没有运行记录") }
        val goal = events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty()
        val t0 = System.currentTimeMillis()
        val before = model.usage.get()
        val res = RunJudge(model, timeoutMs = 150_000).judge(goal, events, screenshot = { n -> File(dir, "screens/%04d.jpg".format(n)).takeIf { it.isFile }?.readBytes() }, shrink = ::shrink)
        val used = model.lastUsage.get()
        return buildJsonObject {
            put("run", run); put("verdict", res?.verdict?.wire.orEmpty()); put("superlative", res?.superlative.orEmpty()); put("reason", res?.reason.orEmpty())
            put("ms", (System.currentTimeMillis() - t0).toString()); put("in", (used?.inputTokens ?: 0).toString()); put("out", (used?.outputTokens ?: 0).toString())
            put("calls", (model.usage.get() - before).toString())
        }
    }

    /** 和 App 一样按长边压(App 用 [RunJudge.IMAGE_SIDE],见 TaskRun.settleJudge);HUANGER_JUDGE_SIDE 可改长边做对比。 */
    private val side = System.getenv("HUANGER_JUDGE_SIDE")?.toIntOrNull() ?: RunJudge.IMAGE_SIDE

    private fun shrink(b: ByteArray): ByteArray {
        val img = ImageIO.read(b.inputStream()) ?: return b
        val k = minOf(1.0, side.toDouble() / maxOf(img.width, img.height))
        val w = maxOf(1, (img.width * k).toInt()); val h = maxOf(1, (img.height * k).toInt())
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        out.createGraphics().apply { drawImage(img.getScaledInstance(w, h, java.awt.Image.SCALE_SMOOTH), 0, 0, null); dispose() }
        return ByteArrayOutputStream().also { ImageIO.write(out, "jpg", it) }.toByteArray()
    }

    /** 只给离线重判用:直连 DashScope 兼容接口(关掉思考),不经网关。 */
    private class DashScope(private val key: String, override val name: String) : ChatModel {
        override val capabilities = Capabilities(toolCalls = false, vision = true, contextTokens = 128_000, reasoning = false)
        private val http = OkHttpClient.Builder().callTimeout(150, TimeUnit.SECONDS).readTimeout(150, TimeUnit.SECONDS).build()
        val usage = AtomicLong()
        val lastUsage = java.util.concurrent.atomic.AtomicReference<Usage?>()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            val body = buildJsonObject {
                put("model", name); put("temperature", 0); put("enable_thinking", false)
                put("messages", buildJsonArray {
                    add(buildJsonObject { put("role", "system"); put("content", system) })
                    for (m in messages) add(buildJsonObject {
                        put("role", "user")
                        put("content", buildJsonArray {
                            m.parts.forEach { p ->
                                when (p) {
                                    is Part.Text -> add(buildJsonObject { put("type", "text"); put("text", p.text) })
                                    is Part.Image -> add(buildJsonObject { put("type", "image_url"); put("image_url", buildJsonObject { put("url", "data:${p.mime};base64,${p.pngBase64}") }) })
                                    else -> Unit
                                }
                            }
                        })
                    })
                })
            }
            repeat(3) { attempt ->
                val req = Request.Builder().url("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions")
                    .header("Authorization", "Bearer $key").post(body.toString().toRequestBody("application/json".toMediaType())).build()
                val text = runCatching { http.newCall(req).execute().use { it.body?.string().orEmpty() } }.getOrNull()
                val o = text?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
                val content = o?.get("choices")?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
                if (content != null) {
                    usage.incrementAndGet()
                    val u = o["usage"]?.jsonObject
                    lastUsage.set(Usage(u?.get("prompt_tokens")?.jsonPrimitive?.contentOrNull?.toInt() ?: 0, u?.get("completion_tokens")?.jsonPrimitive?.contentOrNull?.toInt() ?: 0))
                    return ModelReply(listOf(Part.Text(content)), StopReason.EndTurn, null)
                }
                Thread.sleep(2_000L * (attempt + 1))
            }
            error("DashScope 没有回复")
        }
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
}
