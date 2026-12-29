package ai.xianhuang.agent.settings

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.core.screentrace.ScreenTraceStore
import ai.xianhuang.agent.core.screentrace.TraceScrub
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * 任务结束后把本机存的屏图原料(去隐私的界面骨架,见 docs/dev/screen-trace.md「上传」)传给后端(0.7.2.2)。
 *
 * 传之前每份骨架再按最严的一档过一遍([TraceScrub.strictBody]:字只留内置界面词),编号的最后一段按这份正文重算;本机落盘的那份不动。
 * 动作日志只留后端认的那几个键,运行内的序号换成骨架的上传编号。不带运行编号、任务原话、账号、输入的字。
 *
 * - [enabled] 为 false(服务端没下发 `report.traces = true`,默认就是这样)时什么都不做:不读本机文件,也不发请求。
 * - 只在不计流量的网络([unmetered],Wi-Fi)下传;在后台做,不占任务线程。
 * - 先问后端缺哪些(`POST /screen-trace/have`),只传缺的(`POST /screen-trace/batch`);问过、传过的记在 [stateFile],不重问不重传。
 * - 一次任务结束最多 [MAX_REQUESTS] 个请求,没传完的留给下一次任务结束;失败静默、不重试。
 * - 后端回 `recorded:false`(开关关着、今天的额度用完)或有骨架被以 limit / full 退回:当天不再传。
 * - 后端没有这个接口(404):本进程不再传,直到 [resume](下次收到开关)。
 */
