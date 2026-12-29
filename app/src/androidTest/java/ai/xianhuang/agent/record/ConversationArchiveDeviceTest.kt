package ai.xianhuang.agent.record

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.core.agent.Turn
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class ConversationArchiveDeviceTest {
    @Test fun exportsAndReadsConversationWithoutEnablingCloud() {
        val app = ApplicationProvider.getApplicationContext<HuangerApp>()
        val id = app.conversations.newConversation()
        val wasEnabled = app.recordCloud.enabled
        app.conversations.append(id, Turn("导出回归测试", "完成", "succeeded", runId = "export-test-run"))
        try {
            val archive = ConversationArchive(app)
            assertEquals(id, archive.conversationFor("export-test-run"))
            val output = ByteArrayOutputStream()
            archive.save(id, output, listOf(1000L to 2.5))
            val restored = RecordArchiveReader.read(output.toByteArray().inputStream())
            assertEquals(id, restored.id)
            assertTrue(restored.conversation.contains("导出回归测试"))
            assertEquals(wasEnabled, app.recordCloud.enabled)
        } finally { app.conversations.delete(id) }
    }
}
