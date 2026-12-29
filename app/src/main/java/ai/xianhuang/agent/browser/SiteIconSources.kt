package ai.xianhuang.agent.browser

import ai.xianhuang.agent.core.net.LocalHosts
import ai.xianhuang.agent.core.cap.web.WebUrlPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI

/**
 * 网站自己声明的一个图标:地址、声明的边长([px],没写或写 any 为 0)、从哪来([kind])。
 */
data class IconCandidate(val url: String, val px: Int, val kind: IconKind)

enum class IconKind {
    /** `<link rel="icon">`。 */
    Icon,
    /** `<link rel="apple-touch-icon">`(给桌面图标用,多半 120–180 像素、不透明)。 */
    AppleTouch,
    /** 网页应用清单(manifest)里的 icons。 */
    Manifest,
    /** 页面没声明时按惯例试的 /apple-touch-icon.png。 */
    Guess,
}

/**
 * 网站图标的来源:WebView 自己给的图标([UserBrowser] 的 onIcon)多半只有 16–32 像素,网格里发糊。
 * 页面加载完后读页面声明的图标(link rel=icon / apple-touch-icon / manifest),挑一个够清楚的下载存下。
 *
 * 隐私:读页面只取这几个 link 的地址,不取页面内容;下载不带 Cookie(独立的客户端,没有 CookieJar),
 * 只存解出来的图片;公网页面不去拿本机、局域网地址上的图标,https 页面不降到 http。
 */
object SiteIconSources {
    /** 声明的边长到这么大就够清楚,不再找更大的。 */
    const val GOOD_PX = 96
    /** 比这小的声明图标不下载(WebView 给的图标就有这么大)。 */
    const val MIN_DECLARED_PX = 48
    /** 一次至多试这么多个地址。 */
    const val MAX_TRIES = 3
    /** 清单、图标文件至多这么大(字节)。 */
    const val MAX_ICON_BYTES = 1L shl 20
    const val MAX_MANIFEST_BYTES = 128L shl 10

    /** 在页面主框架里读图标声明的只读脚本:[{rel,href,sizes,type}] 的 JSON(经 evaluateJavascript 再包一层字符串)。 */
    val SCRIPT = """(function(){try{var o=[],l=document.querySelectorAll('link[rel][href]');for(var i=0;i<l.length&&o.length<24;i++){var e=l[i],r=String(e.rel||'').toLowerCase();
if(/(^|\s)(icon|apple-touch-icon|apple-touch-icon-precomposed|manifest)(\s|$)/.test(r))o.push({rel:r,href:String(e.href||''),sizes:String(e.getAttribute('sizes')||''),type:String(e.type||'')});}
return JSON.stringify(o);}catch(x){return null;}})()"""

    /** 解析 [SCRIPT] 的结果:声明的图标,和清单地址(没有为 null)。读不出为 null。 */
    fun parseLinks(raw: String?): Pair<List<IconCandidate>, String?>? {
        val inner = runCatching { (Json.parseToJsonElement(raw ?: return null) as? JsonPrimitive)?.takeIf { it.isString }?.content }.getOrNull() ?: return null
        val arr = runCatching { Json.parseToJsonElement(inner) as? JsonArray }.getOrNull() ?: return null
        val icons = mutableListOf<IconCandidate>()
        var manifest: String? = null
        for (e in arr) {
            val o = e as? JsonObject ?: continue
            fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty().trim()
            val rel = str("rel").split(Regex("\\s+")).toSet()
            val href = str("href").takeIf { it.isNotEmpty() } ?: continue
            if ("manifest" in rel) {
                if (manifest == null) manifest = href
                continue
            }
            if (isSvg(href, str("type"))) continue
            val kind = if ("apple-touch-icon" in rel || "apple-touch-icon-precomposed" in rel) IconKind.AppleTouch else IconKind.Icon
            icons += IconCandidate(href, sizePx(str("sizes")), kind)
        }
        return icons to manifest
    }

