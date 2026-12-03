package ai.xianhuang.agent.i18n

import org.junit.Assert.*
import org.junit.Test

/**
 * 「上报问题」的界面文字(0.6.9):开着云端同步时入口叫「上报问题」,小字请开发者对本次对话进行分析、优化和修复;
 * 用户看到的文字里不再出现「上报给开发者」。没开同步时仍是原来的「上传给开发者」,文案不变。
 */
class DevReportStringsTest {
    private val zh = ResFileTexts.chinese.strings
    private val hant = ResFileTexts.traditional.strings
    private val en = ResFileTexts.english.strings

    @Test fun syncOnEntryIsReportAProblem() {
        assertEquals("上报问题", zh["devreport_report_title"])
        assertEquals("请开发者对本次对话进行分析、优化和修复", zh["devreport_report_sub"])
        assertEquals("上报此对话的问题？", zh["devreport_report_confirm_title"])
        assertEquals("已上报问题", zh["devreport_reported"])
        assertEquals("修好并发布后会通知你", zh["devreport_notify_hint"])
        assertEquals("上報問題", hant["devreport_report_title"])
        assertEquals("Report a problem", en["devreport_report_title"])
    }

    @Test fun noUserFacingReportToDeveloperWording() {
        val devreport = zh.filterKeys { it.startsWith("devreport_") }
        assertTrue(devreport.isNotEmpty())
        devreport.forEach { (k, v) -> assertFalse("$k 还写着上报给开发者:$v", "上报给开发者" in v) }
        hant.filterKeys { it.startsWith("devreport_") }.forEach { (k, v) -> assertFalse("$k:$v", "上報給開發者" in v) }
    }

    /** 0721:用户主动上传的开发者记录原样上报,不再去隐私;只说明密码框、支付密码、密码箱密钥本来就不记。 */
    @Test fun syncOffUploadWordingSaysRecordsGoAsRecorded() {
        assertEquals("上传给开发者", zh["devreport_upload_title"])
        assertEquals("仅本次授权此对话，用于问题分析和体验优化；模型请求、回复和操作记录原样上报，不再去隐私（密码框、支付密码和密码箱里的密钥本来就不记），不影响云端同步开关。", zh["devreport_upload_sub"])
        assertEquals("授权上传此对话给开发者？", zh["devreport_upload_confirm_title"])
        assertFalse(zh["devreport_upload_sub"]!!.contains("脱敏"))
        assertTrue(hant["devreport_upload_sub"]!!.contains("不再去隱私"))
        assertTrue(en["devreport_upload_sub"]!!.contains("without privacy masking"))
    }
}
