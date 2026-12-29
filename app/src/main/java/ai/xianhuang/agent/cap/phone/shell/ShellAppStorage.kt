package ai.xianhuang.agent.cap.phone.shell

import android.annotation.SuppressLint
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.IBinder
import android.os.UserHandle
import android.util.Log

/**
 * shell 进程里读一个包的存储占用(系统的存储统计,和「设置 › 存储」同一来源)。只读:不卸载、不清缓存。
 * shell 身份自带 PACKAGE_USAGE_STATS、看得见全部已装的包,所以 Huanger 自己不用声明这两项权限、也不用改它的权限操作。
 */
@SuppressLint("PrivateApi")
internal class ShellAppStorage(private val context: Context, private val user: UserHandle) {
    // 不能用 getSystemService:那样拿到的管理器绑的是系统上下文,报上去的包名与 shell uid 对不上,系统核对权限时会拒绝
    private val manager: StorageStatsManager? by lazy {
        try {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, Context.STORAGE_STATS_SERVICE) as IBinder
            val service = Class.forName("android.app.usage.IStorageStatsManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            StorageStatsManager::class.java
                .getDeclaredConstructor(Context::class.java, Class.forName("android.app.usage.IStorageStatsManager"))
                .apply { isAccessible = true }.newInstance(context, service)
        } catch (t: Throwable) {
            Log.w(TAG, "no storage stats manager for the shell identity", t)
            null
        }
    }

    /** 见 IHuangerShell.packageStorage。 */
    fun stats(packageName: String): Bundle = Bundle().apply {
        val stats = manager
        if (stats == null) {
            putString(KEY_ERROR, ERROR_UNAVAILABLE)
            return@apply
        }
        try {
            val info = context.packageManager.getApplicationInfo(packageName, 0)
            val s = stats.queryStatsForPackage(info.storageUuid, packageName, user)
            putLong(KEY_APP, s.appBytes)
            putLong(KEY_DATA, s.dataBytes)
            putLong(KEY_CACHE, s.cacheBytes)
            putBoolean(KEY_SYSTEM, info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0)
        } catch (t: Throwable) {
            putString(KEY_ERROR, t.javaClass.simpleName)
        }
    }

    fun label(packageName: String): String? = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString().takeIf(String::isNotBlank)
    }.getOrNull()

    companion object {
        private const val TAG = "HuangerShell"
        const val KEY_APP = "app"
        const val KEY_DATA = "data"
        const val KEY_CACHE = "cache"
        const val KEY_SYSTEM = "system"
        const val KEY_ERROR = "error"
        /** 助手拿不到存储统计服务:哪个包都查不了。 */
        const val ERROR_UNAVAILABLE = "unavailable"
        /** 系统不让读(异常类名)。 */
        const val ERROR_DENIED = "SecurityException"
    }
}
