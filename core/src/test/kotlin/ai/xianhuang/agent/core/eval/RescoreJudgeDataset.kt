package ai.xianhuang.agent.core.eval

import ai.xianhuang.agent.core.agent.RunJudge
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.OpenAiCompatModel
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.uistate.screenText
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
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
 * 请求和 App 走同一条路(OpenAI 兼容接口 + 角色头 X-Huanger-Role,后端按角色选模型),地址可配:
 *
 *   HUANGER_JUDGE_DATASET=<数据集.tsv> HUANGER_JUDGE_SET=tune|holdout HUANGER_JUDGE_ROOT=<工作区根> \
 *   HUANGER_JUDGE_BASE=<后端>/v1/huanger/llm HUANGER_JUDGE_TOKEN_FILE=<存登录令牌的文件> \
 *   [HUANGER_JUDGE_MODEL=huanger-vision] [HUANGER_JUDGE_CACHE=<缓存.jsonl>] [HUANGER_JUDGE_TASKS=<题目 json 目录>] \
 *   ./gradlew :core:test --tests '*RescoreJudgeDataset*' --rerun
 *
 * 测试服的 <后端> 是 https://test-api.example.com/huanger/api。令牌只从文件读,不打印、不写进缓存。
 * 数据集(列 run、set、human、old、exclude、dir…);只用 exclude 为空的行。
 * 判定模型的回复按运行名缓存(HUANGER_JUDGE_CACHE,含每次请求的原始回复 raws),再跑只读缓存、不花钱;换提示词或模型时换缓存文件。
 * 新判分器的结论按 [Scoring] 的规则:看屏判 done/uncertain 算办成,wrong 算办错,not_done 算没办成;没判成退回旧判分器的结论。
 * 输出 <缓存>.rescore.tsv(逐条明细)并在标准输出打印汇总。没设数据集时跳过。
 *
 * 存下的读屏文字是当时那版 App 拼的。设 HUANGER_JUDGE_RETEXT=1,有界面树存档(screens/NNNN.tree.json)的按现在的 [screenText] 重拼,
 * 判分看到的就是这一版 App 会给它的材料。
 *
 * 只想看判分模型会拿到什么、不调模型:设 HUANGER_JUDGE_DUMP=<目录>,每条写一份「<run>.txt」(整份材料,末尾是附的截图编号和标签),不写缓存。
 */
