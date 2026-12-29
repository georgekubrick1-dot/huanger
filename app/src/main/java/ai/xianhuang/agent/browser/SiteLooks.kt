package ai.xianhuang.agent.browser

import ai.xianhuang.agent.core.cap.web.WebUrlPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * 一个网站在浏览器页上的样子:名字([name],读不到为 null)和它的来历([rank],见 [SiteNames]),
 * 网站图标存下的时间([iconAtMs],没有图标为 null;界面按它判断要不要重读图标文件)和图标的边长([iconPx],像素;
 * 早先存的没记为 0,有更清楚的就换)。
 */
data class SiteLook(val name: String?, val rank: Int, val iconAtMs: Long?, val iconPx: Int = 0)

/** 界面上画一个网站要的全部:名字、名字的第一个字、底色(没有图标时用)、图标文件和它的版本。 */
data class SiteFace(val host: String, val name: String, val initial: String, val color: Long, val icon: File?, val iconAtMs: Long)

/**
 * 网站的名字和图标:用户在浏览器页里打开网页时记下(名字取自页面;图标取 WebView 收到的网站图标,和页面声明的
 * favicon / apple-touch-icon / 清单图标里够清楚的那个,见 [SiteIconSources]),给「常用网站」「最近打开」用。
 * 按主机名记;同时记到可注册域名上(那边还没有更好的时),同一网站别的子域名的页面也认得。
 * 名字存在 App 私有目录的一个 JSON 文件里,图标是旁边 icons 目录里的 PNG(只存图标,不存页面内容);文件坏了就从空表重新开始,
 * 图标文件不见了就当没有图标(界面画首字母),下次访问再存。
 */
