package ai.xianhuang.agent.about

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import ai.xianhuang.agent.core.net.NetProxy
import okhttp3.OkHttpClient
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class DownloadPhase { Idle, Downloading, Paused, Ready, Failed }

data class ApkDownloadState(
    val phase: DownloadPhase = DownloadPhase.Idle,
    val bytes: Long = 0,
    val total: Long = -1,
) {
    val percent: Int? get() = if (total > 0) ((bytes.toDouble() / total) * 100).toInt().coerceIn(0, 100) else null
}

/**
 * 增量更新(0.7.1,docs/dev/apk-delta.md):清单给了能从已装 APK 拼出新包的补丁时先下补丁,下完在本机拼出新 APK
 * ([ApkDelta]),之后与整包完全一样地校验、安装。补丁下载失败、校验不过、拼不出来,都删掉补丁并立即改下整包,
 * 并记下这个新包,以后不再为它试补丁。
 *
 * 系统负责后台下载;只保存任务编号,进程重启后仍能查询、取消或安装。方法在 IO 线程调用。
 * 文件放在本应用的外部专属目录(别的 App 读写不到),同一时间只留一个;换版本、删除、装好后都清掉。
 * 设了网络代理(设置 › 网络代理)时系统下载服务不走它,改由 Huanger 自己经代理在进程里下([ProxiedApkDownload])。
 */
