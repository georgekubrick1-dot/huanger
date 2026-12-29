package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.DeveloperArchiveUncompressedTooLarge
import ai.xianhuang.agent.account.DeveloperZipTooLarge
import ai.xianhuang.agent.account.RecordCloud
import ai.xianhuang.agent.account.ReportRecordProblem
import ai.xianhuang.agent.account.ReportRequestException
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.record.ConversationArchive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DeveloperReportErrorTest {
    @get:Rule val chinese = ChineseTexts()

    @Test fun finiteRecordProblemsExplainTheCauseWithoutLeakingDiagnostics() {
        val expected = mapOf(ReportRecordProblem.Consent to "授权", ReportRecordProblem.Conversation to "账号",
            ReportRecordProblem.Archive to "校验", ReportRecordProblem.TooLarge to "过大", ReportRecordProblem.Quota to "空间")
        for ((problem, word) in expected) {
            val text = developerReportError(ReportRequestException("upload_developer", 400, "invalid_record", "req-test", problem))
            assertTrue(problem.name, word in text)
            for (technical in listOf("upload_developer", "400", "invalid_record", "req-test")) assertFalse(text, technical in text)
        }
    }

    @Test fun distinguishesCompressedUploadLimitFromUncompressed512MiBArchiveLimit() {
        // 0.7.3.10:分块上传的上限是 200 MiB;提示里的数字跟着这次实际走的通道(异常自己带的上限)
        val zipTooLarge = developerReportError(DeveloperZipTooLarge(RecordCloud.DEVELOPER_ZIP_MAX_BYTES + 1))
        assertTrue(zipTooLarge, "200 MiB" in zipTooLarge && "压缩" in zipTooLarge)
        // 后端没有分块接口、退回整包上传:40 MiB
        val legacy = developerReportError(DeveloperZipTooLarge(50L * 1024 * 1024, RecordCloud.LEGACY_DEVELOPER_ZIP_MAX_BYTES))
        assertTrue(legacy, "40 MiB" in legacy && "200 MiB" !in legacy)
        // 服务端报的单条上限更小(例如还是 64 MiB)
        val server = developerReportError(DeveloperZipTooLarge(70L * 1024 * 1024, RecordCloud.developerZipMax(64L * 1024 * 1024)))
        assertTrue(server, "64 MiB" in server)
        assertEquals(200L * 1024 * 1024, RecordCloud.developerZipMax(null))
        assertEquals(200L * 1024 * 1024, RecordCloud.developerZipMax(512L * 1024 * 1024))
        val uncompressedTooLarge = developerReportError(DeveloperArchiveUncompressedTooLarge(ConversationArchive.LIMIT_NOTE))
        assertTrue(uncompressedTooLarge, "512 MiB" in uncompressedTooLarge && "解压上限" in uncompressedTooLarge)
        assertNotEquals(zipTooLarge, uncompressedTooLarge)
    }

    @Test fun transportFailuresOfferRetryAndUnknownExceptionsDoNotExposeRawText() {
        assertTrue("重试" in developerReportError(ReportRequestException("upload_developer", null, "network", null)))
        assertTrue("稍后" in developerReportError(ReportRequestException("submit_report", 429, "rate_limited", null)))
        assertTrue("服务" in developerReportError(ReportRequestException("submit_report", 503, "unavailable", null)))
        assertTrue("导出" in developerReportError(ReportRequestException("upload_developer", 413, null, null)))
        assertTrue("登录" in developerReportError(ReportRequestException("submit_report", 401, null, null)))
        val unknown = developerReportError(IllegalStateException("private diagnostic body"))
        assertFalse("private diagnostic body" in unknown)
        assertTrue("重试" in unknown)
    }
}
