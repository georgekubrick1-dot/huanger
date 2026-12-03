package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.core.routebook.ShareRejectCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 路线在本机没分享成时,把原因码上报给后端统计(POST /routebook/client-rejections,后端 ADR 0037),
 * 好查「开了以后自动分享却没提交」这类问题。只报原因码([ShareRejectCode.wire])、路线主 App 的包名和来源,
 * 不带原话、路线内容和个人信息。
 *
 * - 只在 [allowed](已登录且已授权 route-v1)时报;
 * - 每一轮([runId])最多报一次,不管自动、手动、成功失败都不重报;
 * - 失败静默、不重试;后端还没部署这个接口(404)时本进程里不再报。
 */
class RejectionReporter(
    private val scope: CoroutineScope,
    private val backend: RoutebookBackend,
    private val allowed: () -> Boolean,
) {
    enum class Source(val wire: String) { Auto("auto"), Manual("manual") }

    private val sent = LinkedHashSet<String>()
    @Volatile private var unsupported = false

    /** 报一次;同一轮已报过、没授权或后端不支持时什么都不做。返回这次是否发出了请求。 */
    fun report(runId: String, code: ShareRejectCode, pkg: String?, source: Source): Boolean {
        if (unsupported || !runCatching(allowed).getOrDefault(false)) return false
        synchronized(sent) {
            if (!sent.add(runId)) return false
            if (sent.size > MAX_REMEMBERED) sent.remove(sent.first())
        }
        scope.launch {
            try {
                backend.reportRejection(code.wire, pkg, source.wire)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HuangerError) {
                if (e.status == 404) unsupported = true
            } catch (e: Exception) {
                // 统计而已:网络错误等静默丢弃,不重试
            }
        }
        return true
    }

    companion object {
        /** 记住最近这么多轮报过(够覆盖一次运行里的重复打开);更早的忘掉。 */
        const val MAX_REMEMBERED = 200
    }
}
