package ai.xianhuang.agent.about

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** 一个发布的版本:版本号(不带 v)、标题、更新说明(Markdown)、发布日期、发布页、APK 直链。 */
data class ReleaseInfo(
    val version: String,
    val name: String,
    /** 更新说明。 */
    val notes: String,
    /** 发布日期 yyyy-MM-dd;来源没写时为空。 */
    val date: String?,
    val pageUrl: String,
    val apkUrl: String?,
    /** APK 附件的字节数;接口没给时为空。 */
    val apkSize: Long? = null,
    /** APK 附件的摘要,形如 `sha256:<hex>`;较早的附件没有,这时只靠包名、版本号和签名把关。 */
    val apkDigest: String? = null,
    /** 能拼出 [apkUrl] 那个安装包的增量补丁(XHDLT1);清单没给(旧后端、开关关着)为空。 */
    val patches: List<ApkPatch> = emptyList(),
    /**
     * 商店包(`/app/latest?channel=store`)才有:更新去哪([UpdateTarget],没给时按商店)、要打开的链接
     * (`market://details?id=…` 或官网下载页)、打不开时的 https 备用链接。商店包只用浏览器 / 应用商店打开,从不在 App 里下载安装。
     */
    val target: UpdateTarget? = null,
    val openUrl: String? = null,
    val fallbackUrl: String? = null,
) {
    /** 「从 GitHub 下载」打开的地址:有 APK 直链就下 APK,没有就打开发布页。 */
    val downloadUrl: String get() = apkUrl ?: pageUrl
}

/** 一个增量补丁:手机上装着 SHA-256 为 [fromSha256] 的 APK 时,下 [url] 拼出所属安装包。 */
data class ApkPatch(val fromSha256: String, val url: String, val size: Long?, val digest: String?)
/** 商店包的更新去哪:应用商店(store)还是官网(web)。 */
enum class UpdateTarget { Store, Web }

/**
 * 读 GitHub 发布页接口(releases/latest)的版本信息:tag_name、name、body、published_at、html_url,
 * 以及 assets 里适合本机的 APK 的 browser_download_url(见 [pickApk])。
 */
object Releases {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 发布里除了全架构的 `Huanger-v<版本>.apk`,还可能有只带某个架构原生库的包,名字以 `-<后缀>.apk` 结尾。
     * 键是 Android 的 ABI 名,值是附件名后缀。
     */
    private val ABI_APK_SUFFIX = mapOf("arm64-v8a" to "arm64")

    /** [deviceAbis] 是本机支持的 ABI,按偏好排序(Build.SUPPORTED_ABIS);为空时只取全架构包。 */
    fun fromGitHub(text: String, deviceAbis: List<String> = emptyList()): ReleaseInfo {
        val o = json.parseToJsonElement(text).jsonObject
        val tag = o.str("tag_name") ?: error("no tag_name")
        val body = o.str("body").orEmpty()
        val apk = o["assets"]?.let { a ->
            runCatching { a.jsonArray }.getOrNull()?.map { it.jsonObject }?.let { pickApk(it, deviceAbis) }
        }
        val version = AppVersion.normalize(tag)
        return ReleaseInfo(
            version = version,
            name = o.str("name")?.takeIf { it.isNotBlank() } ?: version,
            notes = body.trim(),
            date = o.str("published_at")?.take(10)?.takeIf { it.length == 10 },
            pageUrl = o.str("html_url") ?: "${HuangerLinks.RELEASES}/tag/$tag",
            apkUrl = apk?.str("browser_download_url"),
            apkSize = apk?.strOrNumber("size")?.toLongOrNull(),
            apkDigest = apk?.str("digest"),
            patches = apk?.let(::patchesOf).orEmpty(),
        )
    }

    /** 安装包下的 patches:from 必须是 `sha256:<64 位十六进制>`,其余字段不全的丢掉。 */
    private fun patchesOf(apk: JsonObject): List<ApkPatch> =
        runCatching { apk["patches"]?.jsonArray }.getOrNull().orEmpty().mapNotNull { e ->
            val p = runCatching { e.jsonObject }.getOrNull() ?: return@mapNotNull null
            val from = p.str("from")?.takeIf { SHA.matches(it) }?.substringAfter(':')?.lowercase() ?: return@mapNotNull null
            val url = p.str("browser_download_url") ?: return@mapNotNull null
            ApkPatch(from, url, p.strOrNumber("size")?.toLongOrNull(), p.str("digest"))
        }

    private val SHA = Regex("sha256:[0-9a-fA-F]{64}")

