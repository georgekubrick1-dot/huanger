package ai.xianhuang.agent.core.cap.phone.pagerule

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.File
import kotlin.system.exitProcess

/**
 * 规则工具(docs/dev/rule-standard.md):提交规则前的校验([RuleCheckTool])和不占手机的快照回归([SnapshotRegress])。
 * 用的是客户端同一份解析器、选择器和安全闸,所以工具说行的,客户端也是这么读的。命令行入口在 tools/page-rules/。
 */
private val JSON = Json { ignoreUnknownKeys = true }
private val PRETTY = Json { prettyPrint = true; prettyPrintIndent = "  " }

private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.arr(k: String) = (this[k] as? JsonArray).orEmpty()

/** 命令行参数:`--键 值` 可重复,`--开关` 没有值。 */
internal class Args(argv: Array<String>, private val flags: Set<String> = emptySet()) {
    private val values = LinkedHashMap<String, MutableList<String>>()
    val unknown = mutableListOf<String>()

    init {
        var i = 0
        while (i < argv.size) {
            val a = argv[i]
            if (!a.startsWith("--")) { unknown += a; i++; continue }
            val k = a.removePrefix("--")
            if (k in flags) { values.getOrPut(k) { mutableListOf() }; i++ } else {
                val v = argv.getOrNull(i + 1)
                if (v == null) { unknown += a; i++ } else { values.getOrPut(k) { mutableListOf() } += v; i += 2 }
            }
        }
    }

    fun one(k: String) = values[k]?.lastOrNull()
    fun all(k: String) = values[k].orEmpty()
    fun has(k: String) = k in values
    fun keys() = values.keys
}

/**
 * 几个快照库拼在一起按编号查。[labels] 是清单之外的人工标注(快照编号 → 卡片 id 或 `none`),农场库的清单不带标注,
 * 标注放在 tools/page-rules/labels.json;清单里已经写了 `card` 的以清单为准。
 */
class Snapshots(val libs: List<SnapshotLibrary>, labels: Map<String, String> = emptyMap()) {
    val all: List<Pair<SnapshotLibrary, SnapshotEntry>> = libs.flatMap { l ->
        l.entries().map { e -> l to (if (e.card == null && e.id in labels) e.copy(card = labels[e.id]) else e) }
    }
    private val byId = all.associateBy { it.second.id }
    val duplicates: List<String> = all.groupBy { it.second.id }.filter { it.value.size > 1 }.keys.toList()
    operator fun get(id: String): Pair<SnapshotLibrary, SnapshotEntry>? = byId[id]
    val hasFarm: Boolean get() = all.any { it.second.id.startsWith("farm:") }

    companion object {
        /** 随仓样本库总是在;`--snapshots` 给的目录是另外加的库(农场快照库)。`--labels` 不给时读 tools/page-rules/labels.json。 */
        internal fun open(a: Args, f: (String) -> File): Snapshots {
            val dirs = (listOf(f(SnapshotLibrary.BUNDLED)) + a.all("snapshots").map(f)).distinctBy { it.canonicalPath }
            val labelFile = f(a.one("labels") ?: "tools/page-rules/labels.json")
            val labels = if (labelFile.isFile) (JSON.parseToJsonElement(labelFile.readText()) as JsonObject)
                .mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.let { k to it.content } }.toMap() else emptyMap()
            return Snapshots(dirs.map { SnapshotLibrary.open(it) }, labels)
        }
    }
}

/**
 * 校验工具。查:解析问题、编号重复、选择器语法、引用的快照是否存在、核对记录和快照元数据是否一致、禁点词、
 * 版本范围、证据是否缺失、新流是否默认关、流引用的卡片和控件是否存在。
 */
object RuleCheckTool {
    data class Finding(val level: String, val code: String, val where: String, val message: String) {
        val isError get() = level == "error"
        override fun toString() = "${if (isError) "错误" else "警告"} [$code] $where: $message"
    }

    /**
     * `tools/page-rules/baseline.json`:已放行的流(流 id → 评测依据)、证据还没补齐的编号(只许减,不许加)、
     * 已知并接受的问题(`检查项:位置` → 原因,降为警告;只给立标准之前就有的存量用)、
     * 单品牌 App 白名单(包名 → 唯一能装它的品牌;这类 App 的卡片和流按单品牌标准核对,见 rule-standard.md 第 3 节)。
     */
    data class Baseline(
        val flowsOn: Map<String, String> = emptyMap(), val pending: Set<String> = emptySet(), val known: Map<String, String> = emptyMap(),
        val singleBrand: Map<String, String> = emptyMap(),
    ) {
        companion object {
            fun parse(text: String): Baseline {
                val o = JSON.parseToJsonElement(text) as JsonObject
                val flows = (o["flowsOn"] as? JsonObject).orEmpty().mapValues { (it.value as? JsonPrimitive)?.contentOrNull.orEmpty() }
                val p = o["pending"] as? JsonObject
                val pending = listOf("cards", "flows", "rules").flatMap { k -> p?.arr(k).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }
                val known = (o["known"] as? JsonObject).orEmpty().mapValues { (it.value as? JsonPrimitive)?.contentOrNull.orEmpty() }
                // 值可以是 "samsung",也可以是 {"brand":"samsung","why":"…"}
                val single = (o["singleBrand"] as? JsonObject).orEmpty().mapValues { (_, v) ->
                    ((v as? JsonPrimitive)?.contentOrNull ?: ((v as? JsonObject)?.get("brand") as? JsonPrimitive)?.contentOrNull).orEmpty()
                }
                return Baseline(flows, pending.toSet(), known, single)
            }
        }
    }

