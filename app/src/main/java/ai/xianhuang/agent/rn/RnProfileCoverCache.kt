package ai.xianhuang.agent.rn

import ai.xianhuang.agent.core.account.AccountVault
import android.graphics.BitmapFactory
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** 个人封面原图缓存:放在 RnCache 内,沿用退出登录/清理数据的删除流程。 */
object RnProfileCoverCache {
    private const val MAX_BYTES = 12L * 1024 * 1024
    private const val MAX_FILES = 4
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    /** OSS 签名会刷新,对象的 host + path 不变;不同对象仍用不同缓存文件。 */
    @Synchronized
    fun resolve(root: File, accountId: String?, url: String, stillSignedIn: () -> Boolean): String? {
        if (accountId.isNullOrEmpty() || !stillSignedIn()) return null
        val remote = url.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return null
        val identity = remote.newBuilder().query(null).fragment(null).build().toString()
        val key = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val dir = File(File(root, AccountVault.hash(accountId)), "profile-covers")
        val target = File(dir, "$key.image")
        if (target.isFile && target.length() in 1..MAX_BYTES && validImage(target)) return target.toURI().toString()
        val tmp = File(dir, "$key.tmp")
        return try {
            http.newCall(Request.Builder().url(remote).build()).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                if (body.contentLength() > MAX_BYTES || !stillSignedIn()) return null
                check(dir.mkdirs() || dir.isDirectory)
                body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            check(total <= MAX_BYTES) { "Cover exceeds cache limit" }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                if (!validImage(tmp) || !stillSignedIn()) return null
                check(tmp.renameTo(target))
                // 只保留少量历史封面;总占用至多 MAX_FILES * MAX_BYTES。
                dir.listFiles()?.filter { it.extension == "image" && it != target }
                    ?.sortedByDescending { it.lastModified() }?.drop(MAX_FILES - 1)?.forEach { it.delete() }
                target.toURI().toString()
            }
        } catch (_: Exception) {
            // 缓存不是显示的前提:下载/磁盘失败交给 RN 直接加载原地址。
            null
        } finally {
            tmp.delete()
        }
    }

    private fun validImage(file: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }
}
