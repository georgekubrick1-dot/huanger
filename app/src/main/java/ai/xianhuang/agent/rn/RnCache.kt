package ai.xianhuang.agent.rn

import ai.xianhuang.agent.core.account.AccountVault
import android.content.Context
import java.io.File

/**
 * RN 业务页的本机列表缓存(桥上的 `readCache` / `writeCache`):「先显示上次的、后台取新的」在 App 重开后也有上次的可显示。
 *
 * - 按登录账号分目录(`cache/rn-cache/<账号哈希>/<key>.json`,哈希同 [AccountVault.hash],路径里不露账号 id);
 *   没登录时不读不写。JS 只能给 key,碰不到别的文件。
 * - key 只收小写字母、数字、`-`(≤40),内容 ≤ [MAX_BYTES],超了不写;先写 `.tmp` 再改名,不会读到半截。
 * - 只是缓存:系统清缓存、读不出、格式不对都当没有;退出登录时整个目录删掉(`HuangerApp.onAccountSignedOut`),
 *   封存/清理时也在 `AccountData.CLEARED` 里。
 */
object RnCache {
    const val DIR = "rn-cache"
    const val MAX_BYTES = 256 * 1024
    private val keyPattern = Regex("^[a-z0-9-]{1,40}$")

    fun root(context: Context): File = File(context.cacheDir, DIR)

    /** 这个账号、这个 key 的文件;key 不合规或没登录为 null。 */
    fun file(root: File, accountId: String?, key: String): File? {
        if (accountId.isNullOrEmpty() || !keyPattern.matches(key)) return null
        return File(File(root, AccountVault.hash(accountId)), "$key.json")
    }

    fun read(root: File, accountId: String?, key: String): String? {
        val f = file(root, accountId, key) ?: return null
        return runCatching { f.takeIf { it.isFile && it.length() <= MAX_BYTES }?.readText() }.getOrNull()
    }

    /** 写成功为 true;key 不合规、没登录、太大都不写。 */
    fun write(root: File, accountId: String?, key: String, json: String): Boolean {
        val f = file(root, accountId, key) ?: return false
        val bytes = json.toByteArray()
        if (bytes.size > MAX_BYTES) return false
        return runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) { f.delete(); check(tmp.renameTo(f)) }
            true
        }.getOrDefault(false)
    }

    /** 删掉全部缓存(退出登录)。 */
    fun clearAll(root: File) {
        runCatching { root.deleteRecursively() }
    }
}
