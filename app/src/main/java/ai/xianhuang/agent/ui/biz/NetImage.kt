package ai.xianhuang.agent.ui.biz

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.theme.HuangerIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 业务页面的网络图片:后台取、按需缩小、内存里留一些。后端给的多是 15 分钟到 1 小时有效的签名地址,
 * 所以缓存键用 [cacheKey](私聊图片用 mediaId,其余用去掉查询串的地址),不落盘。
 */
object NetImages {
    private val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 16).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** 去掉签名参数的地址,同一张图换了签名也命中。 */
    fun keyOf(url: String): String = url.substringBefore('?')

    fun cached(key: String): Bitmap? = cache.get(key)

    /**
     * 头像这类小图(长边 ≤ [DISK_MAX_SIDE])另存一份缩好的到磁盘(`cache/net-avatars/`,键哈希作文件名,最多 [DISK_MAX_FILES] 张),
     * 进程重开后第一帧就能同步读出来画,不先画默认头像再换(0.6.18.3)。退出登录时 [clear] 删掉。
     */
    const val DISK_MAX_SIDE = 256
    private const val DISK_MAX_FILES = 300
    private const val DISK_DIR = "net-avatars"
    @Volatile private var diskRoot: java.io.File? = null

    private fun diskFile(context: android.content.Context?, key: String): java.io.File? {
        val root = diskRoot ?: context?.applicationContext?.cacheDir?.let { java.io.File(it, DISK_DIR) }?.also { diskRoot = it } ?: return null
        val name = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return java.io.File(root, "$name.png")
    }

    /**
     * 内存里有就给;没有且是小图时同步读磁盘那份(几 KB 的 PNG,解码一两毫秒),读到放进内存。给组合第一帧用。
     */
    fun cachedOrDisk(key: String, maxSide: Int, context: android.content.Context?): Bitmap? {
        cache.get(key)?.let { return it }
        if (maxSide > DISK_MAX_SIDE) return null
        val f = diskFile(context, key)?.takeIf { it.isFile } ?: return null
        return runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull()?.also { cache.put(key, it) }
    }

    private fun saveToDisk(context: android.content.Context?, key: String, bitmap: Bitmap) {
        val f = diskFile(context, key) ?: return
        runCatching {
            val dir = f.parentFile ?: return
            dir.mkdirs()
            val tmp = java.io.File(dir, "${f.name}.tmp")
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            dir.listFiles()?.filter { it.extension == "png" }?.takeIf { it.size > DISK_MAX_FILES }
                ?.sortedByDescending { it.lastModified() }?.drop(DISK_MAX_FILES)?.forEach { it.delete() }
        }
    }

    /** 退出登录:内存和磁盘里的图都丢掉,下个账号看不到上个账号的头像。 */
    fun clear(context: android.content.Context) {
        cache.evictAll()
        runCatching { java.io.File(context.cacheDir, DISK_DIR).deleteRecursively() }
    }

    /** [context] 给 content:// 地址用(本地待发的图片),也用来找小图的磁盘缓存。 */
    suspend fun load(url: String, key: String = keyOf(url), maxSide: Int = 1080, context: android.content.Context? = null): Bitmap? = cache.get(key) ?: withContext(Dispatchers.IO) {
        if (url.startsWith("content://") || url.startsWith("file://")) {
            return@withContext runCatching {
                context?.contentResolver?.openInputStream(android.net.Uri.parse(url))?.use { decode(it.readBytes(), maxSide) }
            }.getOrNull()?.also { cache.put(key, it) }
        }
        cachedOrDisk(key, maxSide, context)?.let { return@withContext it }
        runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val bytes = r.body?.bytes() ?: return@use null
                decode(bytes, maxSide)
            }
        }.getOrNull()?.also {
            cache.put(key, it)
            if (maxSide <= DISK_MAX_SIDE) saveToDisk(context, key, it)
        }
    }

    /** 先读尺寸再按 2 的幂缩小,长边不超过 [maxSide]。 */
    fun decode(bytes: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

/**
 * 一张网络图片;没取到时优先画 [fallbackRes] 本地图片,否则 [fallback] 给了就写那句话,再否则 [placeholder] 为 true 时画图片图标。
 * [refresh]:地址取不到图时(多半是签名过期,对话里存下的卡片会这样)问一个新地址再取一次。
 */
@Composable
fun NetImage(
    url: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    cacheKey: String? = null,
    fallback: String? = null,
    contentDescription: String? = null,
    maxSide: Int = 720,
    placeholder: Boolean = false,
    refresh: (suspend () -> String?)? = null,
    fallbackRes: Int? = null,
) {
    val bitmap = rememberNetBitmap(url, cacheKey, maxSide, refresh)
    val k = LocalXhCardColors.current
    Box(modifier.clip(shape).background(k.coverPlaceholder), contentAlignment = Alignment.Center) {
        val b = bitmap
        if (b != null) {
            Image(b.asImageBitmap(), contentDescription, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        } else if (fallbackRes != null && (fallbackRes != ai.xianhuang.agent.R.drawable.shop_cover_fallback || url.isNullOrBlank())) {
            val themedFallback = if (fallbackRes == ai.xianhuang.agent.R.drawable.shop_cover_fallback && ai.xianhuang.agent.ui.theme.HuangerTheme.colors.isDark) {
                ai.xianhuang.agent.R.drawable.shop_cover_fallback_dark
            } else fallbackRes
            Image(androidx.compose.ui.res.painterResource(themedFallback), contentDescription, Modifier.matchParentSize(), contentScale = ContentScale.Fit)
        } else if (fallback != null) {
            Text(fallback, style = XhType.CardMeta.copy(color = k.meta))
        } else if (placeholder) {
            Icon(HuangerIcons.Photo, null, Modifier.size(28.dp), tint = k.muted)
        }
    }
}

/**
 * 取一张网络图片(先看内存缓存,小图再同步看磁盘缓存,有就第一帧直接画);[url] 取不到时用 [refresh] 问一个新地址再取一次。取不到为 null。
 * [cacheKey] 为空时用去掉查询串的地址。
 */
@Composable
fun rememberNetBitmap(url: String?, cacheKey: String? = null, maxSide: Int = 720, refresh: (suspend () -> String?)? = null): Bitmap? {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val key = cacheKey ?: url?.let(NetImages::keyOf)
    val initial = androidx.compose.runtime.remember(key, maxSide) { key?.let { NetImages.cachedOrDisk(it, maxSide, context) } }
    val bitmap by produceState(initial, url, key, maxSide) {
        value = initial
        if (value != null) return@produceState
        if (url != null) value = NetImages.load(url, key ?: NetImages.keyOf(url), maxSide, context)
        if (value == null && refresh != null) {
            val fresh = runCatching { refresh() }.getOrNull()
            if (fresh != null && fresh != url) value = NetImages.load(fresh, NetImages.keyOf(fresh), maxSide, context)
        }
    }
    return bitmap
}