class RescoreJudgeDataset {
    @Test fun rescore() {
        val dataset = System.getenv("HUANGER_JUDGE_DATASET")?.let(::File)
        assumeTrue("HUANGER_JUDGE_DATASET not set", dataset != null && dataset.isFile)
        val set = System.getenv("HUANGER_JUDGE_SET") ?: "tune"
        val root = File(System.getenv("HUANGER_JUDGE_ROOT") ?: ".")
        val modelName = System.getenv("HUANGER_JUDGE_MODEL") ?: "huanger-vision"
        val cacheFile = File(System.getenv("HUANGER_JUDGE_CACHE") ?: "${dataset!!.parent}/judge-cache-$modelName.jsonl")
        val cache = HashMap<String, JsonObject>()
        if (cacheFile.isFile) cacheFile.readLines().filter { it.isNotBlank() }.forEach { l ->
            runCatching { Json.parseToJsonElement(l).jsonObject }.getOrNull()?.let { o -> o.s("run")?.let { cache[it] = o } }
        }
        val lines = dataset!!.readLines()
        val head = lines.first().split('\t')
        val rows = lines.drop(1).map { l -> head.zip(l.split('\t')).toMap() }.filter { it["set"] == set && it["exclude"].isNullOrEmpty() }
        System.getenv("HUANGER_JUDGE_DUMP")?.let { d -> return dump(rows, root, File(d).also { it.mkdirs() }) }
        val base = System.getenv("HUANGER_JUDGE_BASE")
        val token = System.getenv("HUANGER_JUDGE_TOKEN_FILE")?.let { File(it).readText().trim() }
        val http = OkHttpClient.Builder().callTimeout(150, TimeUnit.SECONDS).readTimeout(150, TimeUnit.SECONDS).build()
        val model = base?.let {
            OpenAiCompatModel(it, token, modelName, Capabilities(toolCalls = false, vision = true, contextTokens = 32_000, reasoning = false),
                http, roleHeader = "X-Huanger-Role")
        }
        val inTok = AtomicLong(); val outTok = AtomicLong(); val ms = AtomicLong()
        val gate = Semaphore((System.getenv("HUANGER_JUDGE_PARALLEL") ?: "3").toInt())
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
        val out = StringBuilder("run\tset\tcls\tenv_issue\tapp\ttask\thuman\told\tnew\tscreen_verdict\tsuperlative\treason\n")
        val pairsOld = mutableListOf<Pair<String, String>>(); val pairsNew = mutableListOf<Pair<String, String>>()
        val byClassNew = linkedMapOf<String, MutableList<Pair<String, String>>>()
        var envTotal = 0; var envLeaked = 0
        for ((r, o) in results) {
            val verdict = o?.s("verdict")
            o?.let { inTok.addAndGet(it.s("in")?.toLong() ?: 0); outTok.addAndGet(it.s("out")?.toLong() ?: 0); ms.addAndGet(it.s("ms")?.toLong() ?: 0) }
            // JG-7 口径: uncertain 单独算 uncertain,不再算 done;看屏返回 null 单列 unjudged,不进分子分母
            val new = when (verdict) { "done" -> "done"; "uncertain" -> "uncertain"; "wrong" -> "wrong"; "not_done" -> "not_done"; else -> "unjudged" }
            val cls = r["cls"].orEmpty().ifBlank { "未分类" }
            val envIssue = r["env_issue"].equals("true", ignoreCase = true)
            if (envIssue) {
                envTotal++
                if (new == "done") envLeaked++
            }
            val human = r.getValue("human")
            pairsOld += human to r.getValue("old"); pairsNew += human to new
            byClassNew.getOrPut(cls) { mutableListOf() } += human to new
            out.append(listOf(r["run"], set, cls, envIssue.toString(), r["app"], r["task"], human, r["old"], new, verdict.orEmpty(), o?.s("superlative").orEmpty(),
                o?.s("reason").orEmpty().replace('\t', ' ').replace('\n', ' ')).joinToString("\t")).append('\n')
        }
        File(cacheFile.path.removeSuffix(".jsonl") + ".$set.rescore.tsv").writeText(out.toString())
        val n = results.count { it.second != null }
        println("[$set] 判了 $n/${rows.size};旧:${metrics(pairsOld)};新:${metrics(pairsNew)};环境问题=$envTotal(误判done=$envLeaked)")
        println(classReport(byClassNew))
        if (n > 0) println("[$set] 平均每次 输入 ${inTok.get() / n} token、输出 ${outTok.get() / n} token、${ms.get() / n} ms(只算本次真调的,缓存里的照记)")
    }

    internal companion object {
        fun metrics(p: List<Pair<String, String>>): String {
            val judged = p.filter { it.second != "unjudged" }
            val unjudged = p.size - judged.size
            val uncertain = judged.count { it.second == "uncertain" }
            val agree = judged.count { it.first == it.second }
            val passed = judged.filter { it.second == "done" }
            val rejected = judged.filter { it.second != "done" && it.second != "uncertain" }
            val wrongPool = judged.filter { it.second == "wrong" }
            val notDonePool = judged.filter { it.second == "not_done" }
            val leak = passed.count { it.first != "done" }
            val kill = rejected.count { it.first == "done" }
            val wrongKill = wrongPool.count { it.first == "done" }
            val notDoneKill = notDonePool.count { it.first == "done" }
            fun pct(a: Int, b: Int) = if (b == 0) "-" else "%d/%d=%.1f%%".format(a, b, 100.0 * a / b)
            return "一致 ${pct(agree, judged.size)} 放过 ${pct(leak, passed.size)} 错杀 ${pct(kill, rejected.size)} (wrong ${pct(wrongKill, wrongPool.size)}, not_done ${pct(notDoneKill, notDonePool.size)}) uncertain=$uncertain unjudged=$unjudged"
        }

        /** 输出每个类(cls)的判 done 数与误杀率,供回归集验收核对。 */
        fun classReport(byClass: Map<String, List<Pair<String, String>>>): String = buildString {
            appendLine("cls\ttotal\tdone_pred\thuman_done\tfalse_kill\tfalse_kill_rate")
            for ((cls, items) in byClass.entries.sortedBy { it.key }) {
                val donePred = items.count { it.second == "done" }
                val humanDone = items.count { it.first == "done" }
                val falseKill = items.count { it.first == "done" && it.second != "done" }
                val rate = if (humanDone == 0) "-" else "%.1f%%".format(100.0 * falseKill / humanDone)
                appendLine("$cls\t${items.size}\t$donePred\t$humanDone\t$falseKill\t$rate")
            }
        }.trimEnd()
    }