class SiteLooks(dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val file = File(dir, FILE)
    private val iconDir = File(dir, ICONS)
    private val _entries = MutableStateFlow(load())

    /** 主机名 → 样子。 */
    val entries: StateFlow<Map<String, SiteLook>> = _entries.asStateFlow()

    /** 记下页面给出的名字:来历不比已有的差才换。 */
    @Synchronized
    fun named(host: String, name: String, rank: Int) {
        val n = name.trim().takeIf { it.isNotEmpty() } ?: return
        var map = _entries.value
        keys(host).forEachIndexed { i, h ->
            val cur = map[h]
            // 主机名本身:同样可靠的新名字也换;可注册域名:只在更可靠时换(别的子域名的页面不抢首页的名字)
            val replace = cur?.name == null || (if (i == 0) rank >= cur.rank else rank > cur.rank)
            if (replace && cur?.name != n) map = map + (h to SiteLook(n, rank, cur?.iconAtMs, cur?.iconPx ?: 0))
        }
        if (map != _entries.value) save(map)
    }

    /**
     * 一张边长 [px] 的图标写进 [iconFile] 之前先问这里:要存到哪些主机名上。主机名本身没有图标(或文件不见了)、
     * 新的比存着的清楚、或存了超过 [ICON_REFRESH_MS] 而新的不比它模糊时存;可注册域名上没有图标或新的更清楚时也存一份。
     * 每打开一页都会收到图标,这样不会每次都重写,也不会拿模糊的换掉清楚的。
     */
    @Synchronized
    fun iconTargets(host: String, px: Int): List<String> = keys(host).filterIndexed { i, h ->
        val cur = _entries.value[h]
        val at = cur?.iconAtMs
        at == null || !iconFile(h).isFile || px > cur.iconPx || (i == 0 && px >= cur.iconPx && clock() - at >= ICON_REFRESH_MS)
    }

    /**
     * 要不要去找页面声明的更清楚的图标:主机名本身(或它的可注册域名)还没有够清楚的([SiteIconSources.GOOD_PX]),
     * 或存了超过 [ICON_REFRESH_MS]。
     */
    @Synchronized
    fun wantsBetterIcon(host: String): Boolean {
        val k = keys(host).firstOrNull() ?: return false
        val cur = _entries.value[k] ?: return true
        val at = cur.iconAtMs ?: return true
        return cur.iconPx < SiteIconSources.GOOD_PX || !iconFile(k).isFile || clock() - at >= ICON_REFRESH_MS
    }

    /** 这个主机名的图标文件(可能还不存在)。 */
    fun iconFile(host: String): File = File(iconDir, "${host.lowercase()}.png")

    /** 边长 [px] 的图标已经写进 [iconFile]。 */
    @Synchronized
    fun iconSaved(host: String, px: Int) {
        val h = host.lowercase()
        val cur = _entries.value[h]
        save(_entries.value + (h to SiteLook(cur?.name, cur?.rank ?: 0, clock(), px)))
    }

    /** 画这个网站要的样子:先找主机名本身,再找可注册域名;都没有时名字、底色按主机名推。 */
    fun face(host: String): SiteFace = faceOf(host, _entries.value, ::iconFile)

    @Synchronized
    fun clear() {
        iconDir.listFiles()?.forEach { it.delete() }
        save(emptyMap())
    }

    private fun load(): Map<String, SiteLook> {
        if (!file.isFile) return emptyMap()
        return try {
            (Json.parseToJsonElement(file.readText()) as? JsonObject)?.mapNotNull { (h, e) ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val rank = (o["rank"] as? JsonPrimitive)?.intOrNull ?: 0
                // 早先按别的页面的标题起的名字可能是错的(见 SiteNames):丢掉,等首页或声明的网站名重新起
                val name = (o["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { rank >= SiteNames.RANK_HOME_TITLE }
                h to SiteLook(name, if (name == null) 0 else rank, (o["iconAt"] as? JsonPrimitive)?.longOrNull, (o["iconPx"] as? JsonPrimitive)?.intOrNull ?: 0)
            }?.toMap().orEmpty()
        } catch (e: SerializationException) {
            emptyMap()
        }
    }

    private fun save(map: Map<String, SiteLook>) {
        _entries.value = map
        file.parentFile?.mkdirs()
        val json = JsonObject(map.mapValues { (_, l) ->
            buildJsonObject {
                l.name?.let { put("name", it) }
                put("rank", l.rank)
                l.iconAtMs?.let { put("iconAt", it) }
                if (l.iconAtMs != null && l.iconPx > 0) put("iconPx", l.iconPx)
            }
        }).toString()
        // 先写临时文件再改名,写到一半被杀不会留下半个文件
        val tmp = File(file.parentFile, "$FILE.tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(file)) {
            file.writeText(json)
            tmp.delete()
        }
    }

    companion object {
        private const val FILE = "browser_sites.json"
        private const val ICONS = "browser_icons"
        /** 同一主机名的图标隔这么久才重存一次(网站换了图标时跟上)。 */
        const val ICON_REFRESH_MS = 7L * 24 * 60 * 60 * 1000

        /** 主机名本身,再加上它的可注册域名(不同时)。 */
        fun keys(host: String): List<String> {
            val h = host.trim().lowercase().removePrefix("www.")
            if (h.isEmpty()) return emptyList()
            val site = WebUrlPolicy.registrable(h)
            return if (site == null || site == h) listOf(h) else listOf(h, site)
        }

        fun faceOf(host: String, looks: Map<String, SiteLook>, iconFile: (String) -> File?): SiteFace {
            val found = keys(host).mapNotNull { looks[it] }.firstOrNull { it.name != null }
            // 页面没声明网站名、只从标题里取了一段时,常见网站用内置的名字(京东首页标题是「又好又便宜」这类广告语)
            val name = found?.takeIf { it.rank >= SiteNames.RANK_DECLARED }?.name
                ?: SiteNames.known(host) ?: found?.name ?: SiteNames.fallback(host)
            val iconKey = keys(host).firstOrNull { looks[it]?.iconAtMs != null }
            return SiteFace(
                host, name, SiteNames.initial(name), SiteTiles.color(host),
                iconKey?.let(iconFile), iconKey?.let { looks[it]?.iconAtMs } ?: 0L,
            )
        }
    }
}

/**
 * 网站的名字从哪来,越可靠 [rank] 越大:网页应用清单(manifest)里的 short_name / name 最可靠,
 * 页面声明的网站名(og:site_name、application-name)次之;都没有时,常见网站用内置的名字([known]);
 * 再次是首页的标题(去掉标语后最短的一段,见 [fromTitle])。别的页面的标题不拿来起名:里面哪一段是网站名说不准,登录、出错这类页面的标题
 * 末段常是「统一登录」之类的页面名,会把网站改错名。都没有时用主机名推一个。
 */
object SiteNames {
    /** 网页应用清单里的 short_name / name。 */
    const val RANK_MANIFEST = 4
    const val RANK_DECLARED = 3
    /** 来历低于它的名字(早先按别的页面的标题记下的)不再用,读进来时丢掉(见 [SiteLooks])。 */
    const val RANK_HOME_TITLE = 2
    /** 名字太长时截到这么多字(网格里一格放不下更多)。 */
    const val MAX_LEN = 12

    /**
     * 标题里网站名和页面名、标语之间常用的分隔:两边带空格的横线、冒号,竖线、下划线、间隔号,
     * 以及标语前的逗号、感叹号、句号(「百度一下，你就知道」「知乎 - 有问题，就会有答案」)。
     */
    private val SEPARATORS = Regex("""\s+[-–—:：]\s+|\s*[|｜_·•，,！!。]\s*""")

    /** 括号里的说明(「豆瓣(手机版)」「京东（JD.COM）」)。 */
    private val NOTE = Regex("""\s*[(（【\[][^()（）【】\[\]]*[)）】\]]\s*""")

    /** 只是页面名、不是网站名的段。 */
    private val GENERIC = setOf("首页", "主页", "官网", "官方网站", "欢迎", "欢迎光临", "登录", "手机版", "移动版", "home", "homepage", "welcome", "index", "login")

    /**
     * 常见网站的名字,按主机名(不计 www. / m.)找;找不到时再按可注册域名找,但只在主机名就是这个网站的主站时
     * (pan.baidu.com 不叫「百度」)。
     */
    private val KNOWN = mapOf(
        "jd.com" to "京东", "taobao.com" to "淘宝", "tmall.com" to "天猫", "baidu.com" to "百度",
        "zhihu.com" to "知乎", "douban.com" to "豆瓣", "weibo.com" to "微博", "weibo.cn" to "微博",
        "bilibili.com" to "哔哩哔哩", "pinduoduo.com" to "拼多多", "yangkeduo.com" to "拼多多",
        "meituan.com" to "美团", "dianping.com" to "大众点评", "xiaohongshu.com" to "小红书",
        "douyin.com" to "抖音", "ctrip.com" to "携程", "163.com" to "网易", "sina.com.cn" to "新浪",
        "sohu.com" to "搜狐", "qq.com" to "腾讯网", "amap.com" to "高德地图", "12306.cn" to "12306",
        "map.baidu.com" to "百度地图", "tieba.baidu.com" to "百度贴吧", "baike.baidu.com" to "百度百科",
        "pan.baidu.com" to "百度网盘", "mail.qq.com" to "QQ邮箱", "mail.163.com" to "网易邮箱",
        "music.163.com" to "网易云音乐", "movie.douban.com" to "豆瓣电影", "book.douban.com" to "豆瓣读书",
    )

    /** 内置的名字;不认得为 null。 */
    fun known(host: String): String? {
        val h = host.trim().lowercase().trimEnd('.')
        val bare = h.removePrefix("www.").removePrefix("m.")
        KNOWN[bare]?.let { return it }
        val reg = WebUrlPolicy.registrable(bare) ?: return null
        return if (bare == reg) KNOWN[reg] else null
    }

    /** 从页面上读到的东西选一个名字和它的来历:声明的网站名,或首页标题里的网站名([fromTitle]);选不出为 null。 */
    fun pick(declared: String?, title: String?, homePage: Boolean): Pair<String, Int>? {
        clean(declared)?.let { return it to RANK_DECLARED }
        if (!homePage) return null
        return fromTitle(title)?.let { it to RANK_HOME_TITLE }
    }

    /**
     * 标题里的网站名:按分隔切开、去掉括号里的说明和「首页」这类页面名,取最短的一段(网站名多半比标语短;一样短取前面的)。
     * 没有分隔的标题整个就是一段。
     */
    fun fromTitle(title: String?): String? {
        val parts = title?.split(SEPARATORS).orEmpty()
            .mapNotNull { p -> p.replace(NOTE, " ").trim().takeIf { it.isNotEmpty() && it.lowercase() !in GENERIC } }
        return parts.minByOrNull { it.length }?.let(::clean)
    }

    /** 网页应用清单里的名字:short_name 优先(给图标下面那一行用的),太长或没有用 name;都没有为 null。 */
    fun fromManifest(json: String): String? {
        val o = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }
        val short = str("short_name")
        val name = str("name")
        val pick = short?.takeIf { it.length <= MAX_LEN || name == null || name.length > it.length } ?: name ?: short
        return clean(pick?.takeIf { it.lowercase() !in GENERIC })
    }

    /** 在页面主框架里读网站名和标题的只读脚本,结果是 {site, title} 的 JSON(经 evaluateJavascript 再包一层字符串)。 */
    val SCRIPT = """(function(){try{function m(s){var e=document.querySelector(s);return e&&e.content?String(e.content):'';}
var l=document.querySelector('link[rel~="manifest"][href]');
return JSON.stringify({site:m('meta[property="og:site_name"]')||m('meta[name="application-name"]')||m('meta[name="apple-mobile-web-app-title"]'),title:String(document.title||''),manifest:l?String(l.href):''});}catch(x){return null;}})()"""

    /** 解析 [SCRIPT] 的结果:(声明的网站名, 标题);读不出为 null。 */
    fun parse(raw: String?): Pair<String?, String?>? = parseAll(raw)?.let { it.site to it.title }

    /** [SCRIPT] 读到的:声明的网站名、标题、清单地址(没有的为 null)。 */
    data class PageNames(val site: String?, val title: String?, val manifest: String?)

    fun parseAll(raw: String?): PageNames? {
        val inner = runCatching { (Json.parseToJsonElement(raw ?: return null) as? JsonPrimitive)?.takeIf { it.isString }?.content }.getOrNull() ?: return null
        val o = runCatching { Json.parseToJsonElement(inner) as? JsonObject }.getOrNull() ?: return null
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        return PageNames(str("site"), str("title"), str("manifest"))
    }

    /** 路径是空或 / 时算首页。 */
    fun isHomePage(url: String): Boolean {
        val path = runCatching { java.net.URI(url.trim()).rawPath }.getOrNull().orEmpty()
        return path.isEmpty() || path == "/"
    }

    /** 没有读到名字时:可注册域名去掉后缀(shop.example.com → example);IP 等原样。 */
    fun fallback(host: String): String {
        val h = host.trim().lowercase().removePrefix("www.")
        if ('.' !in h || h.startsWith("[") || h.all { it.isDigit() || it == '.' }) return h
        WebUrlPolicy.registrable(h)?.let { return it.substringBefore('.') }
        return h.substringBeforeLast('.')
    }

    /** 名字的第一个字(西文大写)。 */
    fun initial(name: String): String {
        val cp = name.trim().codePointAt0() ?: return "?"
        return String(Character.toChars(cp)).uppercase()
    }

    private fun String.codePointAt0(): Int? = if (isEmpty()) null else codePointAt(0)

    private fun clean(s: String?): String? {
        val t = s?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (t.length > MAX_LEN) t.take(MAX_LEN).trimEnd() else t
    }
}

/** 没有图标时网站方块的底色:按主机名(不计 www)固定选一个,同一网站每次都一样。 */
object SiteTiles {
    /** 深浅色下都压得住白字的几种颜色(ARGB)。 */
    val PALETTE = listOf(
        0xFFE5533D, 0xFFF08A24, 0xFFC9A100, 0xFF2E9E5B, 0xFF16A0A0,
        0xFF2F7DE1, 0xFF5B5BD6, 0xFF9A4FD0, 0xFFD6457F, 0xFF6B7280,
    )

    fun color(host: String): Long {
        val key = host.trim().lowercase().removePrefix("www.")
        // FNV-1a:相近的主机名也分得开,每次运行结果一样
        var h = 0x811C9DC5.toInt()
        for (ch in key) h = (h xor ch.code) * 0x01000193
        return PALETTE[Math.floorMod(h, PALETTE.size)]
    }
}
