package ai.xianhuang.agent.cap.phone.shell

import java.util.concurrent.TimeUnit

/** The production lifecycle, shared with deterministic fake Process tests. Close can still block in a real pipe. */
internal fun collectCommandOutput(
    process: Process,
    limit: Int,
    timeoutSeconds: Long,
    joinMillis: Long,
    beforeJoin: () -> Unit = {},
): Pair<Int, String> {
    val buffer = CommandOutputBuffer(limit)
    val reader = Thread { buffer.read(process.inputStream) }.apply { isDaemon = true; start() }
    try {
        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        beforeJoin()
        reader.join(joinMillis)
        return (if (finished) process.exitValue() else -1) to buffer.snapshot(finished, reader.isAlive)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw e
    } finally {
        runCatching { process.destroyForcibly() }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
        runCatching { process.outputStream.close() }
        if (reader.isAlive) reader.interrupt()
    }
}