    /** 目前真机上见过的品牌值(小写的 Build.MANUFACTURER);不在里面的只警告,多半是拼错。 */
    val KNOWN_BRANDS = setOf("xiaomi", "vivo", "oppo", "honor", "samsung", "meizu", "lenovo", "huawei", "realme", "oneplus")

    class Report(val findings: List<Finding>, val missing: Map<String, List<String>>, val stats: Map<String, Int>) {
        val errors get() = findings.filter { it.isError }
        val warnings get() = findings.filterNot { it.isError }
    }

    private val SELECTOR_KEYS = listOf("matches", "anyMatches", "excludeMatches", "frame")

    fun run(rulesText: String, snaps: Snapshots, baseline: Baseline): Report {
        val out = mutableListOf<Finding>()
        fun err(code: String, where: String, msg: String) { out += Finding("error", code, where, msg) }
        fun warn(code: String, where: String, msg: String) { out += Finding("warning", code, where, msg) }
        val root = runCatching { JSON.parseToJsonElement(rulesText) as JsonObject }.getOrElse {
            err("parse", "file", "不是合法的 JSON: ${it.message}"); return Report(out, emptyMap(), emptyMap())
        }
        val set = PageRuleSet.parse(rulesText)
        if (set == null) { err("parse", "file", "客户端解析不了(格式版本或修订号不对)"); return Report(out, emptyMap(), emptyMap()) }
        for (p in set.problems) if ("duplicate id" !in p) err("parse", p.substringBefore(": "), p.substringAfter(": "))
        for (d in snaps.duplicates) err("snapshot-missing", d, "快照编号在几个库里重复")

        // 原始对象:编号重复、选择器语法要逐条报出位置
        data class Raw(val kind: String, val pkg: String?, val o: JsonObject, val where: String)
        val raws = mutableListOf<Raw>()
        root.arr("global").forEachIndexed { i, e -> (e as? JsonObject)?.let { raws += Raw("rule", null, it, "global[$i]") } }
        root.arr("apps").forEach { app ->
            val a = app as? JsonObject ?: return@forEach
            val pkg = a.s("package") ?: return@forEach
            (a.arr("rules") + a.arr("groups")).forEachIndexed { i, e -> (e as? JsonObject)?.let { raws += Raw("rule", pkg, it, "$pkg.rules[$i]") } }
            a.arr("pages").forEachIndexed { i, e -> (e as? JsonObject)?.let { raws += Raw("card", pkg, it, "$pkg.pages[$i]") } }
            a.arr("flows").forEachIndexed { i, e -> (e as? JsonObject)?.let { raws += Raw("flow", pkg, it, "$pkg.flows[$i]") } }
        }
        raws.groupBy { it.o.s("id") }.forEach { (id, list) ->
            if (id != null && list.size > 1) err("dup-id", id, "编号重复: " + list.joinToString("、") { it.where })
        }
        fun trySel(where: String, e: JsonElement?) {
            val texts = when (e) {
                is JsonPrimitive -> if (e.isString) listOf(e.content) else emptyList()
                is JsonArray -> e.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                else -> emptyList()
            }
            for (t in texts) runCatching { Selector.parse(t) }.onFailure { err("selector", where, "选择器写错: ${it.message} ← $t") }
        }
        for (r in raws) {
            val id = r.o.s("id") ?: r.where
            for (k in SELECTOR_KEYS) trySel("$id.$k", r.o[k])
            trySel("$id.content", r.o["content"])
            (r.o["controls"] as? JsonObject)?.forEach { (name, c) -> trySel("$id.controls.$name", (c as? JsonObject)?.get("sel")) }
            r.o.arr("steps").forEachIndexed { i, st -> trySel("$id.steps[$i].read", (st as? JsonObject)?.get("read")) }
            if (r.pkg == null && r.o["versionRange"] != null) err("version-range", id, "全局清障组没有固定的包,不能写 versionRange(只能写 brands / excludeBrands)")
        }

        // 禁点词
        for (r in raws.filter { it.kind == "rule" }) {
            val id = r.o.s("id") ?: continue
            val m = r.o["match"] as? JsonObject ?: continue
            val click = r.o["click"]
            if (click != null && !(click is JsonPrimitive && click.contentOrNull == "self")) continue
            for (k in listOf("text", "desc")) {
                val v = m[k]
                val label = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: (v as? JsonObject)?.s("eq") ?: continue
                PageRuleGuard.denied(label)?.let { err("never-word", id, "清障规则要点的字「$label」命中客户端禁点词($it),客户端不会点") }
            }
        }
        for (c in set.cards) for (ctl in c.controls) {
            if (ctl.risk != Risk.Reversible || ctl.deny) continue
            val why = EngineGuard.never(ctl.label) ?: if (EngineGuard.routineWord(ctl.label)) "routine" else null
            if (why != null) err("never-word", "${c.id}.${ctl.name}", "控件「${ctl.label}」标成了可点(reversible),但命中客户端永不点词($why)")
        }

        // 流:引用的卡片和控件、默认关
        val cardsByPkg = set.cards.groupBy { it.packageName }
        for (f in set.flows) {
            val pkgs = (listOf(f.packageName) + f.steps.mapNotNull { it.linkPackage }).distinct()
            val pool = pkgs.flatMap { cardsByPkg[it].orEmpty() }
            fun cardsFor(ref: String) = pool.filter { it.id == ref || it.type == ref }
            f.steps.forEachIndexed { i, st ->
                val on = cardsFor(st.on)
                if (on.isEmpty()) err("flow-ref", f.id, "steps[$i].on 引用的卡片「${st.on}」不存在")
                st.expect?.let { if (cardsFor(it).isEmpty()) err("flow-ref", f.id, "steps[$i].expect 引用的卡片「$it」不存在") }
                for (name in listOfNotNull(st.control, st.list)) {
                    val ctls = on.mapNotNull { c -> c.controls.firstOrNull { it.name == name } }
                    if (on.isNotEmpty() && ctls.isEmpty()) err("flow-ref", f.id, "steps[$i] 引用的控件「$name」在卡片「${st.on}」上没有")
                    for (ctl in ctls) {
                        val why = when {
                            ctl.deny -> "deny"
                            EngineGuard.routineWord(ctl.label) -> null // 条件可点,由常规外卖判定管
                            else -> EngineGuard.never(ctl.label)
                        }
                        if (why != null) err("never-word", f.id, "steps[$i] 要点的控件「${ctl.label}」命中客户端禁点($why),引擎不会点")
                    }
                }
            }
            if (f.enabled && f.id !in baseline.flowsOn) err("flow-default-on", f.id, "新流必须写 \"enabled\": false。过了真机对照要开时,在 tools/page-rules/baseline.json 的 flowsOn 里登记评测依据")
        }
        for (id in baseline.flowsOn.keys) if (set.flows.none { it.id == id }) err("flow-default-on", id, "baseline.json 的 flowsOn 里登记的流不存在")

        // 证据
        val owner = raws.mapNotNull { r -> r.o.s("id")?.let { it to r } }.toMap()
        val missing = LinkedHashMap<String, List<String>>()
        fun refs(id: String, e: Evidence) {
            val pkg = owner[id]?.pkg
            for (sid in (e.snapshots + e.excludeSnapshots + e.checks.map { it.snapshot }).distinct()) {
                val hit = snaps[sid]
                if (hit == null) {
                    if (sid.startsWith("farm:") && !snaps.hasFarm) warn("snapshot-unchecked", id, "农场快照「$sid」这次没给农场库,未校验")
                    else err("snapshot-missing", id, "引用的快照「$sid」不在快照库里")
                    continue
                }
                val sp = hit.second.packageName
                if (pkg != null && sp != null && sp != pkg && sid in e.snapshots) err("check-mismatch", id, "快照「$sid」是 $sp 的,规则是 $pkg 的")
            }
            for (b in e.brands + e.excludeBrands + e.checks.map { it.brand }) if (b !in KNOWN_BRANDS) warn("brand", id, "品牌「$b」不在已知列表里,是不是拼错了")
            for (c in e.checks) {
                if (c.snapshot !in e.snapshots) err("check-mismatch", id, "核对记录的快照「${c.snapshot}」不在这条规则的 snapshots 里")
                val meta = snaps[c.snapshot]?.second ?: continue
                if (meta.brand != null && meta.brand != c.brand) err("check-mismatch", id, "核对记录写的品牌是 ${c.brand},快照「${c.snapshot}」的元数据是 ${meta.brand}")
                if (meta.brand == null) err("check-mismatch", id, "快照「${c.snapshot}」没有品牌,不能拿来写品牌核对记录")
                if (c.versionCode != null && meta.versionCode != c.versionCode) err("check-mismatch", id, "核对记录写的版本号是 ${c.versionCode},快照「${c.snapshot}」的元数据是 ${meta.versionCode}")
                if (c.versionName != null && meta.versionName != c.versionName) err("check-mismatch", id, "核对记录写的版本名是 ${c.versionName},快照「${c.snapshot}」的元数据是 ${meta.versionName}")
                c.versionCode?.let { v -> e.versionRange?.let { r -> if (!r.contains(v)) err("check-mismatch", id, "核对过的版本号 $v 不在 versionRange「$r」里") } }
            }
            for (sid in e.snapshots) if (sid in e.excludeSnapshots) err("check-mismatch", id, "快照「$sid」同时写在 snapshots 和 excludeSnapshots 里")
        }
        set.evidence.forEach(::refs)

        for ((p, b) in baseline.singleBrand) if (!Evidence.BRAND.matches(b)) err("single-brand", p, "baseline.json 的 singleBrand 里 $p 的品牌「$b」写法不对")
        // 用户 2026-11-23 20:28 定:不分品牌,只核 App 当前最新版。核对过的卡片、开着的流:有版本范围、至少一条带版本号的核对记录(哪个品牌都行)。
        // 库里这个包有更新版本的快照、核对记录却没跟上的,出 stale-version 警告(App 更新后要先回归再用)
        fun need(id: String, e: Evidence, card: Boolean, flow: Boolean): List<String> = buildList {
            if (card || flow) {
                if (e.versionRange == null) add("缺版本范围")
                if (e.checks.isEmpty()) add("缺核对记录")
                else if (e.checks.none { it.versionCode != null }) add("核对记录里没有带版本号的")
            } else if (e.checks.isEmpty()) add("缺核对记录")
            if (e.snapshots.isEmpty()) add("缺快照")
            if (card && e.excludeSnapshots.isEmpty()) add("缺反例快照")
        }
        // 要求证据的:核对过的卡片(禁区卡只管拦,不要求)、开着的流、清障规则
        val wanted = set.cards.filter { it.verified && !it.isForbidden }.map { Triple(it.id, "card", it.id) } +
            set.flows.filter { it.enabled }.map { Triple(it.id, "flow", it.id) } +
            (set.rules + set.global).map { Triple(it.id, "rule", it.id) }
        for ((id, kind, _) in wanted) {
            val lack = need(id, set.evidenceOf(id), kind == "card", kind == "flow")
            if (lack.isEmpty()) {
                if (id in baseline.pending) warn("evidence-missing", id, "证据已补齐,可以从 baseline.json 的待补清单里删掉")
                continue
            }
            missing[id] = lack
            if (id in baseline.pending) warn("evidence-missing", id, "待补: " + lack.joinToString("、"))
            else err("evidence-missing", id, lack.joinToString("、") + "。标准见 docs/dev/rule-standard.md")
        }
        // 只核最新版:库里这个包见过的最高版本号比核对记录新,就要先回归再用
        val latest = snaps.all.mapNotNull { (_, e) -> e.versionCode?.let { e.packageName to it } }.groupBy({ it.first }, { it.second }).mapValues { it.value.max() }
        for ((id, kind, _) in wanted) {
            if (kind == "rule") continue
            val e = set.evidenceOf(id)
            val checked = e.checks.mapNotNull { it.versionCode }.maxOrNull() ?: continue
            val top = owner[id]?.pkg?.let(latest::get) ?: continue
            if (top > checked) warn("stale-version", id, "库里有更新的版本 $top,核对记录最新只到 $checked:App 更新了,先回归副屏加速再用")
        }
        val ids = wanted.map { it.first }.toSet()
        for (id in baseline.pending) if (id !in ids) err("evidence-missing", id, "baseline.json 待补清单里的编号不存在,或已经不需要证据(未核对的卡片、关着的流)")

        // 已知并接受的存量问题降为警告;登记了却不再出现的要删掉
        val seenKnown = HashSet<String>()
        for (i in out.indices) {
            val f = out[i]; val k = "${f.code}:${f.where}"
            val why = baseline.known[k] ?: continue
            seenKnown += k
            if (f.isError) out[i] = f.copy(level = "warning", message = f.message + "(已知: $why)")
        }
        for (k in baseline.known.keys - seenKnown) err("known-stale", k, "baseline.json 的 known 里登记的问题已经不存在,请删掉这一行")

        val stats = linkedMapOf(
            "apps" to root.arr("apps").size, "rules" to set.rules.size + set.global.size, "cards" to set.cards.size, "flows" to set.flows.size,
            "flowsOn" to set.flows.count { it.enabled }, "withEvidence" to set.evidence.size, "evidenceWanted" to wanted.size,
            "evidenceComplete" to wanted.size - missing.size, "snapshots" to snaps.all.size,
        )
        return Report(out, missing, stats)
    }

