package ai.xianhuang.agent.core.knowledge

import ai.xianhuang.agent.core.scope.VersionSpans
import ai.xianhuang.agent.core.skills.PersonalSkills
import ai.xianhuang.agent.core.tool.LinkPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 服务端下发的 App 知识(K2,0.7.3.7 起,`GET /v1/huanger/knowledge?format=1`,合同见 docs/dev/knowledge-format.md「服务端下发」)。
 * 包里那份([KnowledgeStore.loadBundled])是兜底:下发的一份 App 知识按名字整份顶掉包里同名的那份,包里没有的就是新增的;
 * 下发里没有的照用包里的。
 *
 * 三条保护,都在这里判,服务端改不了:
 * - 修订号:包里带一个「包内知识修订号」([REVISION_RESOURCE]);下发条目的修订号不大于它的不用(App 升级后旧缓存不盖新包)。
 * - 跳转链接:头部 `links` 进任务后会登记进 open_link 的放行名单,所以每条都要过 [linkProblem];一条不合格,整份不用。
 * - 版本:`minClient` 比本机闲晃新的不用;写了目标 App 版本范围(`appVersions`,同页面规则的 versionRange)而本机那个 App
 *   不在范围里、或读不到版本的不用。
 *
 * 这一版只认 `kind: app`;别的种类跳过(留给以后)。只用 APP.md 主文件,没有附件和脚本。
 */
object RemoteKnowledge {
    const val FORMAT = 1
    /** 运行记录里记这次用上了哪些下发知识的事件名(detail 见 [note])。 */
    const val EVENT = "knowledge_remote"
    /** 包内知识修订号所在的资源(一行整数);没有为 0。 */
    const val REVISION_RESOURCE = "knowledge/revision.txt"
    /** 整份响应的上限(字节);超了整份不用。 */
    const val MAX_BYTES = 2 * 1024 * 1024
    const val MAX_ENTRIES = 500
    /** 一份 APP.md(头部加正文)的上限(字符)。 */
    const val MAX_TEXT = 8_000
    const val MAX_LINKS = 8
    const val MAX_LINK_URI = 512
    /** `minClient` 没写时按这一版:下发知识从 0.7.3.7 起才有。 */
    const val FIRST_CLIENT = "0.7.3.7"

    /** 下发的 App 知识头部能写的键(包内 APP.md 认得的、App 用得上的那些)。 */
    private val APP_KEYS = setOf("name", "display", "description", "packages", "aliases", "sites", "open", "pace", "links", "package_aliases")

    /** 收付款、安装、打电话发短信这类 scheme:下发的链接里一律不收。 */
    private val DENIED_SCHEMES = setOf(
        "alipay", "alipays", "weixin", "wxpay", "upwrp", "unionpay", "uppay",
        "market", "appmarket", "mimarket", "hiapp", "oppomarket", "vivomarket", "samsungapps",
        "tel", "sms", "smsto", "mms", "mmsto", "mailto",
    )
    /** 收银台、付款段的词(和服务端入库校验同一套,见 [payLike])。 */
    private val PAY_WORDS = setOf("cashier", "checkout", "pay", "payment", "tradepay")
    private val WORD_SPLIT = Regex("[^A-Za-z0-9]+")
    private val APK = Regex("\\.apk(?:[?#&]|$)", RegexOption.IGNORE_CASE)
    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")

    /** 一份能用的下发 App 知识:[header] 给目录(knowledge_search / knowledge_read),[entry] 给开局和中途注入。 */
    data class Doc(
        val name: String,
        val revision: Int,
        /** 最低适用的闲晃版本。 */
        val minClient: String,
        /** 目标 App 的 versionCode 范围;空串 = 所有版本。 */
        val appVersions: String,
        val header: IndexEntry,
        val entry: KnowledgeEntry,
    )

    /** 一次下发:整份修订号、能用的条目,和丢掉的条目及原因(只记日志)。 */
    data class Bundle(val revision: Int, val updated: String, val docs: List<Doc>, val problems: List<String>) {
        companion object { val EMPTY = Bundle(0, "", emptyList(), emptyList()) }
    }

