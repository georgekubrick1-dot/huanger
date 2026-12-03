package ai.xianhuang.agent.routebook

import android.content.Context
import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * 共享路书在 App 里的接线:按包名取路书([source],带本地缓存)和任务结束后回报用过的那本办没办成([report])。
 * 网络调用由外面注入(RoutebookClient 的 download / report;接口 GET routebook?packages=a,b、
 * POST routebook/:bookId/paths/:pathId/result {ok,steps}(老路书没有路径时 POST routebook/:id/result),基址由网络层自己定),这里不拼地址、不碰账号。
 * [fetch] 为 null(还没接网络)时不取路书,不参考。
 * 用不用由调用方按登录态和「参考晃友的路书」开关决定(见 TaskRun);只发包名、编号、结局和步数,不发用户原话。
 */
class Routebooks(
    dir: File,
    fetch: (suspend (packages: List<String>) -> JsonObject)?,
    private val upload: (suspend (bookId: String, pathId: String?, ok: Boolean, steps: Int) -> Unit)?,
    warn: (String, Throwable?) -> Unit = { _, _ -> },
) {
    val source: RoutebookSource? = fetch?.let { SharedRouteStore(File(dir, SharedRouteStore.FILE), it, warn = warn) }

    init {
        // 0.6.18 及以前分享时记下的本机任务标签(路书 v3 起不再生成,取路书也不再带标签)
        runCatching { File(dir, OLD_LABELS).delete() }
    }

    /** 回报一本路书(用的那条路径 [pathId],老路书为 null)的结局;出错忽略。 */
    suspend fun report(bookId: String, pathId: String?, ok: Boolean, steps: Int) {
        runCatching { upload?.invoke(bookId, pathId, ok, steps) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    interface Owner {
        val routebooks: Routebooks
    }

    companion object {
        private const val OLD_LABELS = "routebook/labels.json"

        /** App 给的那份;Application 没实现 [Owner] 时(测试)为 null,当没有共享路书。 */
        fun of(context: Context): Routebooks? = (context.applicationContext as? Owner)?.routebooks
    }
}