    /** 这份规则现在缺证据的编号,写成 baseline.json 的样子(初次建基线用;之后只许手工删行)。 */
    fun baselineJson(rulesText: String, snaps: Snapshots, old: Baseline): String {
        val set = PageRuleSet.parse(rulesText)!!
        val rep = run(rulesText, snaps, Baseline(set.flows.filter { it.enabled }.associate { it.id to (old.flowsOn[it.id] ?: "") }, emptySet(), old.known, old.singleBrand))
        val cards = set.cards.map { it.id }.toSet(); val flows = set.flows.map { it.id }.toSet()
        return PRETTY.encodeToString(JsonElement.serializer(), buildJsonObject {
            put("version", 1)
            put("flowsOn", buildJsonObject { set.flows.filter { it.enabled }.forEach { put(it.id, old.flowsOn[it.id] ?: "") } })
            put("known", buildJsonObject { old.known.forEach { (k, v) -> put(k, v) } })
            if (old.singleBrand.isNotEmpty()) put("singleBrand", buildJsonObject { old.singleBrand.forEach { (k, v) -> put(k, v) } })
            put("pending", buildJsonObject {
                put("cards", buildJsonArray { rep.missing.keys.filter { it in cards }.forEach { add(JsonPrimitive(it)) } })
                put("flows", buildJsonArray { rep.missing.keys.filter { it in flows }.forEach { add(JsonPrimitive(it)) } })
                put("rules", buildJsonArray { rep.missing.keys.filter { it !in cards && it !in flows }.forEach { add(JsonPrimitive(it)) } })
            })
        }) + "\n"
    }

