package ai.xianhuang.agent.cap.phone.shell

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/** EOF and successful close are required before shell output can be used as complete evidence. */
internal class CommandOutputBuffer(private val limit: Int) {
    init { require(limit > 0) }
    private val bytes = ByteArrayOutputStream()
    private val reachedEof = AtomicBoolean(false)
    private val readFailed = AtomicBoolean(false)

    fun read(input: InputStream) {
        try {
            input.use {
                val buffer = ByteArray(4096)
                while (true) {
                    val count = it.read(buffer)
                    if (count < 0) { reachedEof.set(true); break }
                    synchronized(bytes) {
                        if (bytes.size() < limit) bytes.write(buffer, 0, minOf(count, limit - bytes.size()))
                    }
                }
            }
        } catch (_: Exception) {
            readFailed.set(true)
        }
    }

    fun snapshot(processFinished: Boolean, readerAlive: Boolean): String = synchronized(bytes) {
        bytes.toString(Charsets.UTF_8.name()) + if (!processFinished || readerAlive ||
            !reachedEof.get() || readFailed.get() || bytes.size() >= limit) "\n[output truncated]" else ""
    }
}
