package ai.xianhuang.agent.account

import ai.xianhuang.agent.record.RecordSource

/**
 * 一个对话的 v2 增量同步,不碰安卓,单测直接用假 [RecordV2Api]。
 *
 * 1. 按 (路径, 大小, 修改时间) 缓存算出清单;与上次成功提交的清单一样就结束,不发请求;
 * 2. `POST /blobs/missing` 问缺哪些块(每次最多 1000 个),逐块 `PUT /blobs/:sha256`;
 * 3. `PUT /backups/:id/manifest` 带 baseRevision 提交:409 时 `GET manifest` 重新对比再提交,400 missing_blobs 补传再提交。
 * 失败后再来一次只会补缺的块(服务端已有的在第 2 步就被跳过)。
 */
internal class RecordV2Sync(
    private val api: RecordV2Api,
    private val clock: () -> Long = System::currentTimeMillis,
    private val beforeBlob: () -> Unit = {},
) {
    sealed interface Result {
        /** 和上次提交的一样,一个请求都没发。 */
        data object Unchanged : Result
        /**
         * 提交成功(或服务端已经是这份):[uploadedBytes] 是这次实际上传的块字节数;
         * [evicted] 是云端空间满了、为放下这次上传替换掉的最早的云端备份条数。
         */
        data class Committed(val revision: Long, val uploadedBytes: Long, val files: List<RecordFile>, val evicted: Int = 0) : Result
    }

    /**
     * [sources] 按清单路径([RecordFile.path])找到要上传的内容。
     * [last] 是本机记下的上次成功提交;[force] 为真时不信本机记录,先看服务端现在的清单。
     * [onUpload] 每传完一块报一次(已传字节, 要传总字节)。
     */
    fun sync(
        id: String, conversation: String, sources: Map<String, RecordSource>, files: List<RecordFile>, last: SyncedState?,
        force: Boolean = false, onUpload: (Long, Long) -> Unit = { _, _ -> },
    ): Result {
        if (!force && last != null && RecordChunks.same(last.files, files)) return Result.Unchanged
        RecordChunks.problem(files)?.let { throw RecordTooLargeLocal(it) }
        var base: Long? = last?.revision?.takeIf { last.format == 2 }
        if (force) {
            val remote = api.getManifest(id)
            if (remote != null && RecordChunks.same(remote.files, files)) return Result.Committed(remote.revision, 0, files)
            base = remote?.revision
        }
        val bySource = HashMap<String, Pair<RecordSource, Int>>()
        for (f in files) {
            val source = sources[f.path] ?: continue
            f.chunks.forEachIndexed { i, h -> bySource.putIfAbsent(h, source to i) }
        }
        val sizes = HashMap<String, Long>()
        for (f in files) f.chunks.forEachIndexed { i, h ->
            sizes[h] = minOf(RecordChunks.CHUNK_BYTES.toLong(), f.size - i.toLong() * RecordChunks.CHUNK_BYTES)
        }
        var uploaded = 0L
        var evicted = 0
        fun putOne(h: String) {
            val (source, index) = bySource[h] ?: throw RecordChangedDuringSync(h)
            val data = RecordChunks.readChunk(source, index, h)
            beforeBlob()
            evicted += api.putBlob(h, data, conversation)
        }
        fun upload(hashes: Collection<String>) {
            val todo = hashes.distinct()
            val total = todo.sumOf { sizes[it] ?: 0L }
            var sent = 0L
            val lock = Any()
            fun done(n: Long) = synchronized(lock) { sent += n; uploaded += n; onUpload(sent, total) }
            // 0.6.16.1:一个对话上千个小块(中位 0.5 KB),一块一个请求只有一两百 KB/s;小块打包、几包并行上传
            val small = todo.filter { (sizes[it] ?: 0L) < BlobPack.SMALL_BYTES }
            var rest = todo
            if (small.size > 1 && packUsable(clock())) {
                try {
                    val packs = BlobPack.batches(small, { sizes[it] ?: 0L })
                    val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(PACK_PARALLEL, packs.size))
                    try {
                        val futures = packs.map { batch ->
                            pool.submit<Unit> {
                                val items = batch.map { h ->
                                    val (source, index) = bySource[h] ?: throw RecordChangedDuringSync(h)
                                    h to RecordChunks.readChunk(source, index, h)
                                }
                                synchronized(lock) { beforeBlob() }
                                val n = api.putPack(items, conversation)
                                synchronized(lock) { evicted += n }
                                done(items.sumOf { it.second.size.toLong() })
                            }
                        }
                        // 按提交顺序取结果:任一包失败就取消其余的,抛出它自己的异常(退避、429 等照旧处理)
                        try { for (f in futures) f.get() }
                        catch (e: java.util.concurrent.ExecutionException) { futures.forEach { it.cancel(true) }; throw e.cause ?: e }
                    } finally { pool.shutdownNow() }
                    rest = todo - small.toSet()
                } catch (_: BlobPackUnavailable) {
                    packOff(clock())
                    // 后端没有打包接口:已经传上去的(如果有)下面再问一次也只是幂等成功
                }
            }
            for (h in rest) {
                putOne(h)
                done(sizes[h] ?: 0L)
            }
        }
        val all = files.flatMap { it.chunks }.distinct()
        val missing = all.chunked(OkHttpRecordV2Api.MAX_HASHES).flatMap { api.missing(it) }
        upload(missing)
        repeat(MAX_COMMITS) {
            try {
                return Result.Committed(api.putManifest(id, conversation, base, files), uploaded, files, evicted)
            } catch (e: RevisionConflict) {
                val remote = api.getManifest(id)
                if (remote != null && RecordChunks.same(remote.files, files)) return Result.Committed(remote.revision, uploaded, files, evicted)
                base = remote?.revision ?: e.revision
            } catch (e: MissingBlobs) {
                if (e.missing.isEmpty()) throw e
                upload(e.missing)
            }
        }
        error("清单提交多次冲突，稍后重试")
    }

    companion object {
        /** 冲突或补块后最多再提交几次;仍不成功按失败退避。 */
        const val MAX_COMMITS = 4
        /** 同时在传的包数:手机上行一般几 Mbit/s,3 路足够把往返和服务端写 OSS 的等待填满。 */
        const val PACK_PARALLEL = 3
        /** 后端回 404(没上打包接口或开关关着)后这么久内不再试,直接逐块。 */
        const val PACK_OFF_MS = 3_600_000L
        @Volatile private var packOffUntil = 0L
        fun packUsable(now: Long) = now >= packOffUntil
        fun packOff(now: Long) { packOffUntil = now + PACK_OFF_MS }
        /** 单测用。 */
        fun resetPackRoute() { packOffUntil = 0L }
    }
}

/** 清单超过契约上限(文件数、总大小、路径):内容不变就不再传,状态里提示改用导出。 */
internal open class RecordTooLargeLocal(reason: String) : IllegalStateException(reason)

/** 对话解压后总大小超过 512 MiB(或条目数超过 10,000)归档上限。 */
internal class DeveloperArchiveUncompressedTooLarge(reason: String) : RecordTooLargeLocal(reason)

/**
 * 单次开发者上报打包后的压缩文件超过这次能传的上限 [maxZipBytes]:分块上传是 200 MiB(或服务端报的更小的单条上限),
 * 后端没有分块接口、退回整包上传时是 40 MiB([RecordCloud.LEGACY_DEVELOPER_ZIP_MAX_BYTES])。界面按 [maxZipBytes] 写提示。
 */
internal class DeveloperZipTooLarge(
    val zipBytes: Long,
    val maxZipBytes: Long = RecordCloud.DEVELOPER_ZIP_MAX_BYTES,
) : RecordTooLargeLocal("此对话压缩包超过单次 ${maxZipBytes / (1024L * 1024)} MiB 上传上限")