    @JvmStatic fun main(argv: Array<String>) {
        val a = Args(argv, flags = setOf("write-baseline", "quiet"))
        val known = setOf("rules", "snapshots", "labels", "baseline", "json", "write-baseline", "quiet", "root")
        if (a.unknown.isNotEmpty() || a.keys().any { it !in known }) usage("check")
        val root = File(a.one("root") ?: ".")
        fun f(p: String) = File(p).let { if (it.isAbsolute) it else File(root, p) }
        val code = runCatching {
            val rulesFile = f(a.one("rules") ?: "core/src/main/resources/page-rules/page-rules.json")
            val snaps = Snapshots.open(a, ::f)
            val baseFile = f(a.one("baseline") ?: "tools/page-rules/baseline.json")
            val baseline = if (baseFile.isFile) Baseline.parse(baseFile.readText()) else Baseline()
            val text = rulesFile.readText()
            if (a.has("write-baseline")) {
                baseFile.parentFile?.mkdirs(); baseFile.writeText(baselineJson(text, snaps, baseline))
                println("已写 $baseFile"); return@runCatching 0
            }
            val rep = run(text, snaps, baseline)
            if (!a.has("quiet")) rep.warnings.forEach(::println)
            rep.errors.forEach(::println)
            println("规则文件 $rulesFile")
            println("  " + rep.stats.entries.joinToString("  ") { "${it.key}=${it.value}" })
            println("  错误 ${rep.errors.size},警告 ${rep.warnings.size}(其中待补证据 ${rep.warnings.count { it.code == "evidence-missing" && it.message.startsWith("待补") }})")
            a.one("json")?.let { p ->
                f(p).apply { parentFile?.mkdirs() }.writeText(PRETTY.encodeToString(JsonElement.serializer(), buildJsonObject {
                    put("stats", buildJsonObject { rep.stats.forEach { (k, v) -> put(k, v) } })
                    put("findings", buildJsonArray { rep.findings.forEach { x -> add(buildJsonObject { put("level", x.level); put("code", x.code); put("where", x.where); put("message", x.message) }) } })
                    put("missing", buildJsonObject { rep.missing.forEach { (k, v) -> put(k, v.joinToString("、")) } })
                }) + "\n")
            }
            if (rep.errors.isEmpty()) { println("校验通过"); 0 } else { println("校验不通过"); 1 }
        }.getOrElse { System.err.println("出错: ${it.message}"); 2 }
        exitProcess(code)
    }
}

