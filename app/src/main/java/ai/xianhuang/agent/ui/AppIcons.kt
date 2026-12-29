package ai.xianhuang.agent.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * 按包名记住取过的图标:取到的放进最多 [capacity] 个的 LRU,取不到的(没装、看不到)记下来,本进程不再反复问。
 * 包名为空直接 null。纯 Kotlin,单测覆盖退回逻辑。
 */
internal class IconMemo<T : Any>(private val capacity: Int = 64, private val loader: (String) -> T?) {
    private val hits = object : LinkedHashMap<String, T>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?) = size > capacity
    }
    private val missing = HashSet<String>()

    @Synchronized fun cached(pkg: String): T? = if (pkg.isBlank()) null else hits[pkg]

    /** 在后台线程调。 */
    fun load(pkg: String): T? {
        if (pkg.isBlank()) return null
        synchronized(this) {
            if (pkg in missing) return null
            hits[pkg]?.let { return it }
        }
        val v = runCatching { loader(pkg) }.getOrNull()
        synchronized(this) { if (v == null) missing += pkg else hits[pkg] = v }
        return v
    }

    /** 装了新 App 后可以再问一次。 */
    @Synchronized fun forgetMissing() = missing.clear()
}

/**
 * 手机上已装 App 的图标(路书卡的 App 链用)。Manifest 的 <queries> 里已有 MAIN/LAUNCHER,能看到可启动的 App;
 * 没装、看不到或取不到时为 null,界面退回首字。图标按 [SIDE_PX] 画成位图。
 */
internal object AppIcons {
    private const val SIDE_PX = 72
    @Volatile private var appContext: Context? = null
    private val memo = IconMemo { pkg -> appContext?.let { draw(it, pkg) } }

    fun cached(pkg: String): ImageBitmap? = memo.cached(pkg)

    /** 在后台线程调。 */
    fun load(context: Context, pkg: String): ImageBitmap? {
        if (appContext == null) appContext = context.applicationContext
        return memo.load(pkg)
    }

    fun forgetMissing() = memo.forgetMissing()

    private fun draw(context: Context, pkg: String): ImageBitmap {
        val drawable = context.packageManager.getApplicationIcon(pkg)
        val bmp = Bitmap.createBitmap(SIDE_PX, SIDE_PX, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, SIDE_PX, SIDE_PX)
        drawable.draw(Canvas(bmp))
        return bmp.asImageBitmap()
    }
}
