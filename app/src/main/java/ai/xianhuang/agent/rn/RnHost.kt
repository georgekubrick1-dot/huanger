package ai.xianhuang.agent.rn

import android.app.Application
import android.content.Context
import android.util.Log
import ai.xianhuang.agent.BuildConfig
import com.facebook.react.PackageList
import com.facebook.react.ReactHost
import com.facebook.react.ReactNativeApplicationEntryPoint
import com.facebook.react.defaults.DefaultReactHost

/**
 * 进程里唯一的 React Native 宿主(新架构的 ReactHost + Hermes)。第一次打开 RN 业务页时才建:
 * 开关关着的人不加载 RN 的 so、不起 JS 引擎,冷启动不受影响。
 *
 * JS 从 APK 的 assets/index.android.bundle(构建时编成的 Hermes 字节码)加载;调试包另外开着开发支持,
 * 电脑上 `pnpm start`(rn/ 目录)并 `adb reverse tcp:8081 tcp:8081` 时优先用 Metro 的,连不上就用内置的。
 * 不从网络下载 bundle,没有远程热更新。
 */
object RnHost {
    private const val TAG = "RnHost"
    @Volatile private var host: ReactHost? = null

    /** 已经建好了没有(给冷启动、诊断用,不触发创建)。 */
    val started: Boolean get() = host != null

    fun get(context: Context): ReactHost = host ?: synchronized(this) {
        host ?: create(context.applicationContext as Application).also { host = it }
    }

    @Volatile private var warmed = false

    /**
     * 进 App 后空闲时预热(业务页开关开着、已登录才调):建 ReactHost、起 JS 引擎,再在后台「预渲染」一遍 [pages]
     * (不挂真视图,跑一遍 JS:模块载入、页面缓存从本机文件读进内存),跑完停掉。之后第一次点进这些页,
     * 引擎和数据都已就绪,首帧当场就是内容,不再先空一下(冷启动约 0.3~0.5 s 的整页空白)。
     * 一个进程只做一次;失败只记日志(照旧在第一次打开时再建)。在主线程调。
     */
    fun prewarm(context: Context, pages: List<String>) {
        if (warmed) return
        warmed = true
        runCatching {
            val h = get(context)
            h.start()
            // 同 RnPage:RN 的 Switch 要 AppCompat 主题
            val themed = android.view.ContextThemeWrapper(context.applicationContext, androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar)
            pages.forEach { name ->
                val surface = h.createSurface(themed, name, android.os.Bundle())
                val task = surface.prerender()
                // 预渲染只为把模块与页面缓存载进来:等它跑完、再留一会儿让首轮读缓存 / 请求回来,然后停掉
                Thread({
                    runCatching { task.waitForCompletion(PRERENDER_WAIT_S, java.util.concurrent.TimeUnit.SECONDS) }
                    if (task.isFaulted()) Log.w(TAG, "prerender $name 失败", task.getError())
                    android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed({ runCatching { surface.stop() } }, PRERENDER_KEEP_MS)
                }, "rn-prewarm").apply { isDaemon = true }.start()
            }
        }.onFailure { Log.w(TAG, "预热失败", it) }
    }

    private const val PRERENDER_WAIT_S = 20L
    private const val PRERENDER_KEEP_MS = 5_000L

    private fun create(app: Application): ReactHost {
        val t0 = System.nanoTime()
        // 载入 RN 的 so、打开新架构(生成在 build/generated/autolinking 里,随 rn/ 的依赖变)
        ReactNativeApplicationEntryPoint.loadReactNative(app)
        // Fresco 缓存键去掉签名参数(RnImageCacheKeys):换了签名的同一张头像直接命中缓存,首帧就画,不先空着再冒出来
        val fresco = RnFrescoConfig.build(app)
        val packages = PackageList(app, com.facebook.react.shell.MainPackageConfig(fresco)).packages.apply { add(XhPackage()) }
        return DefaultReactHost.getDefaultReactHost(
            context = app,
            packageList = packages,
            jsMainModulePath = "index",
            jsBundleAssetPath = "index.android.bundle",
            useDevSupport = BuildConfig.DEBUG,
            // JS 出了致命错误不拖垮整个 App(对话、任务都在同一进程):记日志,业务页那一块空着,返回即可
            exceptionHandler = { e -> Log.e(TAG, "React Native 出错", e) },
        ).also { Log.i(TAG, "ReactHost ready in ${(System.nanoTime() - t0) / 1_000_000} ms") }
    }
}