internal fun usage(which: String): Nothing {
    System.err.println(
        if (which == "check") "用法: tools/page-rules/check.sh [--rules 文件] [--snapshots 农场库目录]... [--labels 文件] [--baseline 文件] [--json 输出文件] [--quiet] [--write-baseline]"
        else "用法: tools/page-rules/regress.sh [--rules 文件] [--snapshots 农场库目录]... [--labels 文件] [--baseline 文件] [--out 目录] [--update-baseline]",
    )
    exitProcess(2)
}

/**
 * 快照回归:用快照库里的每份快照跑一遍认页、控件选择器、清障规则,出「卡片 × 品牌 × 版本」认出率表和错认清单。
 * 错认不为 0,或有一格的认出率比上一次([Outcome.regressions])低,就不通过。
 */
object SnapshotRegress {
    /** 一格:[id](卡片、流或清障规则)在 [brand] × [version] 上,应认出 [total] 份,认出 [hit] 份。 */
    data class Cell(val kind: String, val id: String, val brand: String, val version: String, val hit: Int, val total: Int,
        /** 认出的那些快照上,卡片控件解析到元素的个数 / 卡片控件总数(只对卡片有)。 */
        val controlsFound: Int = 0, val controlsTotal: Int = 0) {
        val key get() = "$kind|$id|$brand|$version"
    }

    /** 错认:快照 [snapshot] 应该是 [expected](或「不该是 X」),实际被认成了 [actual]。 */
    data class Wrong(val snapshot: String, val expected: String, val actual: String, val why: String)

    data class Seen(val snapshot: String, val packageName: String?, val brand: String, val version: String, val label: String?, val actual: String?)

    class Outcome(val cells: List<Cell>, val wrong: List<Wrong>, val missed: List<Wrong>, val seen: List<Seen>, val skipped: List<String>) {
        fun regressions(base: Map<String, Pair<Int, Int>>): List<String> {
            val now = cells.associateBy { it.key }
            return base.mapNotNull { (k, v) ->
                val c = now[k] ?: return@mapNotNull "$k: 上一次有这一格(${v.first}/${v.second}),这次没有(样本被删了或改了标注)"
                // 比率比:a/b < c/d ⇔ a*d < c*b
                if (c.hit.toLong() * v.second < v.first.toLong() * c.total) "$k: 认出率从 ${v.first}/${v.second} 掉到 ${c.hit}/${c.total}" else null
            }
        }
    }