    /** 解析网页应用清单里的 icons;src 按清单地址补全。只用来显示,maskable(四周留了安全区)排在后面。 */
    fun parseManifest(json: String, manifestUrl: String): List<IconCandidate> {
        val o = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return emptyList()
        val arr = o["icons"] as? JsonArray ?: return emptyList()
        val any = mutableListOf<IconCandidate>()
        val maskable = mutableListOf<IconCandidate>()
        for (e in arr) {
            val i = e as? JsonObject ?: continue
            fun str(k: String) = (i[k] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty().trim()
            val src = resolve(manifestUrl, str("src")) ?: continue
            if (isSvg(src, str("type"))) continue
            val purpose = str("purpose").lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val c = IconCandidate(src, sizePx(str("sizes")), IconKind.Manifest)
            if (purpose.isEmpty() || "any" in purpose) any += c else if ("maskable" in purpose) maskable += c
        }
        return any + maskable
    }

    /**
     * 排出要试的地址:声明够大的(从刚够大的开始,省流量),再是没写大小的桌面图标和清单图标,再是按惯例猜的
     * /apple-touch-icon.png(页面没声明桌面图标时),最后是比够大小一些的;太小的、不该去拿的(见 [allowed])不要。同一地址只试一次。
     */
    fun rank(declared: List<IconCandidate>, pageUrl: String): List<IconCandidate> {
        val ok = declared.filter { allowed(it.url, pageUrl) }.distinctBy { it.url }
        val big = ok.filter { it.px >= GOOD_PX }.sortedBy { it.px }
        val unknown = ok.filter { it.px == 0 && it.kind != IconKind.Icon }
        val guess = if (ok.none { it.kind == IconKind.AppleTouch }) origin(pageUrl)?.let { listOf(IconCandidate("$it/apple-touch-icon.png", 0, IconKind.Guess)) } else null
        val small = ok.filter { it.px in MIN_DECLARED_PX until GOOD_PX }.sortedByDescending { it.px }
        return (big + unknown + guess.orEmpty() + small).distinctBy { it.url }
    }

    /**
     * 能不能去拿这个图标:只要 http(s);https 页面不拿 http 的;公网页面不拿本机、局域网地址上的
     * (页面写什么就去连什么,会让 App 替网页去敲局域网里的设备)。
     */
    fun allowed(iconUrl: String, pageUrl: String): Boolean {
        val icon = runCatching { URI(iconUrl.trim()) }.getOrNull() ?: return false
        val page = runCatching { URI(pageUrl.trim()) }.getOrNull() ?: return false
        val scheme = icon.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") return false
        if (scheme == "http" && page.scheme?.lowercase() == "https") return false
        val host = icon.host?.takeIf { it.isNotEmpty() } ?: return false
        val pageHost = page.host.orEmpty()
        return !LocalHosts.isLocal(host) || LocalHosts.isLocal(pageHost)
    }

    /** sizes 里最大的一个边长(取宽高里小的);any、没写、写错为 0。 */
    fun sizePx(sizes: String): Int = sizes.lowercase().split(Regex("\\s+")).maxOfOrNull { s ->
        val (w, h) = s.split('x').takeIf { it.size == 2 } ?: return@maxOfOrNull 0
        minOf(w.toIntOrNull() ?: 0, h.toIntOrNull() ?: 0)
    } ?: 0

    fun resolve(base: String, href: String): String? {
        if (href.isEmpty()) return null
        return runCatching { URI(base.trim()).resolve(href.trim()).toString() }.getOrNull()
    }

    private fun origin(url: String): String? {
        val u = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val scheme = u.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
        val host = u.rawAuthority?.takeIf { WebUrlPolicy.host(url) != null } ?: return null
        return "$scheme://$host"
    }

    private fun isSvg(url: String, type: String): Boolean =
        type.lowercase().contains("svg") || url.substringBefore('?').substringBefore('#').lowercase().endsWith(".svg")
}

/**
 * 下载图标和清单:不带 Cookie、不走缓存、自己跟跳转(至多 [MAX_REDIRECTS] 次,每一跳的地址都要过 [SiteIconSources.allowed]),
 * 只收 2xx、大小不超过上限的回应。[client] 由调用方给(App 里是跟着网络代理设置的那个)。
 */
class SiteIconFetcher(private val client: OkHttpClient) {
    /** 图标的原始字节;不是图片、太大、失败为 null。 */
    fun icon(url: String, pageUrl: String, userAgent: String?): ByteArray? =
        get(url, pageUrl, userAgent, "image/*,*/*;q=0.5", SiteIconSources.MAX_ICON_BYTES) { type ->
            type == null || type.startsWith("image/") || type == "application/octet-stream"
        }

    /** 清单文字;不是 JSON、太大、失败为 null。 */
    fun manifest(url: String, pageUrl: String, userAgent: String?): String? =
        get(url, pageUrl, userAgent, "application/manifest+json,application/json,*/*;q=0.5", SiteIconSources.MAX_MANIFEST_BYTES) { type ->
            type == null || !type.startsWith("text/html")
        }?.toString(Charsets.UTF_8)

    private fun get(url: String, pageUrl: String, userAgent: String?, accept: String, max: Long, typeOk: (String?) -> Boolean): ByteArray? {
        var next = url
        // 自己跟跳转:每一跳都先过 allowed,不让跳转把请求带到局域网或降到 http
        repeat(MAX_REDIRECTS + 1) {
            if (!SiteIconSources.allowed(next, pageUrl)) return null
            val req = runCatching {
                Request.Builder().url(next).header("Accept", accept).apply { userAgent?.let { header("User-Agent", it) } }.build()
            }.getOrNull() ?: return null
            val result = runCatching {
                client.newCall(req).execute().use { r ->
                    if (r.isRedirect) return@use Hop(redirect = r.header("Location")?.let { SiteIconSources.resolve(next, it) } ?: return null)
                    if (!r.isSuccessful) return null
                    val body = r.body ?: return null
                    val type = body.contentType()?.let { "${it.type}/${it.subtype}".lowercase() }
                    if (!typeOk(type)) return null
                    if (body.contentLength() > max) return null
                    val source = body.source()
                    // 读到上限多一个字节:读得到就是太大
                    if (source.request(max + 1)) return null
                    Hop(bytes = source.buffer.readByteArray().takeIf { it.isNotEmpty() } ?: return null)
                }
            }.getOrNull() ?: return null
            result.bytes?.let { return it }
            next = result.redirect ?: return null
        }
        return null
    }

    private class Hop(val bytes: ByteArray? = null, val redirect: String? = null)

    companion object {
        const val MAX_REDIRECTS = 3

        /** 给 [SiteIconFetcher] 用的客户端:不跟跳转(自己跟)、没有 Cookie、没有缓存、超时短。 */
        fun client(base: OkHttpClient.Builder = OkHttpClient.Builder()): OkHttpClient.Builder = base
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
    }
}
