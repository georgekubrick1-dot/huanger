package ai.xianhuang.agent.core.screentrace

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.record.ScreenTraceSink
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.LocalDate

/** 本机的事实:品牌(小写的 Build.MANUFACTURER)、机型、系统 API 级别,和按包名查已装 App 的版本。查不到就是 null,不猜。 */
class TraceDevice(val brand: String, val model: String?, val sdk: Int?, val app: (String) -> TraceApp?)

class TraceApp(val versionName: String?, val versionCode: Long?)

/**
 * 屏图原料记录器:任务每次手机读屏,存一份去隐私的界面骨架,发布后用来离线建 App 页面图(有哪些页、点哪去哪)。
 * 这里只存本机;传不传由宿主另管(服务端开关 `report.traces`,默认不传,见 docs/dev/screen-trace.md)。
 *
 * 用法:宿主建一个(整个 App 一个),每次任务 [forRun] 取一个 [RunTrace]:它是 [ScreenTraceSink](收读屏树,就是评测落盘用的那份
 * `ScreenTreeJson.encode(...).toString()`),也是 [ScreenTraceEvents](收运行事件,记「从哪页做了什么到了哪页」)。
 * 拿不到运行编号的地方可以直接把记录器当 [ScreenTraceSink] 用:序号不接着上一次(+1)就算换了一次运行,这样只有屏、没有边;
 * 并行任务时两个任务的读屏会被切成很多小段(段内仍然对)。所以能给运行编号就用 [forRun]。
 * - [enabled] 为假时什么都不做:不解析、不建目录、不写一个字节。默认关,由宿主的开关决定。
 * - 不记的:[TracePackages] 里的包、系统防截屏保护的屏;这些页上的动作也不记。付款、输密码、验证码这类页和 [forbiddenPage] 认出的
 *   禁区页(安全闸里的付款页、确认页;宿主用页面卡片认,见 App 的 `ScreenTraceHost`)照常记,禁区页在登记里带 `forbiddenPage`。
 * - 去隐私在 [scrub] 里做(见 [TraceScrub]),落盘的只有去隐私后的骨架。
 * - [execute] 用来把活挪到后台线程(读屏在任务线程上,不能被写盘拖慢);默认就地执行。出任何错都吞掉。
 */