    private class Case(val dir: File, val events: List<RunEvent>, val goal: String, val rubric: String?)

    private fun load(r: Map<String, String>, root: File): Case {
        val evalDir = File(root, r.getValue("dir"))
        val scores = File(evalDir, "scores.jsonl").readLines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }
        val ids = scores.mapNotNull { it.s("id") }
        val id = r["task"]?.takeIf { it in ids } ?: ids.last()
        val dir = File(evalDir, "$id/run")
        val events = File(dir, "events.jsonl").takeIf { it.isFile }?.readLines()?.mapNotNull { runCatching { RunEvent.decode(it) }.getOrNull() }.orEmpty()
            .let { if (System.getenv("HUANGER_JUDGE_RETEXT") == "1") retext(it, dir) else it }
        // 0732 period-judge:HUANGER_JUDGE_TASKS=<题目 json 目录> 时把题注「办成：」一栏作为 <rubric> 喂进去(App 里没有题注,不受影响)
        val rubric = System.getenv("HUANGER_JUDGE_TASKS")?.let { d -> File(d, "${r["task"]}.json").takeIf { it.isFile } }
            ?.let { f -> runCatching { Json.parseToJsonElement(f.readText()).jsonObject.s("note") }.getOrNull() }?.let(RunJudge::rubricOf)
        return Case(dir, events, events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty(), rubric)
    }

    /** 每次读屏的文字换成现在的 [screenText] 从那一刻的界面树重拼的;旧文字里树存档没有的行(零尺寸节点、文字识别)照样留着。 */
    private fun retext(events: List<RunEvent>, dir: File): List<RunEvent> {
        val trees = File(dir, "screens").listFiles { f -> f.name.endsWith(".tree.json") }.orEmpty().sortedBy { it.name }
            .map { f -> f.readText().let { (Json.parseToJsonElement(it).jsonObject.s("atMs")?.toLongOrNull() ?: 0L) to it } }
        if (trees.isEmpty()) return events
        fun flat(t: String) = t.replace(Regex("\\s+"), " ").trim()
        return events.map { e ->
            if (e !is RunEvent.Observed || e.kind != "read" || e.source != "phone") return@map e
            val tree = trees.lastOrNull { it.first <= e.atMs }?.second ?: return@map e
            val fresh = screenText(ai.xianhuang.agent.core.cap.phone.pagerule.Loaders.tree(tree))
            if (fresh.isEmpty() || fresh.lineSequence().first() != e.text.lineSequence().first()) return@map e
            val has = " ${flat(fresh)} "
            val rest = e.text.lines().filter { it.isNotBlank() && " ${flat(it)} " !in has }
            e.copy(text = (listOf(fresh) + rest).joinToString("\n"))
        }
    }

    /** 不调模型,把每条会交给判分模型的文字和图写出来看。图的标签照 [RunJudge] 真发的那条消息取。 */
    private fun dump(rows: List<Map<String, String>>, root: File, out: File) = runBlocking {
        for (r in rows) {
            val c = load(r, root)
            var sent = ""
            val capture = object : ChatModel {
                override val name = "dump"
                override val capabilities = Capabilities(toolCalls = false, vision = true, contextTokens = 32_000, reasoning = false)
                override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                    if (sent.isEmpty()) sent = messages.last().parts.joinToString("\n") { p -> if (p is Part.Text) p.text else "[图]" }
                    return ModelReply(listOf(Part.Text("{\"reason\":\"\",\"verdict\":\"done\"}")), ai.xianhuang.agent.core.model.StopReason.EndTurn, null)
                }
            }
            RunJudge(capture).judgeAttempt(c.goal, c.events, screenshot = { n -> shot(c.dir, n) }, rubric = c.rubric)
            File(out, r.getValue("run").replace('#', '-') + ".txt").writeText(sent)
        }
        println("写出 ${rows.size} 份材料到 $out")
    }

    private fun shot(dir: File, n: Int): ByteArray? = File(dir, "screens/%04d.jpg".format(n)).takeIf { it.isFile }?.readBytes()

    private suspend fun judgeOne(r: Map<String, String>, root: File, inner: ChatModel): JsonObject {
        val run = r.getValue("run")
        val c = load(r, root)
        if (c.events.isEmpty()) return buildJsonObject { put("run", run); put("verdict", "") ; put("reason", "没有运行记录") }
        val t0 = System.currentTimeMillis()
        val model = Recording(inner)
        val attempt = RunJudge(model, timeoutMs = 150_000).judgeAttempt(c.goal, c.events,
            screenshot = { n -> shot(c.dir, n) }, shrink = ::shrink, rubric = c.rubric, closeUp = ::closeUp)
        val res = attempt.result
        return buildJsonObject {
            put("run", run); put("verdict", res?.verdict?.wire.orEmpty()); put("superlative", res?.superlative.orEmpty()); put("reason", res?.reason.orEmpty())
            put("failure", attempt.failure.orEmpty())
            attempt.closer?.let { c -> put("closer", "${c.shot} ${c.first.wire} ${c.failure.orEmpty()}".trim()) }
            put("ms", (System.currentTimeMillis() - t0).toString())
            put("in", model.calls.sumOf { it.input }.toString()); put("out", model.calls.sumOf { it.output }.toString())
            put("calls", model.calls.size.toString())
            put("callMs", model.calls.joinToString(",") { it.ms.toString() }); put("callImages", model.calls.joinToString(",") { it.images.toString() })
            put("raws", buildJsonArray { model.calls.forEach { add(JsonPrimitive(it.raw)) } })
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
        return jpeg(out)
    }

    /** 和 App 的近看一样:原图按 [RunJudge.closeUpBoxes] 切段,不缩。 */
    private fun closeUp(b: ByteArray): List<ByteArray> {
        val img = ImageIO.read(b.inputStream()) ?: return emptyList()
        fun px(n: Int, size: Int) = Math.round(n * (size - 1) / 999.0).toInt()
        return RunJudge.closeUpBoxes(img.width, img.height).map { (l, t, r, btm) ->
            val x = px(l, img.width); val y = px(t, img.height)
            val w = px(r, img.width) - x + 1; val h = px(btm, img.height) - y + 1
            val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            out.createGraphics().apply { drawImage(img.getSubimage(x, y, w, h), 0, 0, null); dispose() }
            jpeg(out, 0.9f)
        }
    }

    /** 质量和 App 一致(BitmapImageOps.toJpeg 默认 80)。 */
    private fun jpeg(img: BufferedImage, quality: Float = 0.8f): ByteArray {
        val w = ImageIO.getImageWritersByFormatName("jpg").next()
        val p = w.defaultWriteParam.apply { compressionMode = javax.imageio.ImageWriteParam.MODE_EXPLICIT; compressionQuality = quality }
        return ByteArrayOutputStream().also { o ->
            ImageIO.createImageOutputStream(o).use { w.output = it; w.write(null, javax.imageio.IIOImage(img, null, null), p) }
            w.dispose()
        }.toByteArray()
    }

    /** 包一层真模型:记下每次请求的原始回复、用量和耗时;网络和限流出错重试两次(判分本身的超时另算)。 */
    private class Recording(private val inner: ChatModel) : ChatModel {
        override val name get() = inner.name
        override val capabilities get() = inner.capabilities
        class Call(val raw: String, val ms: Long, val input: Int, val output: Int, val images: Int)
        val calls = java.util.concurrent.CopyOnWriteArrayList<Call>()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            var last: Exception? = null
            repeat(3) { attempt ->
                val t0 = System.currentTimeMillis()
                try {
                    val r = inner.complete(system, messages, tools)
                    calls += Call(r.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }, System.currentTimeMillis() - t0,
                        r.usage?.inputTokens ?: 0, r.usage?.outputTokens ?: 0, messages.sumOf { m -> m.parts.count { it is Part.Image } })
                    return r
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    last = e
                    kotlinx.coroutines.delay(5_000L * (attempt + 1))
                }
            }
            throw last!!
        }
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
}
