package ai.xianhuang.agent.account

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 0.6.19.0 模拟器走查发现:同意开启云端同步后、建好密钥包之前,对话被按明文(schema 2)传了一次。
 * 规则(ADR 0048):开通端到端加密之前,对话和五类数据都不上传,只排队;开通后再加密上传。
 */
class RecordCloudE2eGateTest {
    @Test fun conversationsWaitUntilKeysAreReady() {
        for (s in listOf(E2eSync.State.Unknown, E2eSync.State.Unavailable, E2eSync.State.NeedsSetup)) {
            try { RecordCloud.uploadGate(s); fail("$s 不该上传") } catch (_: RecordCloud.E2ePending) {}
        }
        try { RecordCloud.uploadGate(E2eSync.State.NeedsUnlock()); fail("没解开同步钥不该上传") }
        catch (e: IllegalStateException) { assertFalse(e is RecordCloud.E2ePending) }
        RecordCloud.uploadGate(E2eSync.State.Ready("kid", migrating = false))
    }

    /** 上传路径里不再有明文写入:对话只走 schema 3(RecordV3Sync),记忆、技能只走加密包。 */
    @Test fun noPlainUploadPathRemains() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main/java").isDirectory }
        val dir = File(root, "src/main/java/ai/xianhuang/agent/account")
        val cloud = File(dir, "RecordCloud.kt").readText()
        assertFalse("对话不该再走明文 v2 同步", Regex("""RecordV2Sync\(""").containsMatchIn(cloud))
        assertFalse("对话不该再整份明文上传", Regex("""private-backup-v1", conversation = id""").containsMatchIn(cloud))
        assertTrue(Regex("""RecordV3Sync\(""").containsMatchIn(cloud))
        val sync = File(dir, "CloudSync.kt").readText()
        assertFalse("记忆、技能不该再明文上传", Regex("""put\("/sync/(memory|skills)"""").containsMatchIn(sync))
    }

    /** g1-D3:重新生成恢复码后,核对一样不再上传时,上一次「将重试：开通端到端加密后才会同步」要被清掉。 */
    @Test fun staleRetryStatusIsRecognised() {
        assertTrue(RecordCloud.staleRetry(RecordCloud.RETRY_PREFIX + RecordCloud.E2ePending().message))
        assertFalse(RecordCloud.staleRetry("最近同步：11月18日 01:00"))
        assertFalse(RecordCloud.staleRetry(RecordCloud.QUOTA_FULL_STATUS))
    }

    /** 0.7.0.2:Trace 与云端同步拆开,RecordCloud 不再控制 DetailedTraces 开关,本地默认开启记录;云端恢复时仍写入 detailedTraces.directory。 */
    @Test fun traceRecordingDecoupledFromCloudSync() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main/java").isDirectory }
        val cloud = File(root, "src/main/java/ai/xianhuang/agent/account/RecordCloud.kt").readText()
        assertFalse("RecordCloud 不该再跟随同步开关启停 DetailedTraces", "followTrace" in cloud || "detailedTraces.setEnabled" in cloud)
        val traces = File(root, "src/main/java/ai/xianhuang/agent/record/DetailedTraces.kt").readText()
        assertTrue("DetailedTraces 应默认在本机开启记录", """getBoolean("local_trace_enabled", true)""" in traces)
    }
}
