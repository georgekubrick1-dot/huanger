package ai.xianhuang.agent.core.cap.sandbox

import ai.xianhuang.agent.core.workspace.SandboxError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Legacy implementations must not silently fall back to an unrestricted runner. */
class SandboxOfflineDefaultTest {
    private class LegacyPort(private val delegate: FakeSandbox = FakeSandbox()) : SandboxPort by delegate {
        var unrestrictedCalls = 0
        override suspend fun run(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
            onProgress: (String) -> Unit): CommandResult {
            unrestrictedCalls++
            error("unrestricted run reached")
        }
        override suspend fun runWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
            onProgress: (String) -> Unit, phone: PhoneCommandHandler?): CommandResult {
            unrestrictedCalls++
            error("unrestricted phone runner reached")
        }
        override suspend fun openProcess(workspace: String, argv: List<String>, cwd: String?): SandboxProcess {
            unrestrictedCalls++
            error("unrestricted stdio reached")
        }
        // Explicitly select interface defaults rather than the delegated fake's offline implementation.
        override suspend fun runOfflineWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
            onProgress: (String) -> Unit, phone: PhoneCommandHandler?): CommandResult =
            super<SandboxPort>.runOfflineWithPhone(workspace, argv, cwd, timeoutMs, onProgress, phone)
        override suspend fun openOfflineProcess(workspace: String, argv: List<String>, cwd: String?): SandboxProcess =
            super<SandboxPort>.openOfflineProcess(workspace, argv, cwd)
    }

    @Test fun absentOfflineContractNeverInvokesLegacyRunners() = runBlocking {
        val port = LegacyPort()
        val command = runCatching { port.runOfflineWithPhone("task", listOf("true"), null, 1_000, {}, null) }.exceptionOrNull()
        val stdio = runCatching { port.openOfflineProcess("task", listOf("true"), null) }.exceptionOrNull()
        assertEquals("sandbox_offline_contract_unavailable", (command as SandboxError).code)
        assertEquals("sandbox_offline_contract_unavailable", (stdio as SandboxError).code)
        assertEquals(0, port.unrestrictedCalls)
    }
}