    fun run(set: PageRuleSet, snaps: Snapshots): Outcome {
        val wrong = mutableListOf<Wrong>(); val missed = mutableListOf<Wrong>(); val seen = mutableListOf<Seen>(); val skipped = mutableListOf<String>()
        class Tally { var hit = 0; var total = 0; var cf = 0; var ct = 0 }
        val tally = LinkedHashMap<List<String>, Tally>()
        fun cell(kind: String, id: String, e: SnapshotEntry) = tally.getOrPut(listOf(kind, id, e.brandKey, e.versionKey)) { Tally() }
        val cardById = set.cards.associateBy { it.id }
        val shouldBe = HashMap<String, MutableSet<String>>(); val shouldNotBe = HashMap<String, MutableSet<String>>()
        for ((id, ev) in set.evidence) if (id in cardById) {
            ev.snapshots.forEach { shouldBe.getOrPut(it) { mutableSetOf() } += id }
            ev.excludeSnapshots.forEach { shouldNotBe.getOrPut(it) { mutableSetOf() } += id }
        }
        val ruleIds = (set.rules + set.global).map { it.id }.toSet()
        val flowSnaps = set.flows.associateWith { set.evidenceOf(it.id).snapshots }.filterValues { it.isNotEmpty() }
        val matches = HashMap<String, PageMatch?>()

        for ((lib, e) in snaps.all) {
            if (e.format == "popup") {
                val expect = e.rule
                val pkg = e.packageName ?: run { skipped += "${e.id}: 没有包名"; null } ?: continue
                val sample = runCatching { lib.popup(e) }.getOrElse { skipped += "${e.id}: 读不了(${it.message})"; null } ?: continue
                val engine = PageRuleEngine({ set }, { it.enabled }, { 50_000L })
                engine.onPage(pkg, null)
                val out = engine.scan(sample.root, sample.gridWidth)
                val hit = (out as? PageRuleEngine.Outcome.Click)?.hit
                seen += Seen(e.id, pkg, e.brandKey, e.versionKey, expect, hit?.rule?.id)
                val forbidden = set.evidence.filter { it.key in ruleIds && e.id in it.value.excludeSnapshots }.keys
                if (hit != null && hit.rule.id in forbidden) wrong += Wrong(e.id, "不该点 ${hit.rule.id}", hit.rule.id, "反例快照上点了「${hit.label}」")
                if (expect == null) continue
                val t = cell("rule", expect, e); t.total++
                when {
                    hit == null -> missed += Wrong(e.id, expect, "没点", out.toString().take(80))
                    hit.rule.id != expect -> wrong += Wrong(e.id, expect, hit.rule.id, "点了另一条规则,按钮「${hit.label}」")
                    e.label != null && e.label != hit.label -> wrong += Wrong(e.id, "$expect「${e.label}」", "${hit.rule.id}「${hit.label}」", "点的按钮不对")
                    else -> t.hit++
                }
                continue
            }
            val screen = runCatching { lib.screen(e) }.getOrElse { skipped += "${e.id}: 读不了(${it.message})"; null } ?: continue
            val pkg = screen.packageName ?: e.packageName
            if (pkg == null) { skipped += "${e.id}: 没有包名"; continue }
            val m = runCatching { PageCardMatcher.match(set.cardsFor(pkg), if (screen.packageName == null) screen.copy(packageName = pkg) else screen, e.activity) }.getOrNull()
            matches[e.id] = m
            val actual = m?.card?.id
            seen += Seen(e.id, pkg, e.brandKey, e.versionKey, e.card, actual)
            val expected = (listOfNotNull(e.card?.takeIf { it != "none" }) + shouldBe[e.id].orEmpty()).distinct()
            if (expected.size > 1) wrong += Wrong(e.id, expected.joinToString(" / "), actual ?: "没认出", "一张快照被标成了几张卡片(清单的 card 和规则的 snapshots 对不上)")
            for (x in expected) {
                val t = cell("card", x, e); t.total++
                when (actual) {
                    x -> { t.hit++; t.ct += m!!.card.controls.size; t.cf += m.controls.size }
                    null -> missed += Wrong(e.id, x, "没认出", if (x in cardById) "" else "卡片不存在")
                    else -> wrong += Wrong(e.id, x, actual, "认成了另一张卡片")
                }
            }
            if (e.card == "none" && actual != null) wrong += Wrong(e.id, "不属于任何卡片", actual, "标注为不该认出的快照被认出了")
            for (x in shouldNotBe[e.id].orEmpty()) if (actual == x) wrong += Wrong(e.id, "不该是 $x", x, "反例快照被认成了这张卡片")
        }
        // 流:它绑定的每份快照都要认成流里有步骤的页,要点的控件要解析得到
        for ((f, ids) in flowSnaps) for (sid in ids) {
            val e = snaps[sid]?.second ?: continue
            val t = cell("flow", f.id, e); t.total++
            val m = matches[sid]
            val step = m?.let { f.stepFor(it.card) }
            when {
                m == null -> missed += Wrong(sid, "流 ${f.id} 的一页", "没认出", "")
                step == null -> missed += Wrong(sid, "流 ${f.id} 的一页", m.card.id, "流里没有这一页的步骤")
                step.control != null && m.controls[step.control] == null && step.action in setOf("tap", "input") ->
                    missed += Wrong(sid, "流 ${f.id} 在 ${m.card.id} 上的控件 ${step.control}", "没解析到", "控件不唯一或不存在")
                else -> t.hit++
            }
        }
        val cells = tally.map { (k, t) -> Cell(k[0], k[1], k[2], k[3], t.hit, t.total, t.cf, t.ct) }
            .sortedWith(compareBy({ it.kind }, { it.id }, { it.brand }, { it.version }))
        return Outcome(cells, wrong, missed, seen, skipped)
    }

