package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agenda.*
import ai.xianhuang.agent.core.biz.BizApiError
import ai.xianhuang.agent.core.biz.BizHttp
import java.time.Instant
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

interface AgendaRemote {
    suspend fun create(owner: String, item: AgendaItem): AgendaItem
    suspend fun update(owner: String, item: AgendaItem): AgendaItem
    suspend fun delete(owner: String, item: AgendaItem)
    suspend fun page(owner: String, cursor: String?): Pair<List<AgendaItem>, String?>
}

/** Full incremental-mode scan from epoch intentionally trades bandwidth for clock-safe recoverability.
 * Every pass repeats the entire overlap; cursors are opaque, and version merging tolerates non-snapshot pages.
 */
class AgendaCloudSync(private val store: FileAgendaStore, private val remote: AgendaRemote, private val owner: () -> String?) {
    private val mutex = Mutex()
    private fun sameBusiness(a: AgendaItem, b: AgendaItem): Boolean = a.sameBusiness(b)
    suspend fun sync() = mutex.withLock {
        val account = owner() ?: return@withLock
        try {
            store.switchAccount(account)
            for (sent in store.pending(account)) {
                if (owner() != account) return@withLock
                try {
                    if (sent.deleted && sent.serverId != null) {
                        remote.delete(account, sent)
                        store.acknowledge(account, sent, sent.copy(syncState = AgendaSyncState.SYNCED))
                    } else {
                        // Even a locally deleted create must POST its stable id once, then delete the server row.
                        val attempted = if (sent.serverId == null) store.createAttempt(account, sent) else sent
                        val received = if (sent.serverId == null) remote.create(account, attempted) else remote.update(account, sent)
                        if (sent.serverId == null && !sent.deleted && !received.deleted && !sameBusiness(attempted, received)) {
                            store.bindConflict(account, sent, received)
                        } else if (sent.deleted && !received.deleted) {
                            remote.delete(account, received)
                            store.acknowledge(account, sent, received.copy(deleted = true))
                        } else store.acknowledge(account, attempted, received)
                    }
                } catch (e: BizApiError) {
                    if (e.status == 409) store.conflict(account, sent)
                    else if (e.status == 404) break
                    else throw e
                }
            }
            var cursor: String? = null
            val seen = mutableSetOf<String>()
            do {
                if (owner() != account) return@withLock
                val (items, next) = remote.page(account, cursor)
                items.forEach { store.mergeRemote(account, it) }
                cursor = next
                check(cursor == null || seen.add(cursor!!)) { "repeated agenda cursor" }
            } while (cursor != null)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Durable pending rows survive; next periodic pass retries. Never log tokens/body. */ }
    }
}

/** Uses BizApi's BizHttp, but pins the authenticated token before a request to prevent cross-account sends. */
class HttpAgendaRemote(private val http: BizHttp, private val owner: () -> String?, private val token: (String) -> String?) : AgendaRemote {
    private fun headers(account: String): Map<String, String> {
        check(owner() == account) { "agenda account changed" }
        val access = token(account) ?: error("agenda authentication missing")
        check(owner() == account) { "agenda account changed" }
        return mapOf("Authorization" to "Bearer $access")
    }
    private fun path(id: String) = "/v1/agenda/" + URLEncoder.encode(id, "UTF-8")
    override suspend fun create(owner: String, item: AgendaItem): AgendaItem = decode(http.sendJson("POST", "/v1/agenda",
        body(item, true), JsonObject.serializer(), headers(owner)))
    override suspend fun update(owner: String, item: AgendaItem): AgendaItem = decode(http.sendJson("PATCH", path(requireNotNull(item.serverId)),
        body(item, false), JsonObject.serializer(), headers(owner)))
    override suspend fun delete(owner: String, item: AgendaItem) = http.call("DELETE", path(requireNotNull(item.serverId)), headers = headers(owner))
    override suspend fun page(owner: String, cursor: String?): Pair<List<AgendaItem>, String?> {
        val url = http.url("/v1/agenda", mapOf("updatedSince" to "1970-01-01T00:00:00.000Z", "limit" to 100, "cursor" to cursor))
        val req = http.request(url).apply { headers(owner).forEach { (k, v) -> header(k, v) } }.get().build()
        val response = Json.parseToJsonElement(http.send(req)).jsonObject
        return response.getValue("items").jsonArray.map { decode(it.jsonObject) } to response["nextCursor"]?.jsonPrimitive?.contentOrNull
    }
    internal fun body(item: AgendaItem, create: Boolean): JsonObject = buildJsonObject {
        if (create) { put("clientId", item.clientId); put("threadId", item.threadId) }
        else put("expectedVersion", requireNotNull(item.serverVersion))
        put("kind", item.businessKind.name); put("status", item.status.name); put("title", item.title)
        fun date(k: String, ms: Long?) { put(k, ms?.let { JsonPrimitive(Instant.ofEpochMilli(it).toString()) } ?: JsonNull) }
        date("startAt", item.atMs); date("endAt", item.endMs); date("expiresAt", item.expiresAtMs); date("etaAt", item.etaAtMs)
        put("place", item.place); put("note", item.note); put("merchant", item.merchant); put("spec", item.spec)
        put("quantity", item.quantity); put("amountCents", item.amountCents); put("amountEstimated", item.amountEstimated)
        put("queueNo", item.queueNo); put("payUrl", item.payUrl); put("sourceApp", item.sourceApp); put("sourceOrderNo", item.sourceOrderNo)
    }
    internal fun decode(o: JsonObject): AgendaItem {
        fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull
        fun ms(k: String) = s(k)?.let { Instant.parse(it).toEpochMilli() }
        val status = AgendaStatus.valueOf(requireNotNull(s("status")))
        return AgendaItem(id = requireNotNull(s("clientId")), threadId = requireNotNull(s("threadId")),
            title = requireNotNull(s("title")), atMs = ms("startAt"), endMs = ms("endAt"), place = s("place"), note = s("note"),
            createdAtMs = requireNotNull(ms("createdAt")), done = status == AgendaStatus.DONE,
            businessKind = AgendaBusinessKind.valueOf(requireNotNull(s("kind"))), status = status, expiresAtMs = ms("expiresAt"),
            merchant = s("merchant"), spec = s("spec"), quantity = o["quantity"]?.jsonPrimitive?.intOrNull,
            amountCents = o["amountCents"]?.jsonPrimitive?.intOrNull, amountEstimated = o["amountEstimated"]?.jsonPrimitive?.booleanOrNull ?: false,
            queueNo = s("queueNo"), etaAtMs = ms("etaAt"), payUrl = s("payUrl"), sourceApp = s("sourceApp"), sourceOrderNo = s("sourceOrderNo"),
            serverId = requireNotNull(s("id")), serverVersion = o.getValue("version").jsonPrimitive.int,
            syncState = AgendaSyncState.SYNCED, explicitClientId = true, deleted = o["deleted"]?.jsonPrimitive?.booleanOrNull ?: (s("deletedAt") != null))
    }
}
