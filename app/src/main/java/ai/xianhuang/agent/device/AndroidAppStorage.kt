package ai.xianhuang.agent.device

import ai.xianhuang.agent.cap.phone.shell.ShellAppStorage
import ai.xianhuang.agent.core.general.AppStorageSource
import ai.xianhuang.agent.core.general.AppStorageUnavailable
import ai.xianhuang.agent.core.general.StorageQueryFailed
import ai.xianhuang.agent.core.general.StorageRow
import ai.xianhuang.agent.core.general.requireOtherApps
import ai.xianhuang.agent.core.general.storageReport
import ai.xianhuang.agent.core.uistate.AppProfiles
import ai.xianhuang.agent.shell.IHuangerShell
import android.content.Context
import android.os.Process
import android.os.RemoteException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/**
 * 已装应用各占多少存储:问内置助手(shell 身份读系统的存储统计,见 [ShellAppStorage])。
 * 闲晃自己没有「使用情况访问」、也看不全已装的包,所以不在本进程里查;助手已经连着才问,不为它去接。
 * 只读:不卸载、不清缓存、不改任何权限。(移植 Mika #1295、#1330,上游在 App 进程里查并由助手补授权)
 */
class AndroidAppStorage(context: Context, private val shell: () -> IHuangerShell?) : AppStorageSource {
    private val app = context.applicationContext
    private val pm = app.packageManager

    override suspend fun read(limit: Int): JsonObject = withContext(Dispatchers.IO) {
        val sh = shell() ?: throw helperOff()
        try {
            appStorageReport(
                ownPackage = app.packageName, limit = limit,
                packages = { sh.listPackages(Process.myUid() / PER_USER_RANGE)?.let { AppProfiles.parsePackages(it).toList() } },
                stats = { pkg ->
                    sh.packageStorage(pkg)?.let { b ->
                        HelperStats(
                            b.getLong(ShellAppStorage.KEY_APP), b.getLong(ShellAppStorage.KEY_DATA), b.getLong(ShellAppStorage.KEY_CACHE),
                            if (b.containsKey(ShellAppStorage.KEY_SYSTEM)) b.getBoolean(ShellAppStorage.KEY_SYSTEM) else null,
                            b.getString(ShellAppStorage.KEY_ERROR),
                        )
                    }
                },
                // 闲晃看得见的(有桌面入口的)用本进程取的名字,跟界面语言;看不见的问助手
                label = { pkg -> localLabel(pkg) ?: sh.packageLabel(pkg) },
            )
        } catch (e: RemoteException) {
            // 助手进程中途没了
            throw helperOff()
        }
    }

    private fun localLabel(pkg: String): String? = runCatching {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().takeIf(String::isNotBlank)
    }.getOrNull()

    private companion object {
        const val PER_USER_RANGE = 100_000
    }
}

/** 助手对一个包的回答;[error] 不为空时没查到(见 IHuangerShell.packageStorage)。 */
internal data class HelperStats(val appBytes: Long, val dataBytes: Long, val cacheBytes: Long, val system: Boolean?, val error: String? = null)

internal fun helperOff() = AppStorageUnavailable(
    "helper_unavailable",
    "闲晃's built-in helper is not connected, so per-app storage was not read. It can be connected in 闲晃's settings under phone control; the phone's Settings › Storage page also shows per-app storage.",
)

/**
 * 把助手给的包列表和逐包占用拼成结果。[packages] 为 null 是助手没给出列表;[stats] 为 null 是助手还是没有这个方法的旧版本。
 * 列表里只有闲晃自己、或系统拒绝读某个包时抛 [SecurityException](工具报 permission_missing),不把残缺的列表当结果。
 */
internal suspend fun appStorageReport(
    ownPackage: String,
    limit: Int,
    packages: suspend () -> List<String>?,
    stats: suspend (String) -> HelperStats?,
    label: suspend (String) -> String?,
): JsonObject {
    val installed = packages() ?: throw AppStorageUnavailable(
        "app_list_unavailable", "The built-in helper did not return the installed-app list, so per-app storage was not read.",
    )
    requireOtherApps(installed, ownPackage) { it }
    return storageReport(
        installed, limit, { it },
        describe = { row -> row.copy(app = runCatching { label(row.pkg) }.getOrNull() ?: row.pkg) },
    ) { pkg ->
        val s = stats(pkg) ?: throw AppStorageUnavailable(
            "helper_outdated", "The running built-in helper is an older version without storage statistics, so per-app storage was not read. Reconnecting the helper in 闲晃's settings starts the current version.",
        )
        when (s.error) {
            null -> StorageRow(pkg, pkg, s.appBytes, s.dataBytes, s.cacheBytes, s.system)
            ShellAppStorage.ERROR_UNAVAILABLE -> throw AppStorageUnavailable(
                "storage_stats_unavailable", "Android's storage statistics service could not be reached from the built-in helper on this phone, so per-app storage was not read.",
            )
            ShellAppStorage.ERROR_DENIED -> throw SecurityException("the storage statistics service refused the built-in helper for $pkg")
            else -> throw StorageQueryFailed(s.error)
        }
    }
}