class ApkUpdater(private val context: Context, private val net: NetProxy = NetProxy.shared) {
    private val manager = context.getSystemService(DownloadManager::class.java)
    private val prefs = context.getSharedPreferences("apk-update", Context.MODE_PRIVATE)
    private val directory: File get() = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        ?: error("external files unavailable"), "updates")
    private val file: File? get() = prefs.getString("file", null)?.let { File(directory, it) }
    /** 这一份是 Huanger 自己经代理下的(不是系统下载服务)。 */
    private val viaApp: Boolean get() = prefs.getBoolean("viaApp", false)
    /** 正在下的是补丁(下完要拼包);拼好后为 false、[assembled] 为 true。 */
    private val viaPatch: Boolean get() = prefs.getBoolean("patch", false)
    /** 安装包是本机拼出来的(不是系统下载服务的文件)。 */
    private val assembled: Boolean get() = prefs.getBoolean("assembled", false)
    /** 回落过的新包(SHA-256)与已装 APK 摘要的缓存;cancel() 清 [prefs] 时不能把它们一起清掉。 */
    private val deltaPrefs = context.getSharedPreferences("apk-delta", Context.MODE_PRIVATE)

    /** 记下的那个下载任务现在的状态;系统里查不到这个任务算失败。 */
    private fun recorded(): ApkDownloadState {
        if (assembled) return file?.takeIf { it.isFile }?.let { ApkDownloadState(DownloadPhase.Ready, it.length(), it.length()) }
            ?: ApkDownloadState(DownloadPhase.Failed)
        if (viaApp) return file?.let(proxied::state) ?: ApkDownloadState(DownloadPhase.Failed)
        val id = prefs.getLong("id", -1)
        manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            if (cursor.moveToFirst()) {
                fun number(column: String) = cursor.getLong(cursor.getColumnIndexOrThrow(column))
                val phase = when (number(DownloadManager.COLUMN_STATUS).toInt()) {
                    DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING -> DownloadPhase.Downloading
                    DownloadManager.STATUS_PAUSED -> DownloadPhase.Paused
                    DownloadManager.STATUS_SUCCESSFUL -> if (file?.isFile == true) DownloadPhase.Ready else DownloadPhase.Failed
                    else -> DownloadPhase.Failed
                }
                return ApkDownloadState(phase, number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR), number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            }
        }
        return ApkDownloadState(DownloadPhase.Failed)
    }

    /**
     * 补丁下载的状态:下完就在这里(IO 线程)拼包,几秒;拼好后变成本机拼出的安装包。
     * 失败就回落:记下不再试、删补丁、改下整包。
     */
    fun state(release: ReleaseInfo): ApkDownloadState {
        if (prefs.getString("url", null) != release.apkUrl) return ApkDownloadState()
        val s = recorded()
        if (!viaPatch) return s
        return when (s.phase) {
            DownloadPhase.Ready -> synchronized(LOCK) { assemble(release) }
            DownloadPhase.Failed -> fallBack(release, "patch download failed")
            else -> s
        }
    }

    private fun assemble(release: ReleaseInfo): ApkDownloadState {
        if (!viaPatch) return recorded()
        val patchFile = file ?: return fallBack(release, "no patch file")
        val target = File(directory, "update-${UUID.randomUUID()}.apk")
        return try {
            val digest = prefs.getString("patchDigest", null)
            ApkIntegrity.verify(patchFile, prefs.getLong("patchSize", -1).takeIf { it > 0 }, digest)
            ApkDelta.apply(File(context.applicationInfo.sourceDir), patchFile, target,
                requireNotNull(release.apkDigest).substringAfter(':'), release.apkSize, installedSha256())
            val id = prefs.getLong("id", -1)
            if (id != -1L && !viaApp) manager.remove(id) else patchFile.delete()
            check(prefs.edit().remove("id").putBoolean("patch", false).putBoolean("assembled", true)
                .putString("file", target.name).commit())
            ApkDownloadState(DownloadPhase.Ready, target.length(), target.length())
        } catch (e: Exception) {
            target.delete()
            fallBack(release, e.message ?: e.javaClass.simpleName)
        }
    }

    /** 补丁这条路走不通:这个新包以后不再试补丁,删掉补丁,马上下整包。 */
    private fun fallBack(release: ReleaseInfo, why: String): ApkDownloadState {
        android.util.Log.w(TAG, "delta update fell back to full APK: $why")
        release.apkDigest?.substringAfter(':')?.lowercase()?.let { sha ->
            deltaPrefs.edit().putStringSet(REFUSED, refused() + sha).commit()
        }
        startFull(release)
        return recorded()
    }

    private fun refused(): Set<String> = deltaPrefs.getStringSet(REFUSED, emptySet()).orEmpty().toSet()

    /** 已装 APK 的 SHA-256,按安装时间缓存(120 MB 算一次约 1 秒)。 */
    private fun installedSha256(): String? = runCatching {
        @Suppress("DEPRECATION")
        val stamp = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val path = context.applicationInfo.sourceDir
        val key = "$stamp|$path"
        deltaPrefs.getString("installedKey", null)?.takeIf { it == key }?.let { return@runCatching deltaPrefs.getString("installedSha", null) }
        ApkDelta.sha256(File(path)).also { deltaPrefs.edit().putString("installedKey", key).putString("installedSha", it).apply() }
    }.getOrNull()

    fun download(release: ReleaseInfo) {
        val url = requireNotNull(release.apkUrl)
        ApkIntegrity.requireOfficialUrl(url)
        // 「暂停」不算在途:系统下载器有时会卡在暂停不自动恢复,再点下载就取消重下,给用户一个手动续上的口子。
        // 整包和补丁一样:start() 先 cancel() 掉暂停的那个任务(补丁任务也一并清掉),再按当前条件重新挑补丁或整包。
        if (prefs.getString("url", null) == url && state(release).phase in
            listOf(DownloadPhase.Downloading, DownloadPhase.Ready)) return
        val patch = if (release.patches.isEmpty()) null else runCatching {
            val folder = directory.also { it.mkdirs() }
            ApkDelta.choose(release, installedSha256(), refused(), folder.usableSpace)
                ?.also { ApkIntegrity.requireOfficialUrl(it.url, patch = true) }
        }.getOrNull()
        if (patch != null) start(release, patch.url, patch) else startFull(release)
    }

    private fun startFull(release: ReleaseInfo) = start(release, requireNotNull(release.apkUrl), null)

    /** 下 [url](整包,或 [patch] 不为空时的补丁)。[prefs] 的 url 始终记整包地址,[state] 靠它认出是这个版本。 */
    private fun start(release: ReleaseInfo, url: String, patch: ApkPatch?) {
        val apkUrl = requireNotNull(release.apkUrl)
        cancel()
        val folder = directory
        check(folder.mkdirs() || folder.isDirectory)
        // 进程被杀、记录丢了时留下的旧文件也一并清掉,目录里只留这一次的。
        folder.listFiles()?.forEach { it.delete() }
        // remove 的后台清理可能晚于下一次下载,不能复用旧任务的文件名。
        val target = File(folder, "update-${UUID.randomUUID()}" + if (patch != null) ".xhdelta" else ".apk")
        val record = prefs.edit().putString("url", apkUrl).putString("file", target.name).putBoolean("patch", patch != null)
        if (patch != null) record.putLong("patchSize", patch.size ?: -1).putString("patchDigest", patch.digest)
        if (net.proxyFor(Uri.parse(url).host.orEmpty()) != null) {
            check(record.putBoolean("viaApp", true).commit()) { "could not save download" }
            proxied.start(url, target)
            return
        }
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle("闲晃 ${release.version}")
            .setMimeType(if (patch != null) "application/octet-stream" else "application/vnd.android.package-archive")
            // 只在下载中显示通知:完成后的通知一点就会绕过下面的校验直接打开安装包,所以不留。
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationUri(Uri.fromFile(target))
        val id = manager.enqueue(request)
        if (!record.putLong("id", id).commit()) {
            manager.remove(id)
            error("could not save download")
        }
    }

    fun cancel() {
        if (viaApp) proxied.cancel()
        val id = if (assembled) -1L else prefs.getLong("id", -1)
        if (id != -1L) manager.remove(id)
        val target = file
        check(target == null || !target.exists() || target.delete())
        check(prefs.edit().clear().commit())
    }

    /** 已经装上(或装了更新的版本)后,下好的安装包没用了:启动时清掉。下载中、暂停、失败的留给关于页处理。 */
    fun dropInstalled() {
        val target = file ?: return
        // 补丁还没拼:留给关于页处理
        if (viaPatch || recorded().phase != DownloadPhase.Ready) return
        val archive = archiveInfo(target, 0)
        if (archive != null && archive.packageName != context.packageName) {
            // 过渡版下的是新包名:新包名的闲晃装上(且不比它旧)才清
            val installed = PackageMigration.installedVersion(context, archive.packageName) ?: return
            if (archive.longVersionCode > installed) return
            cancel()
            return
        }
        if (archive != null && archive.longVersionCode > installedInfo(0).longVersionCode) return
        cancel()
    }

    /**
     * 只接受本应用、更高版本、同一签名的完整附件;没通过就删掉文件并抛 [ApkRejected]。
     * 系统安装器之后还会再验签名并要求用户确认。
     */
    fun installIntent(release: ReleaseInfo): Intent {
        check(state(release).phase == DownloadPhase.Ready)
        ApkIntegrity.requireOfficialUrl(requireNotNull(release.apkUrl))
        val target = requireNotNull(file)
        try {
            ApkIntegrity.verify(target, release.apkSize, release.apkDigest)
            val archive = archiveInfo(target, SIGNING_FLAGS) ?: throw ApkRejected(ApkRejected.Reason.Corrupt)
            if (PackageMigration.isLegacy(context.packageName)) {
                // 旧包名的过渡版:只装新包名、新发布签名的闲晃(装成另一个 App,不覆盖自己)
                if (archive.packageName != PackageMigration.NEW_PACKAGE) throw ApkRejected(ApkRejected.Reason.NotNewer)
                ApkIntegrity.requireSameSigner(setOf(PackageMigration.NEW_SIGNER), archive.signers(), archive.signerHistory())
            } else {
                val installed = installedInfo(SIGNING_FLAGS)
                if (archive.packageName != context.packageName || archive.longVersionCode <= installed.longVersionCode) {
                    throw ApkRejected(ApkRejected.Reason.NotNewer)
                }
                ApkIntegrity.requireSameSigner(installed.signers(), archive.signers(), archive.signerHistory())
            }
        } catch (e: ApkRejected) {
            cancel()
            throw e
        }
        val uri = if (viaApp || assembled) FileProvider.getUriForFile(context, "${context.packageName}.updatefiles", target)
            else manager.getUriForDownloadedFile(prefs.getLong("id", -1)) ?: error("missing APK")
        // 用系统的「安装这个包」请求,不用通用的「打开文件」(ACTION_VIEW):后者在装了 WPS、应用宝、网盘一类 App 的手机上
        // 会弹「打开方式」让用户挑(三星 Fold 0.7.3.12 更新时 8 个候选);前者各家系统只有自带安装器接。
        @Suppress("DEPRECATION")
        return Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    @Suppress("DEPRECATION")
    private fun archiveInfo(target: File, flags: Int): PackageInfo? =
        context.packageManager.getPackageArchiveInfo(target.path, flags)

    @Suppress("DEPRECATION")
    private fun installedInfo(flags: Int): PackageInfo = context.packageManager.getPackageInfo(context.packageName, flags)

    /** 当前签名证书;个别系统读安装包时不给 signingInfo,退回旧字段 signatures。 */
    @Suppress("DEPRECATION")
    private fun PackageInfo.signers(): Set<String> =
        (signingInfo?.apkContentsSigners ?: signatures).orEmpty().map { ApkIntegrity.sha256(it.toByteArray()) }.toSet()

    /** 轮换过签名的包带着历史证书;多个签名者时没有历史。 */
    private fun PackageInfo.signerHistory(): Set<String> {
        val info = signingInfo ?: return emptySet()
        if (info.hasMultipleSigners()) return emptySet()
        return info.signingCertificateHistory.orEmpty().map { ApkIntegrity.sha256(it.toByteArray()) }.toSet()
    }

    private companion object {
        const val TAG = "ApkUpdater"
        const val REFUSED = "refused"
        /** 拼包只做一次:关于页和更新浮层可能同时在刷状态。 */
        val LOCK = Any()

        /** 经代理在进程里下的那一份,进程里只有一个。 */
        val proxied by lazy {
            ProxiedApkDownload(NetProxy.shared.client(OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS)))
        }

        @Suppress("DEPRECATION")
        const val SIGNING_FLAGS = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
    }
}

/** 个别系统不接「安装这个包」时的退路:同一个包、同样的读权限,改回「打开文件」。 */
internal fun installViewFallback(install: Intent): Intent = Intent(install).setAction(Intent.ACTION_VIEW)