    fun parseBaseline(text: String): Map<String, Pair<Int, Int>> {
        val o = JSON.parseToJsonElement(text) as JsonObject
        return o.arr("cells").mapNotNull { c ->
            val x = c as? JsonObject ?: return@mapNotNull null
            val key = listOf("kind", "id", "brand", "version").map { x.s(it) ?: return@mapNotNull null }.joinToString("|")
            key to ((x["hit"] as? JsonPrimitive)?.intOrNull ?: 0).let { h -> h to ((x["total"] as? JsonPrimitive)?.intOrNull ?: 0) }
        }.toMap()
    }

    fun matrixJson(o: Outcome, revision: Int): String = PRETTY.encodeToString(JsonElement.serializer(), buildJsonObject {
        put("version", 1); put("revision", revision); put("misrecognized", o.wrong.size)
        put("cells", buildJsonArray { o.cells.forEach { c -> add(buildJsonObject {
            put("kind", c.kind); put("id", c.id); put("brand", c.brand); put("version", c.version); put("hit", c.hit); put("total", c.total)
            if (c.kind == "card") { put("controlsFound", c.controlsFound); put("controlsTotal", c.controlsTotal) }
        }) } })
    }) + "\n"

    fun matrixMd(o: Outcome, set: PageRuleSet): String = buildString {
        fun table(kind: String, title: String, first: String) {
            val cs = o.cells.filter { it.kind == kind }
            append("## ").append(title).append("\n\n")
            if (cs.isEmpty()) { append("没有可算的快照。\n\n"); return }
            append("| ").append(first).append(" | 品牌 | App 版本 | 认出 / 应认出 | 认出率 |").append(if (kind == "card") " 控件解析到 / 控件总数 |" else "").append("\n")
            append("|---|---|---|---|---|").append(if (kind == "card") "---|" else "").append("\n")
            for (c in cs) {
                append("| `${c.id}` | ${c.brand} | ${c.version} | ${c.hit} / ${c.total} | ${if (c.total == 0) "-" else "${c.hit * 100 / c.total}%"} |")
                if (kind == "card") append(" ${c.controlsFound} / ${c.controlsTotal} |")
                append("\n")
            }
            append("\n")
        }
        append("# 快照回归:认出率表\n\n")
        append("规则修订号 ${set.revision}。品牌或版本写「?」的是快照元数据里没有这一项。\n\n")
        val cards = o.cells.filter { it.kind == "card" }
        append("- 卡片:${cards.map { it.id }.distinct().size} 张有快照(共 ${set.cards.size} 张),应认出 ${cards.sumOf { it.total }} 份,认出 ${cards.sumOf { it.hit }} 份。\n")
        append("- 错认 ${o.wrong.size} 处,没认出 ${o.missed.size} 处,读不了的快照 ${o.skipped.size} 份。\n\n")
        table("card", "页面卡片 × 品牌 × 版本", "卡片")
        table("flow", "页面流 × 品牌 × 版本", "流")
        table("rule", "清障规则 × 品牌 × 版本", "规则")
        val none = set.cards.map { it.id } - cards.map { it.id }.toSet()
        append("## 没有任何快照的卡片(${none.size} 张)\n\n").append(none.joinToString("、") { "`$it`" }.ifEmpty { "无" }).append("\n")
    }

    fun wrongMd(o: Outcome): String = buildString {
        append("# 快照回归:错认清单\n\n")
        append("错认 = 一张快照被认成了不该认的卡片,或清障规则在不该点的地方点了、点错了按钮。必须为 0。\n\n")
        if (o.wrong.isEmpty()) append("无。\n\n") else {
            append("| 快照 | 应该是 | 实际 | 说明 |\n|---|---|---|---|\n")
            o.wrong.forEach { append("| `${it.snapshot}` | ${it.expected} | ${it.actual} | ${it.why} |\n") }
            append("\n")
        }
        append("## 没认出(计入认出率,不算错认)\n\n")
        if (o.missed.isEmpty()) append("无。\n") else {
            append("| 快照 | 应该是 | 实际 | 说明 |\n|---|---|---|---|\n")
            o.missed.forEach { append("| `${it.snapshot}` | ${it.expected} | ${it.actual} | ${it.why} |\n") }
        }
        if (o.skipped.isNotEmpty()) { append("\n## 读不了的快照\n\n"); o.skipped.forEach { append("- ").append(it).append("\n") } }
    }

