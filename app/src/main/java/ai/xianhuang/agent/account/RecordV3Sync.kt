package ai.xianhuang.agent.account

import ai.xianhuang.agent.record.RecordSource

/**
 * 一个对话的 schema 3 加密增量同步(契约第 5 节),流程同 [RecordV2Sync]:问缺哪些块 → 只传缺的(密文块)→ 提交加密清单。
 * 不碰安卓,单测用假 [RecordV2Api]。块 id 由内容和 K 决定,所以「上次提交的块 id 集合没变」就是内容没变。
 */
internal class RecordV3Sync(
    private val api: RecordV2Api,
    private val keys: E2eCodec.Keys,
    private val account: String,
    private val clock: () -> Long = System::currentTimeMillis,
    /** 这次能传的总大小:自己的上限与服务端报的上限取小的([RecordChunks.effectiveMaxTotal])。 */
    private val maxTotal: Long = RecordChunks.MAX_TOTAL,
    private val beforeBlob: () -> Unit = {},
) {
    /**
     * [sources] 按内层清单路径找内容;[last] 本机上次成功提交(format 3);[pinned] 置顶对话。
     * 返回与 [RecordV2Sync.Result] 相同的结果,[RecordV2Sync.Result.Committed.files] 是去掉块钥的 (路径, 大小, 块 id)。
     */
    fun sync(
        id: String, manifest: E2eManifest, sources: Map<String, RecordSource>, last: SyncedState?, pinned: Boolean,
        force: Boolean = false, onUpload: (Long, Long) -> Unit = { _, _ -> },
    ): RecordV2Sync.Result {
        val plain = manifest.plainFiles()
        if (!force && last != null && last.format == 3 && RecordChunks.same(last.files, plain)) return RecordV2Sync.Result.Unchanged
        RecordE2e.problem(manifest, maxTotal)?.let { throw RecordTooLargeLocal(it) }
        var base: Long? = last?.revision?.takeIf { last.format == 3 }
        if (force || base == null) {
            val remote = runCatching { api.getManifest3(id) }.getOrElse { if (it is E2eFormat) null else throw it }
            if (remote != null && force && same(id, remote, manifest)) return RecordV2Sync.Result.Committed(remote.revision, 0, plain)
            base = remote?.revision ?: (if (force) null else base)
        }
        // 块 id → (来源, 第几块, 明文长度)
        val where = HashMap<String, Triple<RecordSource, Int, Int>>()
        for (f in manifest.files) {
            val s = sources[f.path] ?: continue
            f.chunks.forEachIndexed { i, c -> where.putIfAbsent(c.id, Triple(s, i, c.n)) }
        }
        var uploaded = 0L
        var evicted = 0
        fun upload(ids: Collection<String>) {
            val todo = ids.distinct()
            val total = todo.sumOf { (where[it]?.third ?: 0) + 17L }
            var sent = 0L
            val small = todo.filter { ((where[it]?.third ?: 0) + 17L) < BlobPack.SMALL_BYTES }
            var rest = todo
            if (small.size > 1 && RecordV2Sync.packUsable(clock())) {
                try {
                    for (batch in BlobPack.batches(small, { (where[it]?.third ?: 0) + 17L })) {
                        val items = batch.map { h -> h to blockOf(h, where) }
                        beforeBlob()
                        evicted += api.putPack(items, manifest.conversation)
                        val n = items.sumOf { it.second.size.toLong() }
                        sent += n; uploaded += n; onUpload(sent, total)
                    }
                    rest = todo - small.toSet()
                } catch (_: BlobPackUnavailable) { RecordV2Sync.packOff(clock()) }
            }
            for (h in rest) {
                val data = blockOf(h, where)
                beforeBlob()
                evicted += api.putBlob(h, data, manifest.conversation)
                sent += data.size; uploaded += data.size; onUpload(sent, total)
            }
        }
        val blobs = manifest.blobIds()
        val missing = blobs.chunked(OkHttpRecordV2Api.MAX_HASHES).flatMap { api.missing(it) }
        upload(missing)
        repeat(RecordV2Sync.MAX_COMMITS) {
            val writtenAt = clock()
            val enc = E2eCodec.sealObject(keys, RecordE2e.encodeInner(manifest), E2eCodec.manifestAad(account, id, keys.kid, writtenAt))
            try {
                val rev = api.putManifest3(id, RecordE2e.requestBody(manifest.conversation, base, writtenAt, pinned, blobs, enc))
                return RecordV2Sync.Result.Committed(rev, uploaded, plain, evicted)
            } catch (e: RevisionConflict) {
                val remote = runCatching { api.getManifest3(id) }.getOrElse { if (it is E2eFormat) null else throw it }
                if (remote != null && same(id, remote, manifest)) return RecordV2Sync.Result.Committed(remote.revision, uploaded, plain, evicted)
                base = remote?.revision ?: e.revision
            } catch (e: MissingBlobs) {
                if (e.missing.isEmpty()) throw e
                upload(e.missing)
            }
        }
        error("清单提交多次冲突，稍后重试")
    }

    /** 服务端那份解开后与这份内容一样(块 id 与路径都一样)。解不开当作不一样。 */
    private fun same(id: String, remote: RemoteE2eManifest, mine: E2eManifest): Boolean = runCatching {
        val text = E2eCodec.openObject(keys, remote.enc, E2eCodec.manifestAad(account, id, keys.kid, remote.writtenAt))
        RecordChunks.same(RecordE2e.parseInner(String(text, Charsets.UTF_8), mine.conversation).plainFiles(), mine.plainFiles())
    }.getOrDefault(false)

    private fun blockOf(h: String, where: Map<String, Triple<RecordSource, Int, Int>>): ByteArray {
        val (s, i, _) = where[h] ?: throw RecordChangedDuringSync(h)
        return RecordE2e.block(keys, account, s, i, h)
    }

    companion object {
        /** 下载并解开一份 schema 3 清单的内层。 */
        fun openManifest(keys: E2eCodec.Keys, account: String, id: String, remote: RemoteE2eManifest): E2eManifest {
            val text = E2eCodec.openObject(keys, remote.enc, E2eCodec.manifestAad(account, id, keys.kid, remote.writtenAt))
            return RecordE2e.parseInner(String(text, Charsets.UTF_8), remote.conversation)
        }

        /** 下载一个文件到内存:逐块 GET、核 id、解、核块钥;任何一步不对抛异常(调用方按下载失败退避)。只给小文件用。 */
        fun download(api: RecordV2Api, keys: E2eCodec.Keys, account: String, f: E2eFile, cache: MutableMap<String, ByteArray>): ByteArray {
            val out = java.io.ByteArrayOutputStream(f.size.toInt().coerceAtLeast(0))
            downloadTo(api, keys, account, f, cache, out)
            return out.toByteArray()
        }

        /**
         * 下载一个文件,解一块往 [out] 写一块(大文件直接落盘,内存里同一时刻只有一块);核对同 [download]。
         * [cache] 放不放得下由它自己定(见 [BlobCache]),放不下的块用完就丢。
         */
        fun downloadTo(api: RecordV2Api, keys: E2eCodec.Keys, account: String, f: E2eFile, cache: MutableMap<String, ByteArray>, out: java.io.OutputStream) {
            var written = 0L
            for (c in f.chunks) {
                val plain = cache.getOrPut(c.id) { E2eCodec.openChunk(keys, account, c.id, E2eCodec.unb64(c.k), api.getBlob(c.id)) }
                if (plain.size != c.n) throw E2eFormat("chunk length")
                out.write(plain)
                written += plain.size
            }
            check(written == f.size) { "文件大小与清单不符" }
        }
    }
}
