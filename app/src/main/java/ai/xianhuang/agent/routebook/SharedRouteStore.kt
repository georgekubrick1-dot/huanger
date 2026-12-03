package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.core.routebook.ReferenceBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File

/** 按包名取共享路书。取不到(没网、没登录、服务出错)返回空或旧缓存,不抛错。 */
interface RoutebookSource {
    suspend fun books(packages: List<String>): List<ReferenceBook>
}

/**
 * 共享路书的本地缓存:按包名向服务器取(`fetch`,由网络层注入,对应 GET routebook?packages=a,b,
 * 返回 `{books:[…]}`,最多 10 本),存在 [file] 里。每个包名 [ttlMs](默认 6 小时)内不重取(上次一本没有的只缓 10 分钟);最多留 [max] 本,
 * 超出时先丢最早取到的。取不到时用旧缓存(离线可用)。只发包名,不发用户原话。
 */
class SharedRouteStore(
    private val file: File,
    private val fetch: suspend (packages: List<String>) -> JsonObject,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = TTL_MS,
    private val max: Int = MAX_BOOKS,
    /** 取不到、存不下时记一句(App 里接 Log.w;单测里不接)。 */
    private val warn: (String, Throwable?) -> Unit = { _, _ -> },
) : RoutebookSource {
    private val lock = Mutex()

    /** 一本缓存的路书和取到它的时间。 */
    private data class Cached(val book: ReferenceBook, val at: Long)
    /** 包名 → 上次取的时间与当时给的路书编号。 */
    private data class Entry(val at: Long, val ids: List<String>)
    private data class Cache(val packages: Map<String, Entry>, val books: Map<String, Cached>)

    override suspend fun books(packages: List<String>): List<ReferenceBook> = lock.withLock {
        val wanted = packages.map(String::trim).filter(String::isNotEmpty).distinct()
        if (wanted.isEmpty()) return emptyList()
        var cache = withContext(Dispatchers.IO) { load() }
        val now = clock()
        val stale = wanted.filter { p -> cache.packages[p]?.let { fresh(it, now) } != true }
        if (stale.isNotEmpty()) {
            val got = try {
                ReferenceBook.parseAll(fetch(stale))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                warn("routebook fetch failed, using cached books: ${e.javaClass.simpleName}", null)
                null
            }
            if (got != null) {
                cache = merge(cache, stale, got, now)
                withContext(Dispatchers.IO) { runCatching { save(cache) }.onFailure { warn("routebook cache not saved", it) } }
            }
        }
        wanted.flatMap { p -> cache.packages[p]?.ids.orEmpty() }.distinct().mapNotNull { cache.books[it]?.book }
    }

    /** 取到过路书的条目 [ttlMs] 内不重取;上次一本没有的只缓 [EMPTY_TTL_MS](刚有人分享的能很快取到)。 */
    private fun fresh(e: Entry, now: Long): Boolean = now - e.at in 0 until (if (e.ids.isEmpty()) minOf(ttlMs, EMPTY_TTL_MS) else ttlMs)

    /** 新取到的覆盖这几个包名之前的结果;超出上限时先丢最早取到的,包名里指向已丢路书的编号一起去掉。 */
    private fun merge(old: Cache, fetched: List<String>, got: List<ReferenceBook>, now: Long): Cache {
        val books = old.books.toMutableMap()
        got.forEach { books[it.id] = Cached(it, now) }
        val packages = old.packages.toMutableMap()
        for (p in fetched) packages[p] = Entry(now, got.filter { p in it.packages }.map { it.id })
        // 服务器没标包名的路书挂在所有这次请求的包名上
        got.filter { b -> b.packages.none(fetched::contains) }.forEach { b ->
            fetched.forEach { p -> packages[p] = packages.getValue(p).let { e -> e.copy(ids = (e.ids + b.id).distinct()) } }
        }
        // 没有包名再引用的路书不留
        val referenced = packages.values.flatMap { it.ids }.toSet()
        books.keys.retainAll(referenced)
        if (books.size > max) {
            val keep = books.values.sortedByDescending { it.at }.take(max).map { it.book.id }.toSet()
            books.keys.retainAll(keep)
            packages.replaceAll { _, e -> e.copy(ids = e.ids.filter(books::containsKey)) }
        }
        return Cache(packages, books)
    }

    private fun load(): Cache = try {
        if (!file.exists()) EMPTY else {
            val o = Json.parseToJsonElement(file.readText()) as JsonObject
            val books = (o["books"] as? JsonArray).orEmpty().mapNotNull { e ->
                val b = e as? JsonObject ?: return@mapNotNull null
                val book = (b["book"] as? JsonObject)?.let(ReferenceBook::parse) ?: return@mapNotNull null
                Cached(book, (b["at"] as? JsonPrimitive)?.longOrNull ?: 0L)
            }.associateBy { it.book.id }
            val packages = (o["packages"] as? JsonObject).orEmpty().mapNotNull { (p, e) ->
                if (p.startsWith(OLD_LABEL_KEY)) return@mapNotNull null
                val x = e as? JsonObject ?: return@mapNotNull null
                p to Entry((x["at"] as? JsonPrimitive)?.longOrNull ?: 0L,
                    (x["ids"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
            }.toMap()
            Cache(packages, books)
        }
    } catch (e: Exception) {
        // 缓存坏了就当没有
        EMPTY
    }

    private fun save(c: Cache) {
        val o = JsonObject(mapOf(
            "version" to JsonPrimitive(1),
            "packages" to JsonObject(c.packages.mapValues { (_, e) ->
                JsonObject(mapOf("at" to JsonPrimitive(e.at), "ids" to JsonArray(e.ids.map(::JsonPrimitive))))
            }),
            "books" to JsonArray(c.books.values.map { JsonObject(mapOf("at" to JsonPrimitive(it.at), "book" to ReferenceBook.toJson(it.book))) }),
        ))
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    companion object {
        const val TTL_MS = 6 * 60 * 60 * 1000L
        /** 上次一本没取到的包名多久后重取。 */
        const val EMPTY_TTL_MS = 10 * 60 * 1000L
        const val MAX_BOOKS = 500
        const val FILE = "routebook/shared.json"
        /** 0.6.18 及以前按「包名组 + 标签」记的缓存条目以它开头;读缓存时丢掉。 */
        private const val OLD_LABEL_KEY = '\u0001'
        private val EMPTY = Cache(emptyMap(), emptyMap())
    }
}
