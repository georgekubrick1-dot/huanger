package ai.xianhuang.agent.record

import android.content.Context
import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.core.trace.RunTrace
import ai.xianhuang.agent.core.trace.TraceStore
import java.io.File

/**
 * 详细 Trace:默认在本机记录,受存储上限约束(默认 100 MiB,在专业设置调),不依赖云端同步开关。
 * 开始运行前取的票,停录再开启后不能再用。
 */
class DetailedTraces(context: Context) {
    companion object { val supportedBuild = true }

    private val prefs = context.getSharedPreferences("trace_settings", Context.MODE_PRIVATE)
    val limitMiB: Int get() = prefs.getInt("limit_mib", TraceStore.DEFAULT_LIMIT_MIB)
    val directory = File(context.noBackupFilesDir, "harness-traces")
    val store = TraceStore(directory, storageLimitBytes = limitMiB * TraceStore.MIB)

    @Synchronized fun setLimitMiB(limit: Int) {
        require(limit > 0)
        store.setStorageLimit(limit * TraceStore.MIB)
        prefs.edit().putInt("limit_mib", limit).apply()
    }

    private var generation = 0L
    val enabled: Boolean get() = supportedBuild && prefs.getBoolean("local_trace_enabled", true)

    @Synchronized fun setEnabled(on: Boolean) {
        if (!supportedBuild || on == enabled) return
        generation++
        prefs.edit().putBoolean("local_trace_enabled", on).apply()
        if (!on) store.stopAll()
    }

    @Synchronized fun ticket(): Long? = generation.takeIf { enabled }

    @Synchronized fun start(ticket: Long?, runId: String): RunTrace? =
        if (ticket == generation && enabled) store.start(runId) else null
}
