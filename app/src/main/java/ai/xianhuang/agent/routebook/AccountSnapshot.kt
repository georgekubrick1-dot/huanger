package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.rn.RnCache
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 一页数据「上次取到的样子」:进页面先摆上它,后台再取新的,不再先闪一下占位(「开路人」→「开路人 Lv.4」)、
 * 不再先出「加载中」再整块撑开把下面挤走。
 *
 * - 两层:进程内存([peek],同步,首帧就能用)+ 本机文件(App 重开后也有,存在 [RnCache] 的按账号目录里,
 *   退出登录整目录删掉,和 RN 页的列表缓存同一处、同一套规则)。
 * - 只认当前登录的账号:换号、退出后读不到旧的;写的时候账号变了不写。
 * - 只是缓存:读不出、格式不对、太大都当没有。
 */
class AccountSnapshot<T>(
    private val root: () -> File?,
    private val account: () -> String?,
    private val key: String,
    private val serializer: KSerializer<T>,
) {
    @Volatile private var mem: Pair<String, T>? = null

    /** 内存里这个账号的(不读文件,主线程可用)。 */
    fun peek(): T? {
        val a = account() ?: return null
        return mem?.takeIf { it.first == a }?.second
    }

    /** 内存没有再读文件;在 IO 线程调。 */
    fun read(): T? {
        peek()?.let { return it }
        val a = account() ?: return null
        val r = root() ?: return null
        val text = RnCache.read(r, a, key) ?: return null
        val v = runCatching { JSON.decodeFromString(serializer, text) }.getOrNull() ?: return null
        if (account() == a) mem = a to v
        return v
    }

    /** 记下新取到的;[owner] 是发请求时的账号,和现在的不一样就不记(取的过程中换了号)。在 IO 线程调。 */
    fun write(value: T, owner: String? = account()) {
        val a = account() ?: return
        if (owner != a) return
        mem = a to value
        val r = root() ?: return
        runCatching { RnCache.write(r, a, key, JSON.encodeToString(serializer, value)) }
    }

    fun clearMemory() { mem = null }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    }
}
