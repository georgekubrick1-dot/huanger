package ai.xianhuang.agent.cap.phone.display

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import ai.xianhuang.agent.media.copyStridedFrame
import ai.xianhuang.agent.shell.IHuangerShell
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream

/**
 * Agent 专用的虚拟屏。画面输出到本进程的 ImageReader,截图不依赖无障碍截图接口。
 * 帧处理限速到 ≤10 帧/秒(用户亲手操作时 [live] 放宽到约 30 帧/秒):来帧时若离上次处理不足 100ms 就延后到期再取最新一帧,
 * 期间旧帧由 acquireLatestImage 丢弃。
 */
class AgentDisplay(
    private val shell: IHuangerShell,
    private val bufferWidth: Int,
    private val bufferHeight: Int,
    dpi: Int,
    private val displayManager: DisplayManager,
    /**
     * 副屏生命周期事件([DisplayLifecycle] 的名字 + 字段),交给任务写进运行记录。在帧线程或调用线程上调,不要在里面做慢事。
     */
    private val lifecycle: (name: String, fields: Map<String, Any?>) -> Unit = { _, _ -> },
    /** 为什么建这块屏:first_use(第一次用到)、rebuild(出不了帧重建)。 */
    createReason: String = "first_use",
    val foreground: Boolean = false,
) {
    private val thread = HandlerThread("agent-display").apply { start() }
    private val handler = Handler(thread.looper)
    private val reader = ImageReader.newInstance(bufferWidth, bufferHeight, PixelFormat.RGBA_8888, 2)
    /**
     * 接管期间接管屏单独画进来的 ImageReader(见 [beginTakeover]);不接管、或助手太旧只能换 Surface 时为 null。
     * 小窗、截图只取 [activeReader] 的帧;另一路来的帧直接丢掉。
     */
    private var takeoverReader: ImageReader? = null
    @Volatile private var activeReader: ImageReader = reader

    /** 这块屏的屏号:任务、画面、收尾都按它记。App 现在实际在哪块屏上看 [contentDisplayId]。 */
    val displayId: Int

    /**
     * App 现在实际所在的屏:平时就是 [displayId];用户接管期间是接管屏([beginTakeover]),画面仍从这块屏的 Surface 出来。
     * 读屏、点按、启动、无障碍事件都要按它找。
     */
    @Volatile var contentDisplayId: Int = -1
        private set

    /**
     * 用户在小窗里亲手操作开始:换到能拿输入焦点的接管屏(见 IHuangerShell.beginTakeover),点输入框弹得出输入法。
     * 换不成时留在原屏(键盘弹不出,但不会弹了打不进字)。在 IO 线程调。
     */
    fun beginTakeover(): Int {
        if (released || foreground) return contentDisplayId
        val tasks = tasksOn(displayId)
        val id = takeoverOnOwnReader() ?: runCatching { shell.beginTakeover(displayId) }.getOrDefault(-1)
        if (id > 0) contentDisplayId = id
        resetFrameStats()
        emit(DisplayLifecycle.SURFACE_BOUND, "content" to contentDisplayId, "reason" to if (id > 0) "takeover" else "takeover_failed")
        if (id > 0 && id != displayId) movedAll(tasks, displayId, id, "takeover")
        return contentDisplayId
    }

    /**
     * 接管屏画进单独的 ImageReader,原屏的 Surface 不动(有的机器上 Surface 换了生产方就不再出帧:联想 TB 安卓 16,小窗白屏)。
     * 返回接管后的屏号;助手太旧(没有 beginTakeoverOn:调不通或返回 0)或这条路失败时返回 null,调用方退回换 Surface 的老做法。
     */
    private fun takeoverOnOwnReader(): Int? {
        val r = runCatching { ImageReader.newInstance(bufferWidth, bufferHeight, PixelFormat.RGBA_8888, 2) }.getOrNull() ?: return null
        r.setOnImageAvailableListener(::onImage, handler)
        // 先切过去:接管屏一建好就出第一帧,静止页面之后可能不再来帧,不能丢
        activeReader = r
        val id = try { shell.beginTakeoverOn(displayId, r.surface) } catch (t: Throwable) {
            android.util.Log.w("AgentDisplay", "beginTakeoverOn unavailable, falling back: ${t.javaClass.simpleName}")
            0
        }
        val route = TakeoverRoute.of(id, displayId, released)
        if (route != TakeoverRoute.OWN_READER) {
            // 没建接管屏(不需要、旧助手、失败):这一路不用;不需要换屏时 id 就是原屏,照样有效
            activeReader = reader
            handler.post { r.close(); schedule() }
            return if (route == TakeoverRoute.SAME_DISPLAY) id else null
        }
        handler.post { takeoverReader = r; schedule() }
        return id
    }

    /** 帧来了:只处理此刻在用的那一路,另一路的直接丢,免得切回来时先看到旧画面。 */
    private fun onImage(r: ImageReader) {
        if (r === activeReader) schedule() else runCatching { r.acquireLatestImage()?.close() }
    }

    /** 亲手操作结束:焦点、输入法回主屏,任务回到这块屏。可重复调。在 IO 线程调。返回这次有没有把任务挪回来(挪回来就该重画)。 */
    fun endTakeover(): Boolean {
        if (foreground) return false
        val from = contentDisplayId
        val tasks = if (from != displayId) tasksOn(from) else emptyList()
        return try {
            runCatching { shell.endTakeover(displayId) }
            handler.post {
                activeReader = reader
                takeoverReader?.close()
                takeoverReader = null
                schedule()
            }
            if (tasks.isNotEmpty() && !released) movedAll(tasks, from, displayId, "handback")
            tasks.isNotEmpty()
        } finally {
            val was = contentDisplayId
            contentDisplayId = displayId
            resetFrameStats()
            if (!released) emit(DisplayLifecycle.SURFACE_BOUND, "content" to displayId, "from" to was, "reason" to "handback")
        }
    }

    // ImageReader 始终是建屏时的物理尺寸;应用的逻辑坐标随虚拟屏旋转,与主屏的方向无关。
    private val geometry get() = DisplayFrameGeometry(bufferWidth, bufferHeight,
        displayManager.getDisplay(contentDisplayId)?.rotation ?: displayManager.getDisplay(displayId)?.rotation ?: Surface.ROTATION_0)
    val width: Int get() = geometry.width
    val height: Int get() = geometry.height

    private val _frames = MutableStateFlow<Bitmap?>(null)
    /** 实时画面:限速 ≤10 帧/秒,缩到短边 ≤360;[highResPreview] 打开时短边用 1080(不超过屏幕实际短边)。 */
    val frames: StateFlow<Bitmap?> = _frames.asStateFlow()

    private val _black = MutableStateFlow(false)
    /**
     * 画面此刻连着 [BlackRun.THRESHOLD] 帧以上全黑(只是观察,不遮任何东西)。任务据此去认是不是哪个 App 自己设了 FLAG_SECURE,
     * 小窗上用文字说明「这一页是 X App 自己禁止截屏」,不让用户以为是闲晃把屏幕盖黑了。
     */
    val black: StateFlow<Boolean> = _black.asStateFlow()

    private val _preview = MutableStateFlow<Bitmap?>(null)
    private val previewHold = PreviewHold<Bitmap>()
    /**
     * 给小窗、胶囊看的画面:和 [frames] 一样,只是「这一段黑」还没认完([settleBlack] 之前)时留着上一张不黑的,
     * 不先闪几帧纯黑(见 [PreviewHold])。读屏、截图仍用 [frames]。
     */
    val previewFrames: StateFlow<Bitmap?> = _preview.asStateFlow()

    /** 任务认完了这一段黑(是哪个 App 禁止截屏,或认不出、放占位):小窗照实放此刻的画面。 */
    fun settleBlack() { if (!released) handler.post { _preview.value = previewHold.settle() } }

    private fun publish(frame: Bitmap?, black: Boolean) {
        _frames.value = frame
        _preview.value = previewHold.frame(frame, black)
    }

    /**
     * 要高清预览:小画面拉满时打开,收回去就关。平时只出 360 的小图,小窗省内存;
     * 切换时按手上最后一帧马上重出一张,不用等画面变化(静止的页面不会再来新帧)。
     */
    @Volatile var highResPreview: Boolean = false
        set(on) {
            if (field == on) return
            field = on
            if (!released) handler.post { republish() }
        }

    /**
     * 用户正在小窗里亲手操作:帧不再限到 10 帧/秒,改为约 30 帧/秒并出高清,跟手。交还后恢复。
     */
    @Volatile var live: Boolean = false
        set(on) {
            if (field == on) return
            field = on
            if (!released) handler.post { republish() }
        }

    private val frameLock = Any()
    private var fullFrame: Bitmap? = null // 带行填充的整帧,宽 = rowStride / pixelStride
    private var scratch: java.nio.ByteBuffer? = null // 缓冲比整帧短时垫用,只在帧线程上动
    private var hasFrame = false
    private var frameGeometry = DisplayFrameGeometry(bufferWidth, bufferHeight, Surface.ROTATION_0)
    private var lastProcessedAt = 0L
    private var pending = false
    @Volatile private var released = false

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    // 出帧统计(帧线程写、别处读);要在 init 之前初始化:init 里排进去的帧可能马上就处理
    private val blackRun = BlackRun()
    @Volatile private var goodFrames = 0
    @Volatile private var blackFrames = 0
    @Volatile private var lastBlack: Boolean? = null
    @Volatile private var lastFrameAt = 0L
    /** 每来一帧加一;安静检查据此认出「之后再没来新帧」。 */
    @Volatile private var frameSeq = 0L

    private val process = Runnable {
        pending = false
        lastProcessedAt = SystemClock.uptimeMillis()
        processLatest()
    }

    init {
        val id = try {
            if (foreground) android.view.Display.DEFAULT_DISPLAY else shell.createDisplay(reader.surface, bufferWidth, bufferHeight, dpi)
        } catch (t: Throwable) {
            closeLocal()
            throw t
        }
        if (id < 0) {
            closeLocal()
            throw IllegalStateException("createDisplay failed")
        }
        displayId = id
        contentDisplayId = id
        emit(if (foreground) "foreground_attached" else DisplayLifecycle.CREATED, "size" to "${bufferWidth}x$bufferHeight", "dpi" to dpi, "reason" to createReason)
        emit(DisplayLifecycle.SURFACE_BOUND, "content" to id, "reason" to "created")
        reader.setOnImageAvailableListener(::onImage, handler)
        // 建屏期间可能已经有帧排进来;先有正确的屏号,再处理这些帧。
        handler.post { schedule() }
    }

    private fun schedule() {
        if (pending || released) return
        pending = true
        val wait = lastProcessedAt + (if (live) LIVE_INTERVAL_MS else FRAME_INTERVAL_MS) - SystemClock.uptimeMillis()
        if (wait > 0) handler.postDelayed(process, wait) else handler.post(process)
    }

    private fun processLatest() {
        if (released) return
        val image = try {
            activeReader.acquireLatestImage()
        } catch (t: Throwable) {
            // 没拿到新帧:留下取帧失败的证据,不把旧帧当新帧
            android.util.Log.w("AgentDisplay", "acquireLatestImage failed: ${t.javaClass.simpleName}", t)
            null
        } ?: return
        try {
            val plane = image.planes[0]
            val strideWidth = plane.rowStride / plane.pixelStride
            val capturedGeometry = geometry
            synchronized(frameLock) {
                var bmp = fullFrame
                if (bmp == null || bmp.width != strideWidth) {
                    bmp?.recycle()
                    bmp = Bitmap.createBitmap(strideWidth, bufferHeight, Bitmap.Config.ARGB_8888)
                    fullFrame = bmp
                }
                // 最后一行可能不带填充,缓冲比整块位图短:直接拷会抛异常,copyStridedFrame 先垫等长的缓冲(移植 Mika 397d67397)
                scratch = copyStridedFrame(bmp!!, plane.buffer, scratch)
                // 副屏合成出来的画面本来就是不透明的;有的机型(荣耀 X60 GT)缓冲区里 alpha 会是 0,按带透明度画出来就是一块白框。
                // 按不透明处理:只看 RGB(见 [opaqueFrame])
                bmp.setHasAlpha(false)
                if (DebugBlackFrames.active(displayId)) bmp.eraseColor(android.graphics.Color.BLACK)
                hasFrame = true
                frameGeometry = capturedGeometry
                val shown = preview(bmp, capturedGeometry)
                val black = runCatching { FrameMath.isBlack(shown.width, shown.height, shown::getPixel) }.getOrDefault(false)
                publish(shown, black)
                noteFrame(black)
            }
        } finally {
            image.close()
        }
    }

    private fun preview(bmp: Bitmap, g: DisplayFrameGeometry): Bitmap =
        uprightDisplayFrame(bmp, g, g.previewWidth(g.previewShortSide(highResPreview || live)), paint)

    /**
     * 按手上最后一帧马上重出一张预览,不等新帧:静止的页面不会再来新帧。
     * 预览从占位(用户禁用的 App)放回真画面时用(0.6.14 RC0 荣耀 X60 GT:重新允许后小窗一直空白)。
     */
    fun republishLatest() { if (!released) handler.post { republish() } }

    /** 按最后一帧换个清晰度重出预览(在帧线程上)。 */
    private fun republish() {
        if (released) return
        synchronized(frameLock) {
            val bmp = fullFrame
            if (hasFrame && bmp != null) publish(preview(bmp, frameGeometry), lastBlack == true)
        }
    }

    /** 接收 Android 主屏截图；失败清掉旧帧，不能把旧内容冒充当前画面。接管不创建或移动任何屏幕。 */
    fun acceptMainFrame(bitmap: Bitmap?) {
        if (!foreground || released) { bitmap?.recycle(); return }
        synchronized(frameLock) {
            fullFrame?.recycle()
            fullFrame = bitmap
            hasFrame = bitmap != null
            if (bitmap == null) publish(null, false) else {
                frameGeometry = DisplayFrameGeometry(bitmap.width, bitmap.height, Surface.ROTATION_0)
                publish(preview(bitmap, frameGeometry), false)
                noteFrame(false)
            }
        }
    }

    /** 最新一帧的整幅 PNG;还没收到画面时返回 null。 */
    fun latestFramePng(): ByteArray? {
        val crop = latestFrameBitmap() ?: return null
        return try {
            ByteArrayOutputStream().also { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            crop.recycle()
        }
    }

    /** OCR 使用原始尺寸的画面副本，避免 PNG 编码和解码；调用方负责 recycle。 */
    fun latestFrameBitmap(): Bitmap? = synchronized(frameLock) {
        val bmp = fullFrame
        if (!hasFrame || bmp == null) null else uprightDisplayFrame(bmp, frameGeometry, paint = paint)
    }

    // ---------- 出帧核对 ----------


    /** 换了画画的屏(接管、交回)后从头数:之前那块屏的帧不算。 */
    private fun resetFrameStats() {
        goodFrames = 0; blackFrames = 0; lastBlack = null; lastFrameAt = 0L; frameSeq++
        synchronized(blackRun) { blackRun.next(false) }
        previewHold.reset()
    }

    private fun noteFrame(black: Boolean) {
        lastFrameAt = SystemClock.uptimeMillis()
        lastBlack = black
        if (black) { blackFrames++; goodFrames = 0 } else { goodFrames++; blackFrames = 0 }
        val seq = ++frameSeq
        val report = synchronized(blackRun) { blackRun.next(black) }
        if (!black) _black.value = false else if (report) reportBlack("frames")
        // 静止的黑页面(App 自己设了 FLAG_SECURE)只来一两帧就不再来新帧,数不到门槛:安静一会儿还是这一帧,也算连着全黑
        if (black && !report && !released) handler.postDelayed({
            if (!released && frameSeq == seq && synchronized(blackRun) { blackRun.quiet() }) reportBlack("quiet")
        }, BlackRun.QUIET_MS)
        // 按时间兜底:一段黑从开头算起 [BlackRun.HOLD_MS] 后还是黑的就报,不等数够帧、也不等安静
        val start = synchronized(blackRun) { if (black && blackRun.run == 1) blackRun.segment else null }
        if (start != null && !report && !released) handler.postDelayed({
            if (!released && lastBlack == true && synchronized(blackRun) { blackRun.held(start) }) reportBlack("held")
        }, BlackRun.HOLD_MS)
    }

    /** 这一段黑报一次:小窗据此去认是不是哪个 App 自己禁止截屏;黑的时候前台是谁,同一段黑只问一次助手。 */
    private fun reportBlack(why: String) {
        _black.value = true
        val content = contentDisplayId
        val task = runCatching { shell.topTaskId(content) }.getOrDefault(-1)
        val pkg = if (task >= 0) runCatching { shell.packageOfTask(task) }.getOrNull() else null
        emit(DisplayLifecycle.FRAME_BLACK, "content" to content, "frames" to synchronized(blackRun) { blackRun.run }, "why" to why,
            "package" to pkg, "task" to task, "live" to live)
    }

    /**
     * 等这块屏证明能出帧(规则见 [FrameReady]),阻塞调用线程,最多 [FrameReady.TIMEOUT_MS]。不在主线程、帧线程上调。
     * 新帧只在画面变化时来:先按最后一帧重出一次预览,静止页面也有一帧可看。
     */
    fun awaitFrameReady(timeoutMs: Long = FrameReady.TIMEOUT_MS): FrameReady.Verdict {
        if (released) return FrameReady.Verdict.NO_FRAME
        val start = SystemClock.uptimeMillis()
        while (true) {
            val now = SystemClock.uptimeMillis()
            val v = FrameReady.decide(goodFrames, lastBlack,
                if (lastFrameAt == 0L) 0 else now - lastFrameAt, now - start, timeoutMs = timeoutMs)
            if (v != FrameReady.Verdict.WAIT || released) return if (released) FrameReady.Verdict.NO_FRAME else v
            Thread.sleep(FrameReady.POLL_MS)
        }
    }

    /** [id] 上的任务号,最上面的在前;读不到为空。 */
    private fun tasksOn(id: Int): List<Int> = runCatching { shell.tasksOnDisplay(id)?.toList() }.getOrNull().orEmpty()

    /** 记下 [tasks] 从 [from] 挪到 [to](只记真的到了 [to] 的)。 */
    private fun movedAll(tasks: List<Int>, from: Int, to: Int, reason: String) {
        val now = tasksOn(to).toSet()
        for (t in tasks) if (t in now) taskMoved(t, from, to, reason)
    }

    /** 记一笔 task_moved;包名问助手。 */
    fun taskMoved(task: Int, from: Int, to: Int, reason: String, pkg: String? = null) {
        val p = pkg ?: runCatching { shell.packageOfTask(task) }.getOrNull()
        emit(DisplayLifecycle.TASK_MOVED, "package" to p, "task" to task, "from" to from, "to" to to, "reason" to reason)
    }

    /** 记一笔出帧核对的结论(开始录制、接管、交回时由任务调)。 */
    fun noteFrameCheck(phase: String, verdict: FrameReady.Verdict, waitedMs: Long, action: String? = null) {
        emit(DisplayLifecycle.FRAME_CHECK, "content" to contentDisplayId, "result" to verdict.name.lowercase(),
            "phase" to phase, "waitedMs" to waitedMs, "action" to action)
    }

    private fun emit(name: String, vararg fields: Pair<String, Any?>) {
        runCatching { lifecycle(name, linkedMapOf<String, Any?>("display" to displayId).apply { fields.forEach { put(it.first, it.second) } }) }
    }

    fun release() = releaseFor("task_end")

    /** 放掉这块屏;[reason] 写进 display_released(task_end、rebuild)。 */
    fun releaseFor(reason: String) {
        if (released) return
        released = true
        emit(DisplayLifecycle.RELEASED, "content" to contentDisplayId, "reason" to reason)
        // releaseDisplay 自己会先收掉接管屏(焦点回主屏)
        if (!foreground) runCatching { shell.releaseDisplay(displayId) }
        contentDisplayId = displayId
        closeLocal()
        publish(null, false)
    }

    private fun closeLocal() {
        released = true
        handler.removeCallbacksAndMessages(null)
        // 在帧线程上收尾,避免与正在处理的帧并发
        handler.post {
            reader.close()
            takeoverReader?.close()
            takeoverReader = null
            synchronized(frameLock) {
                fullFrame?.recycle()
                fullFrame = null
                hasFrame = false
            }
        }
        thread.quitSafely()
    }

    private companion object {
        const val FRAME_INTERVAL_MS = 100L
        const val LIVE_INTERVAL_MS = 33L
    }
}
