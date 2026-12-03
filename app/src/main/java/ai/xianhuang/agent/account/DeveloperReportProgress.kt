package ai.xianhuang.agent.account

/** Upload bytes describe the current request, not server acceptance of the report. */
data class DeveloperReportProgress(
    val stage: Stage,
    val sentBytes: Long = 0,
    val totalBytes: Long = 0,
) {
    enum class Stage { Preparing, Waiting, Uploading, Confirming }
}