class ScreenTraceRecorder(
    private val store: ScreenTraceStore,
    private val device: TraceDevice,
    private val enabled: () -> Boolean,
    private val forbiddenPage: (ScreenSnapshot) -> Boolean = { false },
    private val scrub: TraceScrub = TraceScrub(),
    private val today: () -> String = { LocalDate.now().toString() },
    private val execute: (() -> Unit) -> Unit = { it() },
) : ScreenTraceSink {
    fun forRun(runId: String): RunTrace = RunTrace(runId)

    private var auto: RunTrace? = null
    private var autoSeq = 0
    private var autoRuns = 0

    override fun screen(seq: Int, treeJson: String) {
        if (!enabled()) return
        val run = synchronized(this) {
            val cur = auto?.takeIf { seq == autoSeq + 1 } ?: RunTrace("auto-${java.lang.Long.toString(System.currentTimeMillis(), 36)}-${++autoRuns}").also { auto = it }
            autoSeq = seq
            cur
        }
        run.screen(seq, treeJson)
    }

    /** 全部删掉(用户清数据、关掉这项功能时)。 */
    fun clear() = store.clear()

    inner class RunTrace internal constructor(private val runId: String) : ScreenTraceSink, ScreenTraceEvents {
        /** 这次运行里读过的屏:序号、读屏时刻、存没存下来、读屏编号的摘要。只留最近 [RECENT] 屏,只在内存里。 */
        private inner class Seen(val seq: Int, val atMs: Long, val stored: Boolean, val snap: String?)

        private val lock = Any()
        private val screens = ArrayDeque<Seen>()
        @Volatile private var reply: RunEvent.ModelReply? = null

        override fun screen(seq: Int, treeJson: String) {
            if (!enabled()) return
            val arrived = System.currentTimeMillis()
            execute { runCatching { record(seq, treeJson, arrived) } }
        }

        private fun record(seq: Int, treeJson: String, arrived: Long) {
            val tree = runCatching { JSON.parseToJsonElement(treeJson) as? JsonObject }.getOrNull()
            val id = tree?.let { keep(it, seq) }
            val seen = Seen(seq, (tree?.get("atMs") as? JsonPrimitive)?.longOrNull ?: arrived, id != null, tree?.str("snapshotId")?.let(ScreenTraceStore::sha12))
            synchronized(lock) { screens.addLast(seen); while (screens.size > RECENT) screens.removeFirst() }
        }

        /** 去隐私并落盘,返回骨架编号;这一屏不记返回 null。 */
        private fun keep(tree: JsonObject, seq: Int): String? {
            val pkg = tree.str("package")
            // 先按包名挡掉:不记的包连还原成页面都不做
            if (pkg == null || TracePackages.excluded(pkg)) return null
            // 系统防截屏保护的屏(读屏树带 protected 时)不记
            if ((tree["protected"] as? JsonPrimitive)?.booleanOrNull == true) return null
            // 安全闸认出的禁区页(付款页、确认页)照记,在登记里打个记号,离线建图时知道走到这里就该停
            val forbidden = runCatching { forbiddenPage(TraceTree.snapshot(tree)) }.getOrDefault(false)
            val kept = scrub.scrub(tree) as? TraceScrub.Result.Kept ?: return null
            val app = runCatching { device.app(pkg) }.getOrNull()
            val id = store.put(pkg, app?.versionName, device.brand, device.sdk, kept.tree.toString()) ?: return null
            store.meta(buildJsonObject {
                put("id", id); put("file", "$id.json"); put("format", "tree"); put("package", pkg)
                put("brand", device.brand); put("model", device.model); put("sdk", device.sdk)
                put("versionName", app?.versionName); put("versionCode", app?.versionCode)
                put("date", today()); put("source", "本机 $runId 第${seq}步")
                put("run", runId); put("seq", seq)
                if (kept.personalPage) put("personalPage", true)
                if (forbidden) put("forbiddenPage", true)
            })
            return id
        }

        /**
         * 边的原料:把这次运行的事件交进来(宿主把运行记录的接收方套一层 [withScreenTrace] 即可),只看三种:
         * - `model_reply`:记住这一步模型调的手机工具和它的参数(只在内存里,用来查动作前是哪一屏、点的哪个编号)。
         * - `tool_result`:手机上的每个动作写一行 `act`:从第几屏([fromSeq])做了什么动作到了第几屏(`toSeq`)。
         * - `action_target`(开着回放或录路书时才有):再写一行 `target`:目标控件的类型、资源名、位置、序号,和认出的页面卡片。
         *
         * 落盘的只有结构:工具名、序号、坐标、方向、控件类型和资源名。输入的字、链接、动作理由、控件上的字、读屏编号一概不写
         * (控件上的字要用时,离线按编号或位置到动作前那份骨架里取,那里已经去过隐私)。动作前那一屏没记(不记的包、禁区页)的动作整条不写。
         */
        override fun event(e: RunEvent) {
            if (!enabled()) return
            if (e !is RunEvent.ModelReply && e !is RunEvent.ToolResult && e !is RunEvent.ActionTarget) return
            execute { runCatching { on(e) } }
        }

        private fun on(e: RunEvent) {
            when (e) {
                is RunEvent.ModelReply -> if (e.tool?.startsWith(PHONE) == true) reply = e
                is RunEvent.ToolResult -> act(e)
                is RunEvent.ActionTarget -> target(e)
                else -> Unit
            }
        }

        private fun act(e: RunEvent.ToolResult) {
            if (!e.tool.startsWith(PHONE) || READS.containsMatchIn(e.tool)) return
            val args = reply?.takeIf { e.source == "model" && it.step == e.step && it.tool == e.tool }?.argsJson
                ?.let { runCatching { JSON.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            val launch = args?.str("package")?.takeIf { "launch" in e.tool }
            if ("launch" in e.tool && (launch == null && e.source == "model" || launch != null && TracePackages.excluded(launch))) return
            val snap = args?.str("snapshotId")?.let(ScreenTraceStore::sha12)
            val start = e.atMs - e.durationMs
            val (from, to, last) = synchronized(lock) {
                val from = if ("launch" in e.tool || "open_link" in e.tool) null
                    else (snap?.let { s -> screens.lastOrNull { it.snap == s } } ?: screens.lastOrNull { it.atMs <= start }) ?: return
                // 动作前那一屏没记:这个动作整条不写
                if (from != null && !from.stored) return
                Triple(from, screens.lastOrNull { it.atMs > start && it.atMs <= e.atMs + SLACK_MS }, screens.lastOrNull())
            }
            store.edge(buildJsonObject {
                put("kind", "act"); put("run", runId); put("step", e.step); put("tool", e.tool); put("source", e.source)
                e.callId?.let { put("call", ScreenTraceStore.sha12(it)) }
                from?.let { put("fromSeq", it.seq) }
                // 动作期间读到的最后一屏就是动作后的那一屏;期间没读屏,就是 afterSeq 之后的下一屏
                if (to != null && to.stored) put("toSeq", to.seq)
                if (to != null && !to.stored) put("toSkipped", true)
                put("afterSeq", last?.seq ?: 0)
                e.changed?.let { put("changed", it) }
                launch?.let { put("launch", it) }
                args?.let { a -> put("args", buildJsonObject { for (k in ARG_KEEP) (a[k] as? JsonPrimitive)?.takeIf { (!it.isString || k in ARG_WORDS) && TraceScrub.argOk(k, it) }?.let { put(k, it) } }) }
            })
        }

        private fun target(e: RunEvent.ActionTarget) {
            if (e.protected || e.incomplete) return
            if (e.before.packageName?.let(TracePackages::excluded) == true || e.after.packageName?.let(TracePackages::excluded) == true) return
            val t = e.target
            if (t == null && e.page == null && e.toPage == null) return
            store.edge(buildJsonObject {
                put("kind", "target"); put("run", runId); put("step", e.step); put("tool", e.tool); put("effective", e.effective)
                e.callId?.let { put("call", ScreenTraceStore.sha12(it)) }
                t?.let {
                    // 资源名、role 写法不像标识符或带长数字的不记(网页节点的 DOM id 会带出内容,见 TraceScrub.safeResourceId)
                    TraceScrub.safeRole(it.role)?.let { r -> put("role", r) }; TraceScrub.safeResourceId(it.resourceId)?.let { id -> put("id", id) }
                    put("bounds", JsonArray(it.bounds.map(::JsonPrimitive))); put("ordinal", it.ordinal); put("unique", it.uniqueAtRecord)
                }
                e.page?.let { put("page", it) }; e.control?.let { put("control", it) }; e.toPage?.let { put("toPage", it) }
            })
        }
    }

    companion object {
        private const val RECENT = 64
        private const val SLACK_MS = 50L
        private const val PHONE = "phone_"
        /** 只读不动的手机工具:不算动作。 */
        private val READS = Regex("observe|list_|screenshot|diagnose|intent|find_|read_|wait")
        /**
         * 动作参数里能落盘的键:编号、坐标、方向这类结构;字符串只留 [ARG_WORDS] 里的,而且写法要过 [TraceScrub.argOk]
         * (这三个值是模型填的,不是固定枚举:填了屏上的字、带长数字的不落盘,只去掉那一个键)。
         */
        private val ARG_KEEP = listOf("ref", "x", "y", "startX", "startY", "endX", "endY", "direction", "amount", "pressEnter", "key", "long")
        private val ARG_WORDS = setOf("ref", "direction", "key")
        private val JSON = Json { ignoreUnknownKeys = true }
        private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
}

/** 要运行事件的记录器(边的原料);[ScreenTraceRecorder.RunTrace] 实现它。 */
interface ScreenTraceEvents { fun event(e: RunEvent) }

/**
 * 把运行记录的接收方套一层:事件照常交给原来的接收方,同时交一份给屏图原料([trace] 不认事件或是 null 时原样返回,不套)。
 * 屏图原料那边出错不影响原来的记录。
 */
fun RunSink.withScreenTrace(trace: ScreenTraceSink?): RunSink {
    val t = trace as? ScreenTraceEvents ?: return this
    val inner = this
    return object : RunSink {
        override fun event(e: RunEvent) { inner.event(e); runCatching { t.event(e) } }
        override fun media(mediaId: Int, png: ByteArray) = inner.media(mediaId, png)
        override fun tree(seq: Int, json: String) = inner.tree(seq, json)
    }
}

/** 读屏树的 JSON([ai.xianhuang.agent.core.uistate.ScreenTreeJson] 写出来的)还原成 [ScreenSnapshot],认禁区页用。 */
internal object TraceTree {
    fun snapshot(o: JsonObject): ScreenSnapshot {
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true
        fun JsonObject.bounds() = (this["bounds"] as? JsonArray).orEmpty().map { (it as JsonPrimitive).int }
        fun node(n: JsonObject): UiTreeNode = UiTreeNode(n.s("role") ?: "", n.bounds(), n.s("ref"), text = n.s("text"), description = n.s("desc"),
            hintText = n.s("hint"), resourceId = n.s("id"), clickable = n.b("clickable"), editable = n.b("editable"), scrollable = n.b("scrollable"),
            checked = n.b("checked"), selected = n.b("selected"), children = (n["children"] as? JsonArray).orEmpty().map { node(it as JsonObject) })
        val els = (o["elements"] as? JsonArray).orEmpty().map { it as JsonObject }.map { e ->
            val b = e.bounds()
            UiElement(e.s("ref") ?: "", e.s("role") ?: "", e.s("name") ?: "", (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, e.s("id"), e.b("clickable"), e.b("editable"), e.b("scrollable"))
        }
        val wins = (o["windows"] as? JsonArray).orEmpty().map { it as JsonObject }.map { w ->
            UiWindowTree((w["id"] as? JsonPrimitive)?.intOrNull ?: 0, w.s("type") ?: "application", (w["layer"] as? JsonPrimitive)?.intOrNull ?: 0, w.s("title"), w.s("package"),
                w.b("active"), w.b("focused"), (w["nodes"] as? JsonArray).orEmpty().map { node(it as JsonObject) })
        }
        return ScreenSnapshot(o.s("snapshotId") ?: "snapshot", o.s("package"), els,
            (o["width"] as? JsonPrimitive)?.intOrNull ?: 1080, (o["height"] as? JsonPrimitive)?.intOrNull ?: 2400, windows = wins)
    }
}
