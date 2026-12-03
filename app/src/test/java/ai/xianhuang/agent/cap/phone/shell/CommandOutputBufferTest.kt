package ai.xianhuang.agent.cap.phone.shell

import ai.xianhuang.agent.core.uistate.LocationTruth
import ai.xianhuang.agent.core.uistate.SystemCommandResult
import ai.xianhuang.agent.core.uistate.ThirdPartyLocation
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CommandOutputBufferTest {
    private val permission = """
        Package [com.sankuai.meituan] (abc):
          User 128: installed=true
            runtime permissions:
              android.permission.ACCESS_FINE_LOCATION: granted=true, flags=[]
              android.permission.ACCESS_COARSE_LOCATION: granted=true, flags=[]
    """.trimIndent()

    @Test fun partialPermissionThenReadFailureIsNeverCompleteEvidence() = runBlocking {
        val buffer = CommandOutputBuffer(8192)
        var reads = 0
        var closes = 0
        val payload = permission.toByteArray()
        buffer.read(object : InputStream() {
            override fun read(): Int = error("bulk read required")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (++reads > 1) throw IOException("partial read failed")
                check(payload.size <= length)
                payload.copyInto(bytes, offset)
                return payload.size
            }
            override fun close() { closes++ }
        })
        assertEquals(2, reads)
        assertEquals(1, closes)
        val output = buffer.snapshot(processFinished = true, readerAlive = false)
        assertTrue(output.contains(permission))
        assertTrue(output.endsWith("[output truncated]"))
        val state = ThirdPartyLocation.probe("com.sankuai.meituan", 128) { command ->
            SystemCommandResult(0, when {
                command.startsWith("cmd package list") -> "package:com.sankuai.meituan"
                command.startsWith("dumpsys package") -> output
                else -> "unsupported"
            })
        }
        assertEquals(LocationTruth.Unknown, state.fine)
        assertEquals(LocationTruth.Unknown, state.coarse)
    }

    @Test fun eofFollowedByCloseFailureAlsoMarksIncomplete() {
        val buffer = CommandOutputBuffer(8192)
        buffer.read(object : ByteArrayInputStream(permission.toByteArray()) {
            override fun close() { throw IOException("close failed") }
        })
        assertTrue(buffer.snapshot(true, false).endsWith("[output truncated]"))
    }

    @Test fun onlyFinishedReaderWithCleanEofAndBelowLimitIsComplete() {
        val buffer = CommandOutputBuffer(8192)
        assertTrue(buffer.snapshot(true, false).endsWith("[output truncated]"))
        buffer.read(ByteArrayInputStream(permission.toByteArray()))
        assertEquals(permission, buffer.snapshot(true, false))
        assertTrue(buffer.snapshot(false, false).endsWith("[output truncated]"))
        assertTrue(buffer.snapshot(true, true).endsWith("[output truncated]"))
        val capped = CommandOutputBuffer(1)
        capped.read(ByteArrayInputStream(byteArrayOf(65)))
        assertTrue(capped.snapshot(true, false).endsWith("[output truncated]"))
    }
}