class ScreenTraceUploader(
    private val scope: CoroutineScope,
    private val enabled: () -> Boolean,
    private val unmetered: () -> Boolean,
    private val store: () -> ScreenTraceStore,
    /** 记「问过传过哪些骨架(和它们的上传编号)、动作日志传到哪一行、哪天被叫停」的小文件(不放在骨架目录里)。 */
    private val stateFile: File,
    private val brand: () -> String,
    private val model: () -> String?,
    private val sdk: () -> Int,
    /** 发请求(路径、请求体);没登录返回 null(不发)。 */
    private val post: suspend (String, JsonObject) -> JsonObject?,
    /** 今天的日期(本机时区),只用来记「当天不再传」。 */
    private val today: () -> String = { java.time.LocalDate.now().toString() },
) {
    @Volatile private var paused = false
    /** 哪天被后端叫停的(和 [State.stopDay] 一样,读过记号文件后才有)。 */
    @Volatile private var stopDay: String? = null
    private val busy = Mutex()

    /** 收到新的服务端开关:之前因为 404 停下的可以再试(当天被叫停的要等到第二天)。 */
    fun resume() { paused = false }

    /** 任务结束时调;返回有没有去传(开关关着、已停、不是 Wi-Fi 时为 false,此时一个请求都不会发)。 */
    fun taskEnded(): Boolean {
        if (!ready()) return false
        scope.launch { runCatching { send() }.onFailure { if (it is CancellationException) throw it } }
        return true
    }

    private fun ready() = !paused && stopDay.let { it == null || it != today() } &&
        runCatching(enabled).getOrDefault(false) && runCatching(unmetered).getOrDefault(false)

    /** 这一份要传的样子:[id] 上传编号,[body] 最严一档的正文;[cost] 是它放进请求体后占的字节数。 */
    private class Item(val local: List<String>, val id: String, val body: String, val app: Metas.App) {
        val cost: Int = JsonPrimitive(body).toString().toByteArray().size + id.length + 160
    }

    /** 传一轮;返回发了几个请求。 */
    internal suspend fun send(): Int = busy.withLock {
        if (!ready()) return 0
        val s = store()
        val state = State.load(stateFile)
        stopDay = state.stopDay
        if (!ready()) return 0
        var requests = 0
        var dirty = false
        fun stopToday() { state.stopDay = today(); stopDay = state.stopDay; dirty = true }
        // 发一个请求;没登录(没发出去)、后端说不记:返回 null,这一轮到此为止
        suspend fun call(path: String, body: JsonObject): JsonObject? {
            requests++
            val r = post(path, body) ?: run { requests--; return null }
            if ((r["recorded"] as? JsonPrimitive)?.booleanOrNull == false) { stopToday(); return null }
            return r
        }
        try {
            val all = s.ids()
            val metas = Metas(s.metaLines())
            val ids = Ids(s, state)
            // 没问过的骨架:先各自算出上传的样子(读不到、不是骨架、太大、没有登记的不传,也不再问)
            val items = LinkedHashMap<String, Item>()
            for (local in all.filter { it !in state.sent }.take(MAX_HAVE)) {
                val app = metas.of(local)
                val strict = s.read(local)?.let(TraceScrub::strictBody)
                if (app == null || strict == null || strict.toByteArray().size > MAX_ITEM_BYTES) { state.sent[local] = SKIPPED; dirty = true; continue }
                val up = ScreenTraceStore.reId(local, strict)
                ids.note(local, up)
                // 本机两份骨架(落盘时留的字不一样)按最严一档可能是同一份:只传一次
                items[up] = Item(items[up]?.local.orEmpty() + local, up, strict, items[up]?.app?.merge(app) ?: app)
            }
            var missing = emptyList<Item>()
            if (items.isNotEmpty()) {
                val r = call("/screen-trace/have", JsonObject(mapOf("ids" to JsonArray(items.keys.map(::JsonPrimitive))))) ?: return requests
                val miss = (r["missing"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet().orEmpty()
                // 后端已经有的(和它不收的:写法不对、不收的包)记成问过,以后不再问
                for (it in items.values.filter { it.id !in miss }) state.done(it)
                missing = items.values.filter { it.id in miss }
                dirty = true
            }
            var edges = edges(s, state, metas, ids)
            // 这一段日志里没有能传的行:只把读到哪记下,不为它发请求
            if (edges.lines.isEmpty() && edges.moved(state)) { state.keep(edges); dirty = true }
            while (requests < MAX_REQUESTS && (missing.isNotEmpty() || edges.lines.isNotEmpty())) {
                val batch = ArrayList<Item>()
                var bytes = edges.bytes
                for (it in missing) {
                    if (batch.size >= MAX_ITEMS || bytes + it.cost > MAX_BATCH_BYTES && batch.isNotEmpty()) break
                    bytes += it.cost; batch += it
                }
                val r = call("/screen-trace/batch", buildJsonObject {
                    put("brand", brand()); put("model", model()); put("sdk", sdk())
                    put("items", JsonArray(batch.map { it.json() })); put("edges", JsonArray(edges.lines))
                }) ?: return requests
                // 退回的:今天的额度或全库到顶(limit / full)的明天再传,并且当天不再传;别的原因这一份以后也不用再传
                val later = (r["rejected"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    .filter { it.str("reason") in RETRY_LATER }.mapNotNull { it.str("id") }.toSet()
                for (it in batch) if (it.id !in later) state.done(it)
                missing = missing - batch.toSet()
                state.keep(edges)
                dirty = true
                if (later.isNotEmpty() || (r["rejected"] as? JsonArray).orEmpty().any { (it as? JsonObject)?.str("reason") in RETRY_LATER }) { stopToday(); return requests }
                edges = edges(s, state, metas, ids)
                if (edges.lines.isEmpty() && edges.moved(state)) state.keep(edges)
            }
            // 本机已经删掉的骨架不用再记着
            if (dirty) state.sent.keys.retainAll(all.toSet())
        } catch (e: CancellationException) {
            throw e
        } catch (e: HuangerError) {
            if (e.status == 404) paused = true
        } catch (_: Exception) {
            // 网络错误、限流:静默,下次任务结束再说
        } finally {
            if (dirty) state.save(stateFile)
        }
        requests
    }

    private fun Item.json() = buildJsonObject {
        put("id", id); put("package", app.pkg); put("versionName", app.versionName); put("versionCode", app.versionCode); put("body", body)
        if (app.personal) put("personalPage", true)
        if (app.forbidden) put("forbiddenPage", true)
    }

    /** 本机编号 → 上传编号。问过的查记号文件;没问过的现算(读那份骨架,按最严一档过一遍);本机已经删掉又没记过的为 null。 */
    private class Ids(private val s: ScreenTraceStore, private val state: State) {
        private val seen = HashMap<String, String?>()
        fun note(local: String, up: String) { seen[local] = up }
        fun of(local: String): String? = seen.getOrPut(local) {
            when (val known = state.sent[local]) {
                null -> s.read(local)?.let(TraceScrub::strictBody)?.let { ScreenTraceStore.reId(local, it) }
                SAME -> local
                SKIPPED -> null
                else -> known
            }
        }
    }

    /** [next] 读到的偏移;[last]、[mark] 是读到的最后一行的起点和摘要(下次用来核对偏移还作不作数)。 */
    private class Edges(val lines: List<JsonObject>, val bytes: Int, val next: Long, val last: Long, val mark: String?) {
        fun moved(st: State) = next != st.edgeOffset || mark != st.edgeMark
    }

    /**
     * 这次要传的动作日志:从上次读到的地方起,最多 [MAX_EDGES] 行能传的;只留后端认的键,运行内的序号换成骨架的上传编号。
     * `target` 行(点的是哪个控件)自己没有前后屏,按同一次运行同一个动作的 `act` 行补上;补不上、两头都对不上骨架的不传。
     */
    private fun edges(s: ScreenTraceStore, state: State, metas: Metas, ids: Ids): Edges {
        val from = resumeAt(s, state)
        val raw = s.edgeLines(from, MAX_EDGE_LINES).lines
        val parsed = raw.map { l -> runCatching { JSON.parseToJsonElement(l) as? JsonObject }.getOrNull() }
        // 这一段里的 act 行:同一个动作的 target 行借它的前后屏
        val acts = HashMap<String, Pair<String?, String?>>()
        for (o in parsed) if (o != null && o.str("kind") == "act") metas.ends(o, ids).let { e -> actKeys(o).forEach { acts[it] = e } }
        val out = ArrayList<JsonObject>()
        var bytes = 0
        var next = from
        var last = state.edgeLast.takeIf { from == state.edgeOffset } ?: 0L
        var mark = state.edgeMark.takeIf { from == state.edgeOffset }
        for ((i, line) in raw.withIndex()) {
            if (out.size >= MAX_EDGES || bytes > MAX_EDGE_BYTES) break
            last = next; mark = ScreenTraceStore.sha12(line)
            next += line.toByteArray().size + 1
            val o = parsed[i] ?: continue
            val kind = o.str("kind") ?: continue
            val (a, b) = if (kind == "act") metas.ends(o, ids) else actKeys(o).firstNotNullOfOrNull { acts[it] } ?: (null to null)
            // 前后屏都对不上骨架、也不是打开 App 的动作:后端用不上,不传
            if (a == null && b == null && o["launch"] == null) continue
            val e = buildJsonObject {
                // 早先落盘的动作日志里 `id`、`role` 还没把过关:离开本机前再核一遍,不合的不带
                // `args` 里模型填的 ref / direction / key 同样再核一遍,不合的只去掉那一个键
                for (k in EDGE_KEEP) o[k]?.let { if (k == "args") put(k, TraceScrub.safeArgs(it)) else if (edgeIdentOk(k, it)) put(k, it) }
                a?.let { put("from", it) }
                b?.let { put("to", it) }
            }
            out += e; bytes += e.toString().toByteArray().size
        }
        return Edges(out, bytes, next, last, mark)
    }

    /**
     * 从哪接着读动作日志。日志超量时会丢掉前一半,之后又会长回来,光看长度认不出来:所以记着上次读到的最后一行,
     * 它还在原处就接着读;不在原处就在日志里找它,从它后面接着读;找不到(已经被丢掉)就从头读。
     * 找不到时可能重传几行(后端内容相同的只加次数),但不会漏、不会从半行读起。
     */
    private fun resumeAt(s: ScreenTraceStore, state: State): Long {
        val mark = state.edgeMark ?: return 0L
        if (state.edgeOffset <= 0) return 0L
        val probe = s.edgeLines(state.edgeLast, 1)
        if (!probe.rewound && probe.next == state.edgeOffset && probe.lines.singleOrNull()?.let(ScreenTraceStore::sha12) == mark) return state.edgeOffset
        var pos = 0L
        for (line in s.edgeLines(0, Int.MAX_VALUE).lines) {
            pos += line.toByteArray().size + 1
            if (ScreenTraceStore.sha12(line) == mark) return pos
        }
        return 0L
    }

    /** 读屏登记:编号 → 包、版本和页面记号;(运行, 序号) → 编号。 */
    private class Metas(lines: List<String>) {
        class App(val pkg: String, val versionName: String?, val versionCode: Long?, val personal: Boolean, val forbidden: Boolean) {
            fun merge(o: App) = App(pkg, versionName, versionCode, personal || o.personal, forbidden || o.forbidden)
        }
        private val apps = HashMap<String, App>()
        private val runs = HashMap<String, java.util.TreeMap<Int, String>>()

        init {
            for (l in lines) {
                val o = runCatching { JSON.parseToJsonElement(l) as? JsonObject }.getOrNull() ?: continue
                val id = o.str("id") ?: continue
                val pkg = o.str("package") ?: continue
                fun flag(k: String) = (o[k] as? JsonPrimitive)?.booleanOrNull == true
                val app = App(pkg, o.str("versionName"), (o["versionCode"] as? JsonPrimitive)?.longOrNull, flag("personalPage"), flag("forbiddenPage"))
                apps[id] = apps[id]?.merge(app) ?: app
                val run = o.str("run") ?: continue
                val seq = (o["seq"] as? JsonPrimitive)?.intOrNull ?: continue
                runs.getOrPut(run) { java.util.TreeMap() }[seq] = id
            }
        }

        fun of(id: String): App? = apps[id]

        /** 一行 act 的前后屏(上传编号);对不上骨架的那一头为 null。 */
        fun ends(o: JsonObject, ids: Ids): Pair<String?, String?> {
            val seqs = o.str("run")?.let { runs[it] }
            fun int(k: String) = (o[k] as? JsonPrimitive)?.intOrNull
            val from = int("fromSeq")?.let { seqs?.get(it) }
            // 动作期间读到的最后一屏;期间没读屏,就是 afterSeq 之后的下一屏
            val to = int("toSeq")?.let { seqs?.get(it) }
                ?: int("afterSeq")?.takeIf { o["toSeq"] == null && o["toSkipped"] == null }?.let { seqs?.higherEntry(it)?.value }
            return from?.let(ids::of) to to?.let(ids::of)
        }
    }

    private class State(val sent: MutableMap<String, String>, var edgeOffset: Long, var edgeLast: Long, var edgeMark: String?, var stopDay: String?) {
        fun keep(e: Edges) { edgeOffset = e.next; edgeLast = e.last; edgeMark = e.mark }
        fun done(it: Item) { for (l in it.local) sent[l] = if (l == it.id) SAME else it.id }

        fun save(f: File) {
            runCatching {
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(buildJsonObject {
                    put("sent", JsonObject(sent.mapValues { JsonPrimitive(it.value) }))
                    put("edges", edgeOffset); put("edgesLast", edgeLast); put("edgesMark", edgeMark); put("stopDay", stopDay)
                }.toString())
                if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
            }
        }

        companion object {
            fun load(f: File): State = runCatching {
                val o = JSON.parseToJsonElement(f.readText()) as JsonObject
                State(
                    (o["sent"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.orEmpty().toMap().toMutableMap(),
                    (o["edges"] as? JsonPrimitive)?.longOrNull ?: 0, (o["edgesLast"] as? JsonPrimitive)?.longOrNull ?: 0,
                    o.str("edgesMark"), o.str("stopDay"),
                )
            }.getOrElse { State(mutableMapOf(), 0, 0, null, null) }
        }
    }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }
        private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        /** 同一个动作的 act 行和 target 行怎么对上:同一次运行里的同一个调用,没有调用编号的按同一步。 */
        private fun actKeys(o: JsonObject): List<String> {
            val run = o.str("run") ?: return emptyList()
            return listOfNotNull(o.str("call")?.let { "$run|c|$it" }, (o["step"] as? JsonPrimitive)?.intOrNull?.let { "$run|s|$it|${o.str("tool")}" })
        }

        /**
         * 动作日志里传给后端的键(契约 8.4;`from`、`to` 另加)。运行编号、步号、运行内的序号、调用编号这些本机记账用的不传。
         * `args` 落盘时就只有编号、坐标、方向这类结构([ai.xianhuang.agent.core.screentrace.ScreenTraceRecorder])。
         */
        private fun edgeIdentOk(k: String, v: kotlinx.serialization.json.JsonElement): Boolean {
            if (k != "id" && k != "role") return true
            val s = (v as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content ?: return v is kotlinx.serialization.json.JsonNull
            return if (k == "id") ai.xianhuang.agent.core.screentrace.TraceScrub.safeResourceId(s) != null else ai.xianhuang.agent.core.screentrace.TraceScrub.safeRole(s) != null
        }

        private val EDGE_KEEP = listOf("kind", "tool", "changed", "effective", "launch", "args", "role", "id", "bounds", "ordinal", "unique", "page", "control", "toPage")

        /** 这些原因退回的骨架明天再传(今天的额度、全库今天的上限);别的原因以后也不用再传。 */
        private val RETRY_LATER = setOf("limit", "full")

        /** 记号文件里的值:上传编号和本机编号一样 / 这一份不传。别的值就是上传编号。 */
        private const val SAME = ""
        private const val SKIPPED = "-"

        /** 一次任务结束最多发几个请求(1 次问缺哪些 + 最多 3 包)。 */
        const val MAX_REQUESTS = 4
        const val MAX_HAVE = 200
        const val MAX_ITEMS = 50
        const val MAX_ITEM_BYTES = 64 * 1024
        /** 整包上限 1 MB(按放进请求体转义后的字节数算),留出信封的余量。 */
        const val MAX_BATCH_BYTES = 900 * 1024
        /** 一包最多带几行动作。 */
        const val MAX_EDGES = 200
        const val MAX_EDGE_BYTES = 96 * 1024
        /** 一次从日志里最多读几行来挑。 */
        const val MAX_EDGE_LINES = 2000
        const val STATE_FILE = "screen-trace-sent.json"
    }
}
