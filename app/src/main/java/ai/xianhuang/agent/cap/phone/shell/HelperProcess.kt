package ai.xianhuang.agent.cap.phone.shell

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.AttributionSource
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import ai.xianhuang.agent.core.shell.HelperHandoff
import ai.xianhuang.agent.core.shell.HelperRestorePolicy
import ai.xianhuang.agent.core.shell.PermissionCommands
import ai.xianhuang.agent.core.shell.RestoreCommands
import ai.xianhuang.agent.core.shell.RestoreWish
import java.io.File
import java.lang.reflect.Proxy
import kotlin.system.exitProcess

/**
 * 内置助手进程的入口。Huanger 经本机无线调试(adbd 的 exec: 服务)以 shell 身份启动它:
 * `CLASSPATH=<base.apk> app_process /system/bin --nice-name=<包名>:helper ai.xianhuang.agent.shell.HelperMain <包名> <Huanger 的 uid> <签名指纹>`,
 * 一次性口令从标准输入读一行(见 [HelperHandoff.command])。电脑经 USB 调试跑「用电脑启动」脚本时起的也是它,命令和参数相同
 * (见 [HelperHandoff.usbScript])。
 *
 * 特权逻辑全在 [ShellService];这里只负责把它的 Binder 交给 Huanger,并且在 Huanger 进程结束后不退出:
 * 撤掉 Huanger 留下的改动,等 Huanger 再起来时重新交接。Huanger 死后一会儿还没回来、而它交来的心愿([RestoreWish])要拉起来时,
 * 把它的无障碍服务写回系统列表,再经交接用的 provider 把它的进程拉起来(见 [HelperRestorePolicy])。
 */