    /** 包里的知识修订号;读不到为 0(这时下发条目的修订号只要大于 0 就用)。 */
    fun bundledRevision(loader: ClassLoader = RemoteKnowledge::class.java.classLoader): Int =
        loader.getResourceAsStream(REVISION_RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) }?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    /** 整份解析;不是 JSON、格式不认、太大、条目太多为 null(整份不用,沿用现在的)。坏的单条丢掉并记进 [Bundle.problems]。 */
    fun parse(text: String): Bundle? {
        if (text.length > MAX_BYTES) return null
        val o = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        if ((o["format"] as? JsonPrimitive)?.intOrNull != FORMAT) return null
        val raw = (o["entries"] ?: JsonArray(emptyList())) as? JsonArray ?: return null
        if (raw.size > MAX_ENTRIES) return null
        val problems = mutableListOf<String>()
        val docs = LinkedHashMap<String, Doc>()
        for ((i, e) in raw.withIndex()) {
            val r = doc(e as? JsonObject)
            val d = r.getOrElse { problems += "entries[$i]: ${it.message}"; null } ?: continue
            if (d.name in docs) { problems += "entries[$i]: ${d.name} 重复"; continue }
            docs[d.name] = d
        }
        val revision = (o["revision"] as? JsonPrimitive)?.intOrNull ?: 0
        val updated = (o["updated"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(40)
        return Bundle(revision, updated, docs.values.toList(), problems)
    }

    private class Bad(msg: String) : Exception(msg)

    /** 一条;不合格为失败(原因在 message 里),不是 app 的为成功的 null(跳过)。 */
    private fun doc(o: JsonObject?): Result<Doc?> = runCatching {
        o ?: throw Bad("不是对象")
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val kind = str("kind") ?: throw Bad("缺少 kind")
        if (kind != KnowledgeIndex.APP) return@runCatching null
        val name = str("name")?.takeIf { PersonalSkills.NAME.matches(it) } ?: throw Bad("name 不合格")
        val revision = (o["revision"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 } ?: throw Bad("$name: revision 要是正整数")
        val minClient = str("minClient")?.trim()?.ifEmpty { null } ?: FIRST_CLIENT
        if (!VERSION.matches(minClient)) throw Bad("$name: minClient 不是版本号")
        val appVersions = str("appVersions")?.trim().orEmpty()
        if (VersionSpans.parse(appVersions) == null) throw Bad("$name: appVersions 写法不对")
        val text = str("text") ?: throw Bad("$name: 缺少 text")
        if (text.length > MAX_TEXT) throw Bad("$name: text 超过 $MAX_TEXT 字")
        val (header, entry) = appDoc(name, text)
        Doc(name, revision, minClient, appVersions, header, entry)
    }

    /** 一份 APP.md 正文校验,规则同包内(见 [KnowledgeIndex]),外加链接的下发规则([linkProblem])。 */
    private fun appDoc(name: String, text: String): Pair<IndexEntry, KnowledgeEntry> {
        val (m, body) = FrontMatter.parse(text)
        if (m.isEmpty()) throw Bad("$name: 缺少头部")
        m.keys.firstOrNull { it !in APP_KEYS }?.let { throw Bad("$name: 头部有不收的键 $it") }
        fun one(k: String): String? = (m[k] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        fun many(k: String): List<String> = when (val v = m[k]) {
            is List<*> -> v.filterIsInstance<String>().map(String::trim).filter(String::isNotEmpty)
            is String -> listOf(v.trim()).filter(String::isNotEmpty)
            else -> emptyList()
        }
        if (one("name") != name) throw Bad("$name: 头部 name 对不上")
        val display = one("display") ?: throw Bad("$name: 缺少 display")
        val description = one("description") ?: throw Bad("$name: 缺少 description")
        if (description.codePointCount(0, description.length) > KnowledgeIndex.DESCRIPTION_LIMIT) throw Bad("$name: description 太长")
        val open = one("open") ?: throw Bad("$name: 缺少 open")
        val packages = many("packages")
        if (packages.isEmpty() || packages.any { !LinkPolicy.PACKAGE.matches(it) }) throw Bad("$name: packages 不合格")
        if (body.isBlank()) throw Bad("$name: 正文为空")
        if (body.length > KnowledgeIndex.BODY_LIMIT) throw Bad("$name: 正文超过 ${KnowledgeIndex.BODY_LIMIT} 字")
        val pace = one("pace")
        if ("pace" in m && pace !in KnowledgeIndex.PACES) throw Bad("$name: pace 不合格")
        val rawLinks = many("links")
        if (rawLinks.size > MAX_LINKS) throw Bad("$name: links 超过 $MAX_LINKS 条")
        val links = rawLinks.map { raw ->
            val p = raw.split('|').map(String::trim)
            if (p.size != 3 || p.any(String::isEmpty)) throw Bad("$name: links 要写作「名称 | uri | 包名」")
            Link(p[0], p[1], p[2]).also { l -> linkProblem(l, packages)?.let { throw Bad("$name: 链接 ${l.uri.take(80)} 不收:$it") } }
        }
        val packageAliases = many("package_aliases").associate { raw ->
            val p = raw.split('|').map(String::trim)
            if (p.size != 2 || p[1] !in packages) throw Bad("$name: package_aliases 不合格")
            p[0] to p[1]
        }
        val aliases = many("aliases")
        val sites = many("sites")
        val header = IndexEntry(
            kind = KnowledgeIndex.APP, name = name, display = display, description = description,
            packages = packages, aliases = aliases, sites = sites, open = open, pace = pace, links = rawLinks,
            packageAliases = packageAliases,
        )
        val entry = KnowledgeEntry(
            name = name, display = display, surface = Surface.Android, packages = packages, domains = emptyList(),
            aliases = aliases, open = open, description = description, body = body.trim(), packageAliases = packageAliases,
            links = links, related = sites,
        )
        return header to entry
    }

    /**
     * 下发知识里一条跳转链接能不能收(null = 能):过 open_link 的规则([LinkPolicy]),必须写明由这份知识自己的哪个包打开,
     * 不是收付款、安装、打电话发短信一类,不超过 [MAX_LINK_URI] 字符。
     */
    fun linkProblem(l: Link, packages: List<String>): String? {
        val pkg = l.packageName ?: return "没写由哪个 App 打开"
        if (pkg !in packages) return "包名 $pkg 不是这份知识的 App"
        if (l.uri.length > MAX_LINK_URI) return "超过 $MAX_LINK_URI 字符"
        LinkPolicy.check(null, l.uri, pkg)?.let { return it }
        val scheme = SCHEME.find(l.uri)?.groupValues?.get(1)?.lowercase() ?: return "没有 scheme"
        if (scheme in DENIED_SCHEMES) return "$scheme: 是收付款、安装或通话短信类链接"
        if (payLike(l.uri)) return "像收银台、付款页"
        if (APK.containsMatchIn(l.uri)) return "像安装包下载"
        return null
    }

    /**
     * 像收银台、付款页(和服务端入库校验同一套,免得服务端收了、客户端丢):去掉 scheme 后按非字母数字切词,
     * 有词(小写)是 cashier、checkout、pay、payment、tradepay,或以 pay 开头、以 pay 结尾(alipay、wxpay、paypal……),
     * 或整串含 gateway.do。
     */
    internal fun payLike(uri: String): Boolean {
        val rest = uri.substringAfter(':').lowercase()
        if ("gateway.do" in rest) return true
        return rest.split(WORD_SPLIT).any { w -> w.isNotEmpty() && (w in PAY_WORDS || w.startsWith("pay") || w.endsWith("pay")) }
    }

    /** [d] 在本机能不能用:修订号新于包里的、闲晃版本够、目标 App 版本在范围里。 */
    fun applicable(d: Doc, bundledRevision: Int, clientVersion: String, versionOf: (String) -> Long?): Boolean {
        if (d.revision <= bundledRevision) return false
        if (!atLeast(clientVersion, d.minClient)) return false
        val spans = VersionSpans.parse(d.appVersions) ?: return false
        if (spans.isEmpty()) return true
        return d.entry.packages.any { p -> versionOf(p)?.let { v -> spans.any { v in it } } == true }
    }

    /** [bundle] 里本机能用的那些([applicable])。 */
    fun usable(bundle: Bundle?, bundledRevision: Int, clientVersion: String, versionOf: (String) -> Long?): List<Doc> =
        bundle?.docs.orEmpty().filter { applicable(it, bundledRevision, clientVersion, versionOf) }

    /** 包里的知识叠上能用的下发知识:同名整份顶掉(位置不变),新增的接在后面。 */
    fun overlay(bundled: List<KnowledgeEntry>, docs: List<Doc>): List<KnowledgeEntry> {
        if (docs.isEmpty()) return bundled
        val byName = docs.associateBy { it.name }
        val replaced = bundled.map { e -> if (e.surface == Surface.Android) byName[e.name]?.entry ?: e else e }
        val known = bundled.filter { it.surface == Surface.Android }.map { it.name }.toSet()
        return replaced + docs.filter { it.name !in known }.map { it.entry }
    }

    /** 运行记录里的一行:`rev=<整份> apps=<名字>@<修订>,…`;没有用到下发知识为 null。 */
    fun note(bundle: Bundle?, docs: List<Doc>): String? =
        docs.takeIf { it.isNotEmpty() }?.let { d -> "rev=${bundle?.revision ?: 0} apps=" + d.joinToString(",") { "${it.name}@${it.revision}" } }

    private val VERSION = Regex("^v?\\d+(?:\\.\\d+){0,4}$")

    /** 闲晃版本 [have] ≥ [need]:按点分数字段比;渠道后缀、预发布后缀(`-` 之后)不看。 */
    internal fun atLeast(have: String, need: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").substringBefore('-').substringBefore('+').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(have)
        val b = parts(need)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return true
    }
}
