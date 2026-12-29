package ai.xianhuang.agent.settings

import ai.xianhuang.agent.R
import ai.xianhuang.agent.cap.phone.a11y.OverlayPlacement
import ai.xianhuang.agent.cap.phone.a11y.OverlayWindow
import ai.xianhuang.agent.cap.phone.a11y.ScreenAccessibility
import ai.xianhuang.agent.cap.phone.a11y.SystemPickers
import ai.xianhuang.agent.i18n.tr
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 跳系统设置:依次试几个入口,打开第一个打得开的;给了 [SettingsSpot] 时
 * 1. 每个入口带上原版设置的高亮键(认得的系统自己闪一下那一行);
 * 2. 打开后借闲晃的无障碍服务在那一行外面画一个框和「点这里」([SettingsSpotlight])。
 * 只画,不替用户点;无障碍没开时只有第 1 条。
 */
object SettingsJumper {
    private const val TAG = "HuangerMain"
    const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    /**
     * 不能只看 resolveActivity:荣耀等机型查得到开发者选项页,真去打开却抛 SecurityException(页面没导出);
     * 小米 HyperOS 的无障碍详情页要系统权限,同样抛 SecurityException。打开失败(任何异常)就换下一个。
     */
    fun open(context: Context, intents: List<Intent>, spot: SettingsSpot? = null): Boolean {
        val opened = intents.firstOrNull { raw ->
            val intent = highlighted(raw, spot?.key)
            if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // 新开任务时连带清掉设置那边留下的旧任务:不然系统把上次留下的设置任务整个提到前面,停在上次那一页,
            // 不是要去的这一页,高亮也会在那一页上认行(三星上实测)
            if (intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            if (intent.resolveActivity(context.packageManager) == null) false
            else try {
                context.startActivity(intent)
                Log.i(TAG, "settings opened: ${intent.action ?: intent.component} extras=${intent.extras?.keySet()}")
                true
            } catch (e: Exception) {
                Log.w(TAG, "can't open ${intent.action ?: intent.component}: $e")
                false
            }
        }
        if (opened == null) {
            Log.w(TAG, "no settings page opened: ${intents.map { it.action ?: it.component }}")
            return false
        }
        if (spot != null) SettingsSpotlight.arm(context, spot, opened.resolveActivity(context.packageManager)?.packageName)
        return true
    }

    /** 要用 ActivityResult 打开的页(如安装未知应用):调用方自己打开,这里只亮起高亮。 */
    fun spotlight(context: Context, intent: Intent, spot: SettingsSpot) =
        SettingsSpotlight.arm(context, spot, runCatching { intent.resolveActivity(context.packageManager)?.packageName }.getOrNull())

    /** 带上原版高亮键;入口自己已经带了(如开发者选项里的 USB 调试)就不动。 */
    fun highlighted(intent: Intent, key: String?): Intent {
        if (key == null || intent.hasExtra(EXTRA_FRAGMENT_ARG_KEY)) return intent
        return Intent(intent).putExtra(EXTRA_FRAGMENT_ARG_KEY, key)
            .putExtra(EXTRA_SHOW_FRAGMENT_ARGS, Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, key) })
    }

    fun open(context: Context, intent: Intent, spot: SettingsSpot? = null): Boolean = open(context, listOf(intent), spot)
}

