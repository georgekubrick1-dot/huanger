package ai.xianhuang.agent.account

import ai.xianhuang.agent.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * 运营后台配的一条活动横幅(后端 docs/event-banner.md、ADR 0049)。
 * [imageUrl] 是限时签名地址,图片缓存键去掉查询串;[title] 是无障碍朗读文案。
 */
data class EventBanner(
    val id: String,
    val imageUrl: String,
    val width: Int,
    val height: Int,
    val title: String,
    val linkUrl: String?,
    val startsAt: Long?,
    val endsAt: Long?,
    val version: Int,
) {
    /** 后端已经按时间过滤过;这里再看一眼,免得缓存的那一份在结束时间之后还挂着。 */
    fun liveAt(nowMs: Long): Boolean = (startsAt == null || nowMs >= startsAt) && (endsAt == null || nowMs < endsAt)
}

/** 点横幅去哪儿:没有链接、https 网址(系统浏览器)、App 内页面([code] 是 `BizPage.encode` 的结果)。 */
sealed interface EventBannerTarget {
    data object None : EventBannerTarget
    data class Web(val url: String) : EventBannerTarget
    data class Page(val code: String) : EventBannerTarget
}

/**
 * 活动横幅:左侧栏打开时向网关 `GET /v1/huanger/app/event-banner?placement=…` 取一次(不用登录),
 * 只放内存、一分钟内不重复取。**没配、关着、请求失败一律不显示**,不落盘、不留本地兜底图。
 */
object EventBannerStore {
    const val DRAWER = "DRAWER"
    const val APP_LINK_PREFIX = "xianhuang://page/"
    private const val TTL_MS = 60_000L
    private val PAGE_CODE = Regex("^[A-Za-z0-9_|.:-]{1,200}$")
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    private class Entry(val banner: EventBanner?, val at: Long)
    private val cache = mutableMapOf<String, Entry>()

    /** 内存里还新鲜的那一份(界面第一帧用,避免侧栏每次打开横幅闪一下);没有时为 null。 */
    fun cached(placement: String = DRAWER, nowMs: Long = System.currentTimeMillis()): EventBanner? = synchronized(cache) {
        cache[placement]?.takeIf { nowMs - it.at < TTL_MS }?.banner?.takeIf { it.liveAt(nowMs) }
    }

    /** 取当前横幅;失败返回 null(不显示),也记一分钟,别在没网时侧栏每开一次都重试。 */
    suspend fun fetch(placement: String = DRAWER): EventBanner? {
        val now = System.currentTimeMillis()
        synchronized(cache) { cache[placement]?.takeIf { now - it.at < TTL_MS } }?.let { return it.banner?.takeIf { b -> b.liveAt(now) } }
        val banner = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(HuangerAccount.base() + "/app/event-banner?placement=$placement")
                    .header("User-Agent", "Huanger/${BuildConfig.VERSION_NAME}").get().build()
                http.newCall(req).execute().use { r -> if (r.isSuccessful) parse(r.body?.string().orEmpty()) else null }
            }.getOrNull()
        }
        synchronized(cache) { cache[placement] = Entry(banner, now) }
        return banner?.takeIf { it.liveAt(now) }
    }

    /** 解析 `{"banner": {…} | null}`;缺图片地址、宽高不对、整体认不出时为 null。 */
    fun parse(text: String): EventBanner? = runCatching {
        val o = (json.parseToJsonElement(text).jsonObject["banner"] as? JsonObject) ?: return null
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        fun i(k: String) = (o[k] as? JsonPrimitive)?.intOrNull
        fun t(k: String) = s(k)?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        val url = s("imageUrl")?.takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: return null
        val w = i("width")?.takeIf { it > 0 } ?: return null
        val h = i("height")?.takeIf { it > 0 } ?: return null
        EventBanner(s("id").orEmpty(), url, w, h, s("title").orEmpty(), s("linkUrl"), t("startsAt"), t("endsAt"), i("version") ?: 0)
    }.getOrNull()

    /** 链接分流:只认 https 与 `xianhuang://page/<页面码>`,其余(后端本该拒掉的)一律当没有链接。 */
    fun target(link: String?): EventBannerTarget {
        val l = link?.trim().orEmpty()
        return when {
            l.startsWith("https://", ignoreCase = true) && l.length > "https://".length -> EventBannerTarget.Web(l)
            l.startsWith(APP_LINK_PREFIX) -> l.removePrefix(APP_LINK_PREFIX).takeIf { PAGE_CODE.matches(it) }
                ?.let { EventBannerTarget.Page(it) } ?: EventBannerTarget.None
            else -> EventBannerTarget.None
        }
    }
}
