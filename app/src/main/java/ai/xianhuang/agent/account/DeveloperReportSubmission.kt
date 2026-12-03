package ai.xianhuang.agent.account

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Explicit consent covers this one report even when private backup membership or quota is unavailable. */
internal class DeveloperReportSubmission {
    suspend fun submit(
        conversation: String,
        cloud: Boolean,
        receipt: String?,
        checkAccount: () -> Unit,
        sync: suspend (force: Boolean) -> Unit,
        upload: suspend () -> String,
        saveReceipt: (String) -> Unit,
        send: suspend (String?) -> DevReport,
    ): DevReport {
        suspend fun guard() { currentCoroutineContext().ensureActive(); checkAccount() }
        var record = receipt
        var useCloud = cloud && record == null
        suspend fun syncOrUpload(force: Boolean) {
            try { sync(force) }
            catch (_: RecordCloud.MemberRequired) { useCloud = false }
            catch (_: RecordCloud.QuotaExceeded) { useCloud = false }
            catch (_: RecordCloud.E2ePending) { useCloud = false }
            catch (e: ReportRequestException) {
                if (e.stage != "upload_backups" || e.status != 400 || e.code != "invalid_record" ||
                    e.problem != ReportRecordProblem.Quota) throw e
                useCloud = false
            }
            if (!useCloud && record == null) {
                guard(); record = upload(); guard(); saveReceipt(requireNotNull(record))
            }
        }
        guard()
        if (useCloud) syncOrUpload(false)
        if (!useCloud && record == null) {
            guard()
            record = upload()
            guard()
            saveReceipt(requireNotNull(record))
        }
        guard()
        val report = try { send(record) }
        catch (e: ReportRequestException) {
            if (!useCloud || e.status != 409 || e.code != "not_synced") throw e
            guard()
            syncOrUpload(true)
            guard(); send(record)
        }
        guard()
        check(report.conversation == conversation && !report.reportId.isNullOrBlank()) { "Invalid report confirmation" }
        return report
    }
}