/**
 * 在系统设置页上给要点的那一行画框(0.7.3.8;认行、换页按 ADR 0065)。跳过去以后看着屏幕:
 * - 只看系统设置一类的窗口(打开的那一页所在的包、系统设置、其他系统应用);把这一页的节点树抄成 [SpotNode],
 *   由 [SpotRows] 理成行、[SpotMatch] 挑那一行,认不准就不画;
 * - 每有事件、或隔 [TICK_MS] 就重看一次(有的系统换页、开关变了不发事件);页面滚动、换了页(窗口变了)先把旧框撤掉,再按新的一页重找;
 * - 那一行在树里但不在屏幕上:在屏幕边上提示往哪边滑,不替用户滑,滑进来再画框;
 * - 整页不交给无障碍的设置页(根节点读不到,按事件里的包名认出是设置页):截这一页的窗口在本机认字找那一行([TextReader]、[SpotOcr]),
 *   这种页不发滚动事件,隔一会儿截一张看画面变没变,变了先撤框再认;
 * - 用户回到闲晃、回桌面、去了别的 App,或过了 [ARMED_MS],框拆掉、不再看。
 * 窗口是无障碍浮层,不接触摸(按在框上等于按在下面那一行上);从不替用户点。
 */
object SettingsSpotlight {
    private const val TAG = "HuangerSpot"
    /** 跳过去以后最多看多久。 */
    private const val ARMED_MS = 3 * 60_000L
    /** 跳过去以后这么久还没看到设置页,就当没打开,不再等。 */
    private const val APPEAR_MS = 10_000L
    /** 页面常常分几次刷出来,等它稳一下再读。 */
    private const val SETTLE_MS = 250L
    /** 没有事件时隔多久重看一次。 */
    private const val TICK_MS = 700L
    /** 认出来以后隔多久再读一次核对(三星的授权页打开半秒左右后整页不让读,要赶在那之前)。 */
    private const val CONFIRM_MS = 80L
    /** 连着这么多次读到「这一页没有要找的那一行」才说(见 [SpotHint.rowMissing])。 */
    private const val ROW_MISSING_READS = 3
    private const val MAX_NODES = 800
    private const val MAX_DEPTH = 60

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    /** 跳到设置页之后调:[pkg] 是打开的那一页所在的包(读不到为 null)。再调一次就换成新的那一项。 */
    @Synchronized fun arm(context: Context, spot: SettingsSpot, pkg: String?) {
        val app = context.applicationContext
        job?.cancel()
        job = scope.launch {
            try {
                withTimeoutOrNull(ARMED_MS) { watch(app, spot, pkg) }
            } finally {
                withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) { Frame.close() }
            }
        }
    }

    /** 最上面那个应用窗口:窗口号(换页就换)、在屏幕上的位置、节点树的根和所在的包(读不到为 null)。 */
    private class Page(val window: Int, val bounds: Rect, val root: AccessibilityNodeInfo?) {
        val pkg: String? = runCatching { root?.packageName?.toString() }.getOrNull()
    }

    private suspend fun watch(app: Context, spot: SettingsSpot, pkg: String?) {
        val service = ScreenAccessibility.instance.value ?: run {
            Log.i(TAG, "accessibility off; only the settings' own highlight and a hint")
            if (SpotHint.needed(accessibilityOn = false, unreadablePage = false, textReading = false)) hint(app, spot)
            return
        }
        val own = app.packageName
        val settings = SystemPickers.settingsPackage(app.packageManager)
        val home = runCatching {
            app.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        }.getOrNull()
        val system = HashMap<String, Boolean>()
        fun systemApp(p: String) = system.getOrPut(p) {
            runCatching { app.packageManager.getApplicationInfo(p, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0 }.getOrDefault(false)
        }
        fun settingsLike(p: String) = p == pkg || p == settings || (p != own && p != home && systemApp(p))
        val started = SystemClock.elapsedRealtime()
        var seen = false
        val tracker = SpotTracker()
        var last: String? = null
        fun say(line: String) { if (line != last) { Log.i(TAG, line); last = line } }
        suspend fun draw(view: Rect?) = withContext(Dispatchers.Main) { Frame.sync(service, tracker.shown, view) }
        val wake = Channel<Unit>(Channel.CONFLATED)
        val scrolled = AtomicBoolean(false)
        val changed = AtomicBoolean(false)
        // 窗口号 → 发事件的包:有的设置页整页不交给无障碍(读不到根节点),事件却照发,靠它认出这还是设置页
        val owners = ConcurrentHashMap<Int, String>()
        // 认字只认打开的那一页所在的包、系统设置自己的页,别的 App 的画面不截
        fun readsText(p: String) = p == pkg || p == settings
        var lastText: TextRead? = null
        // 上一轮在截图认字:这种页不发事件,下一轮不等事件,隔一会儿就再截(截图本身有最短间隔)
        var polling = false
        var hinted = false
        // 跳过去的那一页读得到、却没有要找的那一行:看全了、连着读到几次才算(见 MissingRow)
        val missing = MissingRow(ROW_MISSING_READS)
        coroutineScope {
            // 设置页滚动、换页:先撤旧框(自己浮层加窗口引起的窗口变化只叫醒、不撤,免得撤了又画、画了又撤)
            val feed = launch {
                merge(
                    service.eventsFor(Display.DEFAULT_DISPLAY).map { e ->
                        val from = e.packageName?.toString()
                        if (from != null && e.windowId != -1) owners[e.windowId] = from
                        val mine = from == own
                        if (!mine && e.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) scrolled.set(true)
                        if (!mine && e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) changed.set(true)
                    },
                    service.windowChanges(),
                ).collect { wake.trySend(Unit) }
            }
            try {
                while (true) {
                    val confirming = tracker.pending != null
                    val woke = withTimeoutOrNull(if (confirming || polling) CONFIRM_MS else TICK_MS) { wake.receive() } != null
                    val wasPolling = polling
                    polling = false
                    val didScroll = scrolled.getAndSet(false)
                    if (didScroll) missing.scrolled()
                    if (changed.getAndSet(false) || didScroll) {
                        tracker.moved(scrolled = didScroll)
                        draw(null)
                    }
                    // 有动静时等页面停稳再读;核对那一次不等(有的授权页打开后不到一秒就不让读了)
                    if (woke && !confirming && !wasPolling) delay(SETTLE_MS)
                    val page = topPage(service)
                    // 读不到根节点时按这个窗口发来的事件认是谁的页
                    val top = page?.let { it.pkg ?: owners[it.window] }
                    if (page != null && page.root == null && (if (top != null) settingsLike(top) else tracker.home != null)) {
                        // 设置页,但节点树读不到(三星授权页打开半秒后、小米「闹钟和提醒」和应用通知页整页):不当作离开
                        seen = true
                        tracker.isHome(page.window)
                        val granted = granted(app, spot.grant)
                        val text = lastText?.takeIf { it.window == page.window }
                        when {
                            // 读得到时核对过的框(三星授权页打开半秒后才读不到)还作数:留着,授权已给就收
                            text == null && tracker.keeps(page.window) -> tracker.unreadable(page.window, granted)
                            granted -> tracker.read(page.window, SpotFind.AlreadyOn)
                            top != null && readsText(top) && TextReader.usable -> {
                                // 截这一页看画面变没变:没变按窗口此刻的位置摆上一次认出来的(窗口滑进来时位置在变);
                                // 变了(滚动、换了内容)先撤框,再认字找那一行
                                polling = true
                                val shot = TextReader.shoot(service, page.window)
                                // 画面没变:框住的那一行用户刚拨开了就当开着、收框(得先开着的总开关拨开了要重认,接着指下一步)
                                val now = if (shot != null && text != null && TextReader.same(shot, text)) TextReader.recheck(shot, text, spot) else null
                                when {
                                    shot == null -> tracker.unreadable(page.window, granted)
                                    now != null -> {
                                        shot.bitmap.recycle()
                                        lastText = now
                                        tracker.read(page.window, now.at(page.bounds))
                                    }
                                    else -> {
                                        if (text != null) {
                                            tracker.moved(scrolled = true)
                                            draw(null)
                                        }
                                        val read = TextReader.recognize(shot, page.window, spot, home = tracker.home == page.window)
                                        // 认字要一会儿:认完这一页还在最上面才算
                                        val still = topPage(service)?.let { it.window == page.window && it.root == null } == true
                                        if (read == null) tracker.unreadable(page.window, granted)
                                        else if (still) {
                                            lastText = read
                                            tracker.read(page.window, read.at(page.bounds))
                                        }
                                    }
                                }
                            }
                            // 认不了字:还是刚才那一页就留着已画上的框;换成了读不到的另一页就撤。跳过去的那一页上什么都画不了,说一句要找哪一项
                            else -> {
                                tracker.unreadable(page.window, granted)
                                if (!hinted && tracker.shown == null && tracker.home == page.window &&
                                    SpotHint.needed(accessibilityOn = true, unreadablePage = true, textReading = TextReader.usable)) {
                                    hinted = true
                                    hint(app, spot)
                                }
                            }
                        }
                        draw(page.bounds)
                        // 画着什么;截图认过字的,连同认出来的(开着的开关是 already on)
                        val readText = lastText?.takeIf { it.window == page.window }?.let { " (text: ${describe(it.relative)})" }.orEmpty()
                        say("${top ?: "?"} window=${page.window} unreadable -> ${tracker.shown?.let { describe(it.found) } ?: "nothing"}$readText")
                        continue
                    }
                    if (page?.root == null || top == null || !settingsLike(top)) {
                        say("top=$top window=${page?.window} seen=$seen")
                        // 最上面不是设置页、读不到是谁:先撤框,别让旧框压在不相干的地方;没看到过设置页时等一会儿,看到过之后离开了就收
                        tracker.away()
                        draw(null)
                        if (top != null && (seen || SystemClock.elapsedRealtime() - started > APPEAR_MS)) break
                        if (top == null && !seen && SystemClock.elapsedRealtime() - started > APPEAR_MS) break
                        continue
                    }
                    seen = true
                    val tree = runCatching { snapshot(page.root) }.getOrNull() ?: continue
                    val parsed = SpotRows.page(tree, page.bounds.height())
                    val onHome = tracker.isHome(page.window)
                    // 闲晃自己读得到这一项已经开了:收框(有的系统不把这个开关交给无障碍,页上看不出开没开)
                    val found = if (granted(app, spot.grant)) SpotFind.AlreadyOn
                        else SpotMatch.find(parsed, spot, page.bounds.top, page.bounds.bottom, onHome)
                    tracker.read(page.window, found)
                    draw(page.bounds)
                    say("${page.pkg} window=${page.window} home=$onHome rows=${parsed.rows.size} hidden=${parsed.hidden.size} -> ${describe(found)}")
                    if (missing.read(parsed, spot, found, onHome) && !hinted) {
                        hinted = true
                        Log.i(TAG, "row missing on the landed page; next time go through the app notification page")
                        AgendaHeadsUp.noteGate(app)
                        hint(app, spot, R.string.settings_spot_missing)
                    }
                }
            } finally {
                feed.cancel()
            }
        }
        Log.i(TAG, "left the settings page; spotlight off")
    }

    /** 画不了框:一句话说这一页上要找哪一项(按系统语言挑叫法,见 [SpotHint])。 */
    private suspend fun hint(app: Context, spot: SettingsSpot, @androidx.annotation.StringRes text: Int = R.string.settings_spot_find) {
        val chinese = runCatching { android.content.res.Resources.getSystem().configuration.locales[0].language == "zh" }.getOrDefault(true)
        val label = SpotHint.label(spot, chinese) ?: return
        withContext(Dispatchers.Main) {
            runCatching { android.widget.Toast.makeText(app, tr(text, label), android.widget.Toast.LENGTH_LONG).show() }
        }
    }

    /** 闲晃自己的这项授权此刻给了没有;读不到算没给(照常按页面找)。 */
    private fun granted(app: Context, grant: SpotGrant?): Boolean = runCatching {
        when (grant) {
            null -> false
            SpotGrant.Notifications -> androidx.core.app.NotificationManagerCompat.from(app).areNotificationsEnabled()
            SpotGrant.ExactAlarm -> Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                app.getSystemService(android.app.AlarmManager::class.java)?.canScheduleExactAlarms() == true
            SpotGrant.InstallPackages -> app.packageManager.canRequestPackageInstalls()
            is SpotGrant.Permission -> grant.names.any { app.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
        }
    }.getOrDefault(false)

    private fun describe(found: SpotFind): String = when (found) {
        is SpotFind.Frame -> "frame(${found.how}) '${found.row.text}' [${found.row.left},${found.row.top}][${found.row.right},${found.row.bottom}]"
        is SpotFind.Scroll -> "scroll ${if (found.down) "down" else "up"}(${found.how}) '${found.row.text}'"
        SpotFind.AlreadyOn -> "already on"
        SpotFind.Nothing -> "nothing"
    }

    /**
     * 上一次截图认字:哪一页、画面的样子([TextReader.Shot.signature])、截图多大、认出来的结果([relative] 是截图上的像素;
     * 窗口滑进来的那一下位置、大小在变,画的时候按窗口此刻在屏幕上的位置换成屏幕坐标,见 [at])。
     */
    private class TextRead(val window: Int, val signature: IntArray, val width: Int, val height: Int, val relative: SpotFind) {
        /** 窗口此刻在 [bounds] 时画在哪。 */
        fun at(bounds: Rect): SpotFind = TextReader.place(relative, bounds, width, height)

        /** 同一张截图,认出来的结果换成 [found]。 */
        fun with(found: SpotFind) = TextRead(window, signature, width, height, found)
    }

    /**
     * 读不到节点树的设置页上截图认字(ADR 0065 补记)。只截这一页的窗口(安卓 14 起;闲晃自己的浮层不在里面),在本机认字,
     * 截图不存、不传。这种页连滚动事件也不发给闲晃,只能隔一会儿截一张看画面变没变:没变沿用上一次认的,变了再认。
     * 商店版没带认字、更早的系统不认。
     */
    private object TextReader {
        private const val SHOT_WAIT_MS = 2_000L
        private const val OCR_WAIT_MS = 4_000L
        /** 系统限制两次截图至少隔一会儿:平时隔这么久,太快被拒再等 [SHOT_RETRY_MS]。 */
        private const val SHOT_GAP_MS = 350L
        private const val SHOT_RETRY_MS = 1_000L
        private const val GRID_X = 24
        private const val GRID_Y = 48
        private const val GRID_SAMPLES = 4
        /** 开关在一行右边的这么多(十分之几)里。 */
        private const val SWITCH_PART = 4
        private var lastShot = 0L

        val usable: Boolean get() = !ai.xianhuang.agent.BuildConfig.STORE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        /** 截下的一张:位图(认完字或不用时还回去)和画面的粗样子。 */
        class Shot(val bitmap: android.graphics.Bitmap, val signature: IntArray)

        /** 截这一页的窗口;截不到为 null。 */
        suspend fun shoot(service: ScreenAccessibility, window: Int): Shot? {
            if (!usable) return null
            val bitmap = capture(service, window) ?: return null
            return try { Shot(bitmap, signature(bitmap)) } catch (e: Exception) { bitmap.recycle(); null }
        }

        /** 这一张和上一次认字的那张看上去一样(没滚动、没换内容;框住的那一行自己变了不算,见 [SpotOcr.sameScreen])。 */
        fun same(shot: Shot, last: TextRead): Boolean {
            if (shot.bitmap.width != last.width || shot.bitmap.height != last.height) return false
            val framed = (last.relative as? SpotFind.Frame)?.row
            return SpotOcr.sameScreen(last.signature, shot.signature, GRID_X, last.width, last.height, framed)
        }

        /**
         * 认这一张上的字、找那一行(用完还回位图);认不了为 null。找到的那一行开关已经开着(看颜色,[SpotOcr.looksOn])
         * 就当开着,不画。认字会还回位图,所以先留下右边开关那一截。
         */
        suspend fun recognize(shot: Shot, window: Int, spot: SettingsSpot, home: Boolean): TextRead? {
            val w = shot.bitmap.width
            val h = shot.bitmap.height
            val stripLeft = w - w * SWITCH_PART / 10
            val strip = runCatching { android.graphics.Bitmap.createBitmap(shot.bitmap, stripLeft, 0, w - stripLeft, h) }.getOrNull()
            try {
                val text = try {
                    withTimeoutOrNull(OCR_WAIT_MS) { ai.xianhuang.agent.cap.phone.a11y.PhoneOcr.read(shot.bitmap) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "text recognition failed: ${e.javaClass.simpleName}")
                    null
                } ?: return null
                // 认字给的是 0–999 的相对位置,换回截图上的像素
                fun x(n: Int) = (n * (w - 1) / 999.0).toInt()
                fun y(n: Int) = (n * (h - 1) / 999.0).toInt()
                val lines = text.map { SpotLine(it.text, x(it.bounds[0]), y(it.bounds[1]), x(it.bounds[2]), y(it.bounds[3])) }
                val found = SpotOcr.pick(lines, spot, 0, w, home) { row -> strip != null && switchOn(strip, stripLeft, row) }
                return TextRead(window, shot.signature, w, h, found)
            } finally {
                strip?.recycle()
            }
        }

        /**
         * 画面没变时再看一眼框住的那一行:开关被拨开了就当开着。框的是得先开着的总开关([SettingsSpot.thenVia])时为 null,
         * 要重认、接着指下一步;框的是通往它的那一行(ocr-via)不看开没开。
         */
        fun recheck(shot: Shot, last: TextRead, spot: SettingsSpot): TextRead? {
            val found = last.relative as? SpotFind.Frame ?: return last
            if (found.how != "ocr" || !switchOn(shot.bitmap, 0, found.row)) return last
            return if (spot.thenVia) null else last.with(SpotFind.AlreadyOn)
        }

        /** [bitmap] 是截图从 [offsetX] 起的那一截:那一行右边(开关在的那一截)、上下中间那一半,是不是开着的颜色。 */
        private fun switchOn(bitmap: android.graphics.Bitmap, offsetX: Int, row: SpotRow): Boolean = runCatching {
            val left = maxOf(row.right - (row.right - row.left) * SWITCH_PART / 10, offsetX) - offsetX
            val right = minOf(row.right - offsetX, bitmap.width)
            val quarter = (row.bottom - row.top) / 4
            val top = maxOf(row.top + quarter, 0)
            val bottom = minOf(row.bottom - quarter, bitmap.height)
            if (right <= left || bottom <= top) return@runCatching false
            val pixels = IntArray((right - left) * (bottom - top))
            bitmap.getPixels(pixels, 0, right - left, left, top, right - left, bottom - top)
            SpotOcr.looksOn(pixels)
        }.getOrDefault(false)

        /** 截图上的位置按窗口此刻在屏幕上的位置、大小换成屏幕坐标。 */
        fun place(found: SpotFind, b: Rect, w: Int, h: Int): SpotFind {
            if (found !is SpotFind.Frame) return found
            fun x(v: Int) = b.left + v * b.width() / w
            fun y(v: Int) = b.top + v * b.height() / h
            val r = found.row
            return found.copy(row = r.copy(left = x(r.left), top = y(r.top), right = x(r.right), bottom = y(r.bottom)))
        }

        /** 系统限制两次截图至少隔一会儿(太快报 [AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT]):自己先隔开,太快了再等一次。 */
        private suspend fun capture(service: ScreenAccessibility, window: Int): android.graphics.Bitmap? {
            for (gap in listOf(SHOT_GAP_MS, SHOT_RETRY_MS)) {
                val wait = lastShot + gap - SystemClock.elapsedRealtime()
                if (wait > 0) delay(wait)
                lastShot = SystemClock.elapsedRealtime()
                when (val shot = captureOnce(service, window)) {
                    is android.graphics.Bitmap -> return shot
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> Unit
                    else -> return null
                }
            }
            return null
        }

        /** 截到是位图,截不到是系统给的错误码(等不到为 null)。 */
        @android.annotation.SuppressLint("NewApi")
        private suspend fun captureOnce(service: ScreenAccessibility, window: Int): Any? = withTimeoutOrNull(SHOT_WAIT_MS) {
            kotlinx.coroutines.suspendCancellableCoroutine<Any?> { done ->
                service.takeScreenshotOfWindow(window, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val bitmap = runCatching {
                            result.hardwareBuffer.use { buffer ->
                                val hw = android.graphics.Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return@runCatching null
                                hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false).also { hw.recycle() }
                            }
                        }.getOrNull()
                        if (done.isActive) done.resumeWith(Result.success(bitmap)) else bitmap?.recycle()
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.i(TAG, "window screenshot failed: $errorCode")
                        if (done.isActive) done.resumeWith(Result.success(errorCode))
                    }
                })
            }
        }

        /** 画面的粗样子:切成 [GRID_X]×[GRID_Y] 格,每格取几个点的平均亮度。 */
        private fun signature(b: android.graphics.Bitmap): IntArray = IntArray(GRID_X * GRID_Y) { i ->
            val cx = i % GRID_X
            val cy = i / GRID_X
            var sum = 0
            for (k in 0 until GRID_SAMPLES * GRID_SAMPLES) {
                val x = ((cx * GRID_SAMPLES + k % GRID_SAMPLES) * 2 + 1) * b.width / (GRID_X * GRID_SAMPLES * 2)
                val y = ((cy * GRID_SAMPLES + k / GRID_SAMPLES) * 2 + 1) * b.height / (GRID_Y * GRID_SAMPLES * 2)
                val c = b.getPixel(x, y)
                sum += (android.graphics.Color.red(c) * 3 + android.graphics.Color.green(c) * 6 + android.graphics.Color.blue(c)) / 10
            }
            sum / (GRID_SAMPLES * GRID_SAMPLES)
        }
    }

    /** 用户正在用的那个应用窗口(通知栏、输入法这类不算);根节点读不到时 [Page.root] 为 null。 */
    private fun topPage(service: ScreenAccessibility): Page? = runCatching {
        val w = service.windowsOn(Display.DEFAULT_DISPLAY)
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .let { ws -> ws.firstOrNull { it.isActive } ?: ws.firstOrNull { it.isFocused } } ?: return@runCatching null
        Page(w.id, Rect().also(w::getBoundsInScreen), runCatching { w.root }.getOrNull())
    }.getOrNull()

    /** 把这一页的无障碍节点抄成纯数据([MAX_NODES] 个为止)。 */
    private fun snapshot(root: AccessibilityNodeInfo): SpotNode {
        var budget = MAX_NODES
        fun copy(n: AccessibilityNodeInfo, depth: Int): SpotNode {
            budget--
            val r = Rect().also(n::getBoundsInScreen)
            val kids = ArrayList<SpotNode>()
            if (depth < MAX_DEPTH) for (i in 0 until n.childCount) {
                if (budget <= 0) break
                n.getChild(i)?.let { kids += copy(it, depth + 1) }
            }
            @Suppress("DEPRECATION")
            return SpotNode(n.text?.toString(), n.contentDescription?.toString(), n.className?.toString().orEmpty(), n.viewIdResourceName,
                SpotRect(r.left, r.top, r.right, r.bottom), n.isClickable, n.isCheckable, n.isChecked, n.isVisibleToUser, kids,
                // 还能往前或往后滚:内容比露出来的多
                scrollable = n.isScrollable || n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD })
        }
        return copy(root, 0)
    }

    /** 画框、提示滑动的浮层窗口;只在主线程动。 */
    private object Frame {
        private var overlay: OverlayWindow? = null
        /** 现在画着的(没画为 null)。 */
        private var current: SpotShown? = null

        /** 让屏上画的和 [want] 一致([want] 为 null 时什么都不画);[view] 是那一页在屏幕上的位置。 */
        fun sync(service: ScreenAccessibility, want: SpotShown?, view: Rect?) {
            if (want == current) return
            close()
            if (want == null || view == null) return
            val density = service.resources.displayMetrics.density
            overlay = when (val found = want.found) {
                is SpotFind.Frame -> ring(service, found.row, density)
                is SpotFind.Scroll -> edge(service, found.down, view, density)
                else -> null
            }
            if (overlay != null) current = want
        }

        private fun ring(service: ScreenAccessibility, row: SpotRow, density: Float): OverlayWindow? {
            val pad = (PAD_DP * density).toInt()
            val label = (LABEL_DP * density).toInt()
            // 「点这里」放在框上面;上面没地方(贴着状态栏)就放下面
            val above = row.top - pad - label > (STATUS_DP * density).toInt()
            val y = if (above) row.top - pad - label else row.top - pad
            val x = maxOf(0, row.left - pad)
            val width = minOf(row.right + pad, service.overlays().area().width) - x
            val height = row.bottom - row.top + 2 * pad
            return service.overlays().open(OverlayPlacement(Gravity.TOP or Gravity.START, x, maxOf(0, y)), touchable = false) {
                SpotFrame(height, label, above)
            }?.also { it.setSize(width, height + label) }
        }

        /** 目标不在屏幕上:在这一页的下边(或上边)居中写「往下滑」「往上滑」。 */
        private fun edge(service: ScreenAccessibility, down: Boolean, view: Rect, density: Float): OverlayWindow? {
            val screen = service.overlays().area()
            val margin = (EDGE_DP * density).toInt()
            val placement = if (down) OverlayPlacement(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, maxOf(screen.insetBottom, screen.height - view.bottom) + margin)
                else OverlayPlacement(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, maxOf(screen.insetTop, view.top) + (EDGE_TOP_DP * density).toInt())
            return service.overlays().open(placement, touchable = false) { ScrollHint(down) }
        }

        fun close() {
            runCatching { overlay?.close() }
            overlay = null
            current = null
        }
    }

    private const val PAD_DP = 4
    private const val LABEL_DP = 26
    private const val STATUS_DP = 32
    /** 「往下滑」离这一页下边多远(让开手势条)。 */
    private const val EDGE_DP = 56
    /** 「往上滑」离这一页上边多远(让开标题栏)。 */
    private const val EDGE_TOP_DP = 120
    private val ACCENT = Color(0xFFFF6A00)

    @Composable
    private fun SpotFrame(heightPx: Int, labelPx: Int, above: Boolean) {
        val d = LocalDensity.current
        // 宽由窗口定(见 ring:按行的宽定死窗口大小)
        Column(Modifier.fillMaxWidth()) {
            if (above) Hint(labelPx)
            Box(Modifier.fillMaxWidth().height(with(d) { heightPx.toDp() }).border(3.dp, ACCENT, RoundedCornerShape(10.dp)))
            if (!above) Hint(labelPx)
        }
    }

    @Composable
    private fun Hint(heightPx: Int) {
        val d = LocalDensity.current
        Box(Modifier.height(with(d) { heightPx.toDp() }).background(ACCENT, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center) {
            Text(tr(R.string.settings_spot_hint), color = Color.White, fontSize = 13.sp)
        }
    }

    @Composable
    private fun ScrollHint(down: Boolean) {
        Box(Modifier.background(ACCENT, RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text((if (down) "↓ " else "↑ ") + tr(if (down) R.string.settings_spot_scroll_down else R.string.settings_spot_scroll_up),
                color = Color.White, fontSize = 14.sp)
        }
    }
}
