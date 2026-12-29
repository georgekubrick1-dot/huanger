package ai.xianhuang.agent.account

/**
 * 什么时候同步哪个对话(替换原来每 5 秒轮询;见 docs/dev/record-backup.md「同步时机」)。纯逻辑,时钟可注入。
 *
 * - 对话有变化([touched]):记成待同步,最后一次变化后 [QUIET_MS] 内没有新变化才到期;执行中一直有新步骤就一直不到期;
 * - 对话停止([stopped],任务完成、失败、取消、中断):立即到期;
 * - 没有待同步的对话时 [nextAt] 为 null,调用方什么请求都不发;
 * - 待同步集合经 [persist] 落盘(App 重启后由 [restore] 读回,回前台补同步);
 * - 失败([failed])按 10 秒起翻倍、最长 30 分钟退避;429 给了 Retry-After 就按它;
 * - 同步途中又有变化:[succeeded] 只清掉同步开始前的那次变化,新的照样等。
 */
internal class RecordSyncSchedule(
    private val now: () -> Long,
    private val persist: (Set<String>) -> Unit = {},
) {
    private class Entry(var changedAt: Long, var stopped: Boolean, var generation: Long)
    private val pending = LinkedHashMap<String, Entry>()
    private val retryAt = HashMap<String, Long>()
    private val failures = HashMap<String, Int>()
    private var generation = 0L

    /** App 重启、换回这个账号、刚开启同步:这些对话算作已停止,立即到期(仍一次一个)。 */
    @Synchronized fun restore(ids: Collection<String>) {
        for (id in ids) pending.getOrPut(id) { Entry(now(), true, ++generation) }.stopped = true
        save()
    }

    /** 对话开始一次新任务:之前的「已停止」作废,重新按执行中的规则等。 */
    @Synchronized fun started(id: String) {
        val e = pending.getOrPut(id) { Entry(0, false, 0) }
        e.changedAt = now(); e.stopped = false; e.generation = ++generation
        save()
    }

    /** 立即同步:把 [id] 当作已停止,马上到期(不管退避)。 */
    @Synchronized fun syncNow(id: String) {
        val e = pending.getOrPut(id) { Entry(now(), true, 0) }
        e.stopped = true; e.changedAt = minOf(e.changedAt, now()); e.generation = ++generation
        retryAt.remove(id)
        save()
    }

    @Synchronized fun touched(id: String) {
        val e = pending.getOrPut(id) { Entry(0, false, 0) }
        e.changedAt = now(); e.generation = ++generation
        save()
    }

    @Synchronized fun stopped(id: String) {
        val e = pending.getOrPut(id) { Entry(now(), false, 0) }
        e.stopped = true; e.generation = ++generation
        save()
    }

    /** 不再需要同步(删了、换账号、关了同步)。 */
    @Synchronized fun forget(id: String) { pending.remove(id); retryAt.remove(id); failures.remove(id); save() }
    @Synchronized fun clear() { pending.clear(); retryAt.clear(); failures.clear(); save() }

    @Synchronized fun pendingIds(): List<String> = pending.keys.toList()

    /** 某个对话的到期时刻:停止了就是现在,否则最后变化后 [QUIET_MS];退避中取二者较晚的。 */
    private fun dueAt(id: String, e: Entry): Long {
        val ready = if (e.stopped) e.changedAt.coerceAtMost(now()) else e.changedAt + QUIET_MS
        return maxOf(ready, retryAt[id] ?: 0L)
    }

    /** 此刻到期的对话(按到期先后),[running] 里的仍在执行:只有停下或静默够 30 秒才算。 */
    @Synchronized fun due(): List<String> {
        val t = now()
        return pending.entries.filter { (id, e) -> dueAt(id, e) <= t }.sortedBy { (id, e) -> dueAt(id, e) }.map { it.key }
    }

    /** 下一个到期时刻;没有待同步的对话时 null。 */
    @Synchronized fun nextAt(): Long? = pending.entries.minOfOrNull { (id, e) -> dueAt(id, e) }

    /** 开始同步 [id] 时取一个标记,成功后交回 [succeeded]:中间有新变化就不清。 */
    @Synchronized fun begin(id: String): Long = pending[id]?.generation ?: -1

    @Synchronized fun succeeded(id: String, token: Long) {
        failures.remove(id); retryAt.remove(id)
        val e = pending[id] ?: return
        if (e.generation == token) pending.remove(id)
        save()
    }

    /** 失败退避:[retryAfterMs] 是 429 的 Retry-After(有就按它,不计入翻倍)。 */
    @Synchronized fun failed(id: String, retryAfterMs: Long? = null) {
        if (retryAfterMs != null) { retryAt[id] = now() + retryAfterMs; return }
        val n = (failures[id] ?: 0) + 1
        failures[id] = n
        retryAt[id] = now() + backoffMs(n)
    }

    @Synchronized fun failures(id: String): Int = failures[id] ?: 0

    private var saved: Set<String>? = null
    /** 只在待同步的对话集合变了时落盘(执行中每一步都会 [touched],不为它写盘)。 */
    private fun save() {
        val keys = pending.keys.toSet()
        if (keys != saved) { saved = keys; persist(keys) }
    }

    companion object {
        const val QUIET_MS = 30_000L
        /** 第 [n] 次失败后等多久:10 秒起翻倍,最长 30 分钟。 */
        fun backoffMs(n: Int): Long = minOf(30L * 60_000, 10_000L shl (n - 1).coerceIn(0, 20))
    }
}