    /**
     * 商店包的版本清单(`/app/latest?channel=store`):只认 tag_name 的版本号,外加 `update_target`、`open_url`、`fallback_url`;
     * 不看 assets、published_at。服务端没有新版时回 `{}`(没有 tag_name),返回 null,当「已是最新」。
     * 没有 `update_target` 按 store 处理;store 档没给 open_url 时用 `market://details?id=<包名>`。
     */
    fun fromStore(text: String, packageName: String): ReleaseInfo? {
        val o = json.parseToJsonElement(text).jsonObject
        val tag = o.str("tag_name")?.takeIf { it.isNotBlank() } ?: return null
        val version = AppVersion.normalize(tag)
        val target = if (o.str("update_target")?.trim()?.lowercase() == "web") UpdateTarget.Web else UpdateTarget.Store
        val open = o.str("open_url")?.takeIf { it.isNotBlank() }
            ?: if (target == UpdateTarget.Store) "market://details?id=$packageName" else HuangerLinks.WEBSITE
        val fallback = o.str("fallback_url")?.takeIf { it.isNotBlank() }
            ?: if (target == UpdateTarget.Store) "https://app.mi.com/details?id=$packageName" else HuangerLinks.WEBSITE
        return ReleaseInfo(
            version = version,
            name = o.str("name")?.takeIf { it.isNotBlank() } ?: version,
            notes = o.str("body").orEmpty().trim(),
            date = o.str("published_at")?.take(10)?.takeIf { it.length == 10 },
            pageUrl = o.str("html_url") ?: fallback,
            apkUrl = null,
            target = target, openUrl = open, fallbackUrl = fallback,
        )
    }

    /**
     * 本机支持某个架构、发布里又有这个架构的专用包时取专用包(更小);否则取全架构包。
     * 只有别的架构的专用包时不取(装不上),这时打开发布页。
     */
    private fun pickApk(assets: List<JsonObject>, deviceAbis: List<String>): JsonObject? {
        val apks = assets.filter { it.str("name")?.endsWith(".apk", ignoreCase = true) == true }
        fun named(suffix: String) = apks.firstOrNull { it.str("name")!!.endsWith("-$suffix.apk", ignoreCase = true) }
        val forDevice = deviceAbis.firstNotNullOfOrNull { abi -> ABI_APK_SUFFIX[abi]?.let(::named) }
        val universal = apks.firstOrNull { a -> ABI_APK_SUFFIX.values.none { a.str("name")!!.endsWith("-$it.apk", ignoreCase = true) } }
        return forDevice ?: universal
    }

    /** 存盘用:记下最近一次查到的版本,下次打开 App 时红点还在。 */
    fun toJson(r: ReleaseInfo): JsonObject = buildJsonObject {
        put("version", r.version)
        put("name", r.name)
        put("notes", r.notes)
        r.date?.let { put("date", it) }
        put("pageUrl", r.pageUrl)
        r.apkUrl?.let { put("apkUrl", it) }
        r.apkSize?.let { put("apkSize", it) }
        r.apkDigest?.let { put("apkDigest", it) }
        if (r.patches.isNotEmpty()) put("patches", kotlinx.serialization.json.buildJsonArray {
            r.patches.forEach { p -> add(buildJsonObject {
                put("from", "sha256:${p.fromSha256}"); put("browser_download_url", p.url)
                p.size?.let { put("size", it) }; p.digest?.let { put("digest", it) }
            }) }
        })
        r.target?.let { put("target", it.name) }
        r.openUrl?.let { put("openUrl", it) }
        r.fallbackUrl?.let { put("fallbackUrl", it) }
    }

    fun fromJson(o: JsonObject): ReleaseInfo? = runCatching {
        ReleaseInfo(
            version = o.str("version")!!, name = o.str("name") ?: o.str("version")!!, notes = o.str("notes").orEmpty(),
            date = o.str("date"), pageUrl = o.str("pageUrl") ?: HuangerLinks.RELEASES, apkUrl = o.str("apkUrl"),
            apkSize = o.strOrNumber("apkSize")?.toLongOrNull(), apkDigest = o.str("apkDigest"),
            patches = patchesOf(o),
            target = o.str("target")?.let { t -> UpdateTarget.entries.firstOrNull { it.name == t } },
            openUrl = o.str("openUrl"), fallbackUrl = o.str("fallbackUrl"),
        )
    }.getOrNull()

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.strOrNumber(key: String): String? = (this[key] as? JsonPrimitive)?.content
}