object HelperProcess {
    private const val TAG = "HuangerHelper"

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 3) {
            Log.e(TAG, "usage: HelperMain <package> <uid> <cert-sha256> (nonce on stdin)")
            exitProcess(2)
        }
        val packageName = args[0]
        val appUid = args[1].toIntOrNull() ?: exitProcess(2)
        val certPin = args[2]
        // 读完就关:标准输入只用来递口令
        val launchNonce = runCatching { System.`in`.bufferedReader().readLine()?.trim() }.getOrNull()
        runCatching { System.`in`.close() }
        if (launchNonce.isNullOrEmpty()) {
            Log.e(TAG, "no nonce on stdin")
            exitProcess(2)
        }
        if (Process.myUid() == ROOT_UID) relaunchAsShell(args, launchNonce)
        // ShellContext 自建 ActivityThread 时要有主线程 Looper
        Looper.prepareMainLooper()
        val service = ShellService(allowedUid = appUid)
        // 上次在静音中被杀、没来得及恢复的 App,先把声音还回去
        service.recoverMuted()
        val helper = Helper(service, packageName, appUid, certPin)
        helper.start(launchNonce)
        Looper.loop()
    }

    private const val ROOT_UID = 0

    /**
     * adbd 本身是 root(adb root、ROM 开了 root 调试)时,无线调试拉起来的助手是 uid 0;Huanger 只收 shell 交来的助手。
     * Binder 认的是进程打开 /dev/binder 时的身份,本进程里改 uid 不算数:先降成 shell,再以 shell 身份另起一个助手,把口令交给它。
     * (移植 Mika #440)
     */
    private fun relaunchAsShell(args: Array<String>, nonce: String): Nothing {
        try {
            android.system.Os.setgid(HelperHandoff.SHELL_UID)
            android.system.Os.setuid(HelperHandoff.SHELL_UID)
            val name = HelperHandoff.processName(args[0])
            val child = ProcessBuilder("setsid", "app_process", "/system/bin", "--nice-name=$name", HelperHandoff.HELPER_CLASS, *args)
                .redirectOutput(File("/dev/null")).redirectError(File("/dev/null"))
                .start()
            child.outputStream.use { it.write(HelperHandoff.stdinLine(nonce)) }
        } catch (t: Throwable) {
            Log.e(TAG, "could not relaunch the helper as shell", t)
            exitProcess(1)
        }
        exitProcess(0)
    }

    private class Helper(
        private val service: ShellService,
        private val packageName: String,
        private val appUid: Int,
        private val certPin: String,
    ) {
        private val context: Context = ShellContext.create()
        private val authority = HelperHandoff.authority(packageName)
        private val userId = appUid / PER_USER_RANGE
        /** 交接、Huanger 死亡处理都排在这一条线程上,彼此不交错,也不堵主线程。 */
        private val worker = Handler(HandlerThread("helper-handoff").apply { start() }.looper)
        /** 下次交接用的口令(Huanger 上次收下时换发的)。 */
        private var nonce: String? = null
        /** Huanger 进程交给我们的令牌;为 null 表示 Huanger 现在不在。 */
        private var appToken: IBinder? = null
        private var retrying = false
        /** Huanger 最后交来的心愿;助手刚起来时什么都不做。 */
        private var wish = RestoreWish.NONE
        private val restorePolicy = HelperRestorePolicy()
        /** 每次 Huanger 死去加一:等的这一会儿里 Huanger 回来又死了,前一次的等待作废。 */
        private var deaths = 0

        init {
            service.onRestoreWish = { flags ->
                worker.post {
                    val next = RestoreWish.fromFlags(flags)
                    if (next != wish) Log.i(TAG, "restore wish: $next")
                    wish = next
                }
            }
        }

        fun start(launchNonce: String) = worker.post {
            when (deliver(launchNonce)) {
                Outcome.Accepted -> {
                    // Huanger 收下了这一个:之前起的(或残留的)助手实例都该走了
                    killOtherInstances()
                    watchUid()
                }
                Outcome.Rejected, Outcome.Stale -> exitProcess(0)
                Outcome.Failed -> exitProcess(1)
            }
        }

        private enum class Outcome { Accepted, Rejected, Failed, Stale }

        /** 经 ActivityManager 拿 Huanger 的 provider(同 `content call` 的做法),把 Binder 和自报的 uid/pid 交过去。 */
        @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
        private fun deliver(n: String?): Outcome {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q || n == null) return Outcome.Rejected
            // 包名和 uid 可能被重装的别的 App 占用:签名对不上就不交 Binder,撤掉改动退出
            if (!signedAsPinned()) {
                Log.e(TAG, "$packageName is missing or not signed with the pinned certificate; exiting")
                runCatching { service.releaseAll() }
                exitProcess(0)
            }
            val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
            val token = Binder()
            val holder = try {
                am.javaClass.getMethod(
                    "getContentProviderExternal", String::class.java, Int::class.javaPrimitiveType,
                    IBinder::class.java, String::class.java,
                ).invoke(am, authority, userId, token, TAG)
            } catch (t: Throwable) {
                Log.w(TAG, "getContentProviderExternal failed", t)
                return Outcome.Failed
            } ?: return Outcome.Failed
            try {
                // 同名 authority 只可能属于一个包;还是核对一下,不把 Binder 交给 Huanger 以外的 App
                val info = holder.javaClass.getField("info").get(holder) as? ProviderInfo
                if (info == null || info.packageName != packageName || info.applicationInfo?.uid != appUid) {
                    Log.e(TAG, "provider $authority does not belong to $packageName/$appUid")
                    return Outcome.Rejected
                }
                val provider = holder.javaClass.getField("provider").get(holder)!!
                val extras = Bundle().apply {
                    putString(HelperHandoff.KEY_NONCE, n)
                    putBinder(HelperHandoff.KEY_BINDER, service)
                    putInt(HelperHandoff.KEY_UID, Process.myUid())
                    putInt(HelperHandoff.KEY_PID, Process.myPid())
                    putString(HelperHandoff.KEY_APK, System.getProperty("java.class.path"))
                    restorePolicy.report(System.currentTimeMillis()).takeUnless { it.empty }?.let { r ->
                        putLong(HelperHandoff.KEY_RESTORED_AT, r.lastRestoredAtMs)
                        putInt(HelperHandoff.KEY_RESTORES, r.recent)
                        putLong(HelperHandoff.KEY_GAVE_UP_AT, r.gaveUpAtMs)
                    }
                }
                val result = HelperProviderCall.attach(provider, authority, extras)
                if (result?.getBoolean(HelperHandoff.KEY_ACCEPTED) != true) {
                    val reason = result?.getString(HelperHandoff.KEY_REASON)
                    Log.w(TAG, "handoff rejected: $reason")
                    return if (reason == HelperHandoff.Reject.StaleApk.name) Outcome.Stale else Outcome.Rejected
                }
                val appBinder = result.getBinder(HelperHandoff.KEY_TOKEN) ?: return Outcome.Rejected
                nonce = result.getString(HelperHandoff.KEY_NEXT)
                appToken = appBinder
                try {
                    appBinder.linkToDeath({ worker.post { onAppDied(appBinder) } }, 0)
                } catch (t: Throwable) {
                    worker.post { onAppDied(appBinder) }
                }
                Log.i(TAG, "handed off to $packageName")
                return Outcome.Accepted
            } catch (t: Throwable) {
                Log.w(TAG, "handoff failed", t)
                return Outcome.Failed
            } finally {
                runCatching {
                    am.javaClass.getMethod(
                        "removeContentProviderExternalAsUser", String::class.java, IBinder::class.java, Int::class.javaPrimitiveType,
                    ).invoke(am, authority, token, userId)
                }
            }
        }

        /** Huanger 进程没了:它建的屏、静音、剪贴板改动跟着撤掉(和服务结束时一样),助手本身留着。 */
        private fun onAppDied(token: IBinder) {
            if (appToken !== token) return
            appToken = null
            runCatching { service.releaseAll() }.onFailure { Log.w(TAG, "cleanup failed", it) }
            if (!installed()) {
                Log.i(TAG, "$packageName is gone; exiting")
                exitProcess(0)
            }
            Log.i(TAG, "$packageName died; waiting for it to come back")
            val death = ++deaths
            worker.postDelayed({ if (death == deaths) maybeRestore() }, HelperRestorePolicy.GRACE_MS)
        }

        /**
         * Huanger 死了一会儿还没回来:按它最后交来的心愿决定拉不拉。拉的话先写回无障碍服务(被强行停止时系统会把它拿掉),
         * 再重新交接:拿 Huanger 的 provider 时系统会把它的进程起来(provider 不受后台启动限制,也不显示界面),
         * Application 照常创建,胶囊和别的服务跟着起来。shell 能拿任意 App 的 provider(`content` 命令用的同一条路)。
         */
        private fun maybeRestore() {
            val now = System.currentTimeMillis()
            when (val d = restorePolicy.decide(wish, appBack = appToken != null || retrying, now)) {
                HelperRestorePolicy.Decision.Restore -> Unit
                HelperRestorePolicy.Decision.AppBack -> return
                else -> {
                    Log.i(TAG, "not restoring $packageName: $d")
                    return
                }
            }
            Log.i(TAG, "restoring $packageName (${restorePolicy.report(now).recent} in the last window)")
            if (wish.accessibility) restoreAccessibility()
            retrying = true
            redeliver(0)
        }

        /** 把 Huanger 的无障碍服务追加回系统列表、打开总开关;别的服务不动。失败只记日志,照样去拉 Huanger(它起来后自己还会修)。 */
        private fun restoreAccessibility() {
            val me = PermissionCommands.accessibilityService(packageName)
            val current = service.runCommand(PermissionCommands.READ_ACCESSIBILITY).getString("output")
            for (cmd in RestoreCommands.accessibility(current, me)) {
                val r = service.runCommand(cmd)
                if (r.getInt("exitCode", -1) != 0) {
                    Log.w(TAG, "restore accessibility: '$cmd' failed: ${r.getString("output")?.trim()}")
                    return
                }
            }
            Log.i(TAG, "accessibility service of $packageName written back")
        }

        @SuppressLint("DiscouragedPrivateApi")
        private fun installed(): Boolean = runCatching {
            context.packageManager.javaClass.getMethod("getPackageUidAsUser", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(context.packageManager, packageName, 0, userId)
            true
        }.getOrElse { t ->
            // 包不在了才退出;反射不可用时看不清,当作还在
            val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            cause !is android.content.pm.PackageManager.NameNotFoundException
        }

        /**
         * 盯着 Huanger 的 uid:进程重新起来时(从不存在变成任一状态)系统会报一次,这时把 Binder 再交过去。
         * 用的是 ActivityManager 的 uid 重要性监听(要 PACKAGE_USAGE_STATS,shell 有),回调在 binder 线程。
         * 注册不上时由 Huanger 那边兜底:等不到交接就经 adbd 另起一个助手,新的收下后会结束这个。
         */
        @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
        private fun watchUid() {
            runCatching {
                // 用 shell 包名的上下文建 ActivityManager:注册时系统按调用方包名核对权限
                val manager = ActivityManager::class.java.getDeclaredConstructor(Context::class.java, Handler::class.java)
                    .apply { isAccessible = true }.newInstance(context, worker)
                val listenerClass = Class.forName("android.app.ActivityManager\$OnUidImportanceListener")
                val listener = Proxy.newProxyInstance(HelperProcess::class.java.classLoader, arrayOf(listenerClass)) { proxy, method, a ->
                    when (method.name) {
                        "onUidImportance" -> { onUidImportance(a[0] as Int, a[1] as Int); null }
                        "hashCode" -> System.identityHashCode(proxy)
                        "equals" -> proxy === a?.getOrNull(0)
                        "toString" -> "HuangerHelperUidListener"
                        else -> null
                    }
                }
                ActivityManager::class.java.getMethod("addOnUidImportanceListener", listenerClass, Int::class.javaPrimitiveType)
                    .invoke(manager, listener, ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
            }.onFailure { Log.w(TAG, "cannot watch $packageName; relying on the app to restart the helper", it) }
        }

        private fun onUidImportance(uid: Int, importance: Int) {
            if (uid != appUid || importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE) return
            worker.post { if (appToken == null && !retrying) redeliver(0) }
        }

        /** 重新交接;provider 暂时不可用时隔一会儿再试几次,还不行就等下一次 Huanger 起来。 */
        private fun redeliver(attempt: Int) {
            if (appToken != null) return
            when (deliver(nonce)) {
                Outcome.Accepted -> retrying = false
                // Huanger 不认这个助手了(重装过、解除了配对、或者已经换了新的):退出
                Outcome.Rejected -> exitProcess(0)
                // 闲晃更新过、自己跑的是旧 APK:用新 APK 起一个接班的(它交接成功后会结束这个),自己撤掉改动退出
                Outcome.Stale -> {
                    respawnFromNewApk()
                    runCatching { service.releaseAll() }
                    exitProcess(0)
                }
                Outcome.Failed -> {
                    retrying = attempt + 1 < RETRY_DELAYS_MS.size
                    if (retrying) worker.postDelayed({ redeliver(attempt + 1) }, RETRY_DELAYS_MS[attempt + 1])
                }
            }
        }

        /**
         * 用现在装着的 APK 起接班的助手,手上的口令经标准输入交给它(不进命令行)。签名换了、新 APK 找不到、没有口令都不起。
         * 起不来只记日志:和以前一样,用户打开闲晃时闲晃自己会经无线调试重起,或按提示再跑一次「用电脑启动」。
         */
        private fun respawnFromNewApk() {
            val n = nonce
            val newApk = runCatching { packageInfo(0).applicationInfo?.sourceDir }.getOrNull()
            val own = System.getProperty("java.class.path")
            if (!HelperHandoff.respawns(HelperHandoff.Reject.StaleApk.name, newApk, own, n) || !signedAsPinned()) {
                Log.w(TAG, "not respawning after update (apk=$newApk)")
                return
            }
            for (setsid in listOf(true, false)) {
                val started = runCatching {
                    val pb = ProcessBuilder(HelperHandoff.respawnArgv(packageName, appUid, certPin, setsid))
                        .redirectOutput(ProcessBuilder.Redirect.to(File("/dev/null")))
                        .redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
                    pb.environment()["CLASSPATH"] = newApk!!
                    val proc = pb.start()
                    proc.outputStream.use { it.write(HelperHandoff.stdinLine(n!!)); it.flush() }
                    proc
                }.onFailure { Log.w(TAG, "respawn (setsid=$setsid) failed", it) }.getOrNull()
                if (started != null) {
                    Log.i(TAG, "respawned helper from updated apk $newApk")
                    // 等接班的读到口令、开始交接再走:退得太早它可能还没读完标准输入
                    Thread.sleep(RESPAWN_SETTLE_MS)
                    return
                }
            }
        }

        @SuppressLint("DiscouragedPrivateApi")
        private fun packageInfo(flags: Int): PackageInfo {
            val pm = context.packageManager
            return if (userId == 0) pm.getPackageInfo(packageName, flags)
            else pm.javaClass.getMethod("getPackageInfoAsUser", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(pm, packageName, flags, userId) as PackageInfo
        }

        /** 现在装着的 [packageName] 仍是这个 uid、签名证书指纹与启动时 Huanger 给的一致。看不清一律当不一致。 */
        @SuppressLint("DiscouragedPrivateApi")
        private fun signedAsPinned(): Boolean = runCatching {
            val pm = context.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val info = if (userId == 0) pm.getPackageInfo(packageName, flags)
            else pm.javaClass.getMethod("getPackageInfoAsUser", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(pm, packageName, flags, userId) as PackageInfo
            val signers = info.signingInfo?.apkContentsSigners?.map { it.toByteArray() }
            info.applicationInfo?.uid == appUid && HelperHandoff.certPin(signers) == certPin
        }.getOrElse { t ->
            Log.w(TAG, "cannot read signing info of $packageName", t)
            false
        }

        /** 只认进程名完全相同的同 uid 进程:别的 app_process 不能误伤。 */
        private fun killOtherInstances() {
            val me = Process.myPid()
            val name = HelperHandoff.processName(packageName)
            File("/proc").listFiles()?.forEach { dir ->
                val pid = dir.name.toIntOrNull() ?: return@forEach
                if (pid == me) return@forEach
                val cmdline = runCatching { File(dir, "cmdline").readBytes() }.getOrNull() ?: return@forEach
                val argv0 = String(cmdline.takeWhile { it != 0.toByte() }.toByteArray())
                if (argv0 == name) {
                    Log.i(TAG, "stopping older helper $pid")
                    Process.killProcess(pid)
                }
            }
        }

        companion object {
            private const val PER_USER_RANGE = 100_000
            private val RETRY_DELAYS_MS = longArrayOf(0, 1_000, 3_000, 10_000)
            private const val RESPAWN_SETTLE_MS = 2_000L
        }
    }
}