    fun unlabeledMd(o: Outcome): String = buildString {
        append("# 快照回归:没标注的快照被认成了什么\n\n只供人看,不计分。看完把确认过的写进快照清单的 `card`(不属于任何卡片的写 `none`)。\n\n")
        append("| 快照 | 包名 | 品牌 | 版本 | 认成了 |\n|---|---|---|---|---|\n")
        val un = o.seen.filter { it.label == null }
        // 农场库几千份,逐份列没法看:带 farm: 前缀的只出汇总,每格给一份例子
        un.filterNot { it.snapshot.startsWith(SnapshotLibrary.FARM_PREFIX) }.forEach { append("| `${it.snapshot}` | ${it.packageName ?: "?"} | ${it.brand} | ${it.version} | ${it.actual ?: "没认出"} |\n") }
        val farm = un.filter { it.snapshot.startsWith(SnapshotLibrary.FARM_PREFIX) }
        if (farm.isEmpty()) return@buildString
        append("\n## 农场快照库:按「包 × 品牌 × 版本」汇总(${farm.size} 份)\n\n")
        append("认成某张卡片只说明规则在这份快照上会生效,不等于认对了;要当证据用,先人看一眼例子再标注。\n\n")
        append("| 包名 | 品牌 | 版本 | 认成了 | 份数 | 例子 |\n|---|---|---|---|---|---|\n")
        farm.groupBy { listOf(it.packageName ?: "?", it.brand, it.version, it.actual ?: "没认出") }.toSortedMap(compareBy { it.joinToString("|") })
            .forEach { (k, v) -> append("| ${k[0]} | ${k[1]} | ${k[2]} | ${k[3]} | ${v.size} | `${v.first().snapshot}` |\n") }
    }

    @JvmStatic fun main(argv: Array<String>) {
        val a = Args(argv, flags = setOf("update-baseline"))
        val known = setOf("rules", "snapshots", "labels", "baseline", "out", "update-baseline", "root")
        if (a.unknown.isNotEmpty() || a.keys().any { it !in known }) usage("regress")
        val root = File(a.one("root") ?: ".")
        fun f(p: String) = File(p).let { if (it.isAbsolute) it else File(root, p) }
        val code = runCatching {
            val rulesFile = f(a.one("rules") ?: "core/src/main/resources/page-rules/page-rules.json")
            val set = requireNotNull(PageRuleSet.parse(rulesFile.readText())) { "规则文件解析不了: $rulesFile" }
            val snaps = Snapshots.open(a, ::f)
            val baseFile = f(a.one("baseline") ?: "tools/page-rules/regress-baseline.json")
            val outDir = f(a.one("out") ?: "build/page-rules-regress").apply { mkdirs() }
            val o = run(set, snaps)
            File(outDir, "matrix.md").writeText(matrixMd(o, set))
            File(outDir, "matrix.json").writeText(matrixJson(o, set.revision))
            File(outDir, "misrecognized.md").writeText(wrongMd(o))
            File(outDir, "unlabeled.md").writeText(unlabeledMd(o))
            val down = if (baseFile.isFile) o.regressions(parseBaseline(baseFile.readText())) else emptyList()
            val cards = o.cells.filter { it.kind == "card" }
            println("快照 ${snaps.all.size} 份(读不了 ${o.skipped.size});卡片 ${cards.map { it.id }.distinct().size}/${set.cards.size} 张有快照,认出 ${cards.sumOf { it.hit }}/${cards.sumOf { it.total }}")
            println("流 ${o.cells.filter { it.kind == "flow" }.let { c -> "${c.sumOf { it.hit }}/${c.sumOf { it.total }}" }},清障规则 ${o.cells.filter { it.kind == "rule" }.let { c -> "${c.sumOf { it.hit }}/${c.sumOf { it.total }}" }}")
            println("错认 ${o.wrong.size},没认出 ${o.missed.size},认出率下降 ${down.size}" + if (baseFile.isFile) "(对照 $baseFile)" else "(没有上一次的结果可比)")
            o.wrong.forEach { println("错认: ${it.snapshot} 应该是 ${it.expected},实际 ${it.actual}(${it.why})") }
            down.forEach { println("下降: $it") }
            println("输出在 $outDir")
            val pass = o.wrong.isEmpty() && down.isEmpty()
            if (pass && a.has("update-baseline")) { baseFile.parentFile?.mkdirs(); baseFile.writeText(matrixJson(o, set.revision)); println("已更新基线 $baseFile") }
            if (pass) { println("回归通过"); 0 } else { println("回归不通过"); 1 }
        }.getOrElse { System.err.println("出错: ${it.message}"); 2 }
        exitProcess(code)
    }
}
