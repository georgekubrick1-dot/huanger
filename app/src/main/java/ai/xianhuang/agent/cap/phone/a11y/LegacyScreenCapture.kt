package ai.xianhuang.agent.cap.phone.a11y

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import ai.xianhuang.agent.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** API 29 没有无障碍截图;每次通过系统录屏授权截一帧,不复用授权、不保存画面。 */
internal object LegacyScreenCapture {
    private data class Request(val id: String, val result: CompletableDeferred<ScreenAccessibility.MainShot>)
    private val lock = Mutex()
    @Volatile private var pending: Request? = null
    const val REQUEST = "capture-request"

    suspend fun capture(context: Context): ScreenAccessibility.MainShot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
        lock.withLock {
            val request = Request(UUID.randomUUID().toString(), CompletableDeferred())
            pending = request
            try {
                context.startActivity(Intent(context, ScreenCaptureActivity::class.java)
                    .putExtra(REQUEST, request.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                withTimeoutOrNull(60_000) { request.result.await() } ?: ScreenAccessibility.MainShot.Failed(-1)
            } finally {
                pending = null
                request.result.cancel()
                ScreenCaptureService.cancel(request.id)
            }
        }
    }

    fun waiting(id: String?): Boolean = pending?.let { it.id == id && it.result.isActive } == true

    fun complete(id: String?, shot: ScreenAccessibility.MainShot) {
        val request = pending
        if (request?.id != id || request?.result?.complete(shot) != true) {
            (shot as? ScreenAccessibility.MainShot.Ok)?.bitmap?.recycle()
        }
    }
}

/** 只接受本进程发起的截屏请求,授权结果只交给未导出的单帧服务。 */
class ScreenCaptureActivity : ComponentActivity() {
    private val id get() = intent.getStringExtra(LegacyScreenCapture.REQUEST)
    private val handler = Handler(Looper.getMainLooper())
    private val request = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null && LegacyScreenCapture.waiting(id)) {
            try {
                startForegroundService(Intent(this, ScreenCaptureService::class.java)
                    .putExtra(LegacyScreenCapture.REQUEST, id).putExtra("grant", data))
            } catch (_: RuntimeException) {
                LegacyScreenCapture.complete(id, ScreenAccessibility.MainShot.Failed(-1))
            }
        } else LegacyScreenCapture.complete(id, ScreenAccessibility.MainShot.Failed(-1))
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!LegacyScreenCapture.waiting(id)) { finish(); return }
        handler.postDelayed({
            LegacyScreenCapture.complete(id, ScreenAccessibility.MainShot.Failed(-1))
            finish()
        }, 60_000)
        if (savedInstanceState == null) {
            request.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}

/** 授权后才启动;无论成功、撤销、超时还是取消都释放录屏与虚拟显示。 */
class ScreenCaptureService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var requestId: String? = null
    private var finished = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        active = this
        release()
        finished = false
        requestId = intent?.getStringExtra(LegacyScreenCapture.REQUEST)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.screen_capture_title), NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.screen_capture_title)).setOngoing(true).build()
        startForeground(0x29CA, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        @Suppress("DEPRECATION")
        val grant = intent?.getParcelableExtra<Intent>("grant")
        if (grant == null || !LegacyScreenCapture.waiting(requestId)) { finish(null); return START_NOT_STICKY }
        try {
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, grant)
            if (p == null) { finish(null); return START_NOT_STICKY }
            projection = p
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { if (projection === p) finish(null) }
            }, handler)
            // 等系统授权页和透明 Activity 退场,不把授权框截进用户请求的画面。
            handler.postDelayed({ if (!finished) startCapture(p) }, 350)
            handler.postDelayed({ finish(null) }, 5_000)
        } catch (_: RuntimeException) { finish(null) }
        return START_NOT_STICKY
    }

    private fun startCapture(p: MediaProjection) {
        try {
            val metrics = resources.displayMetrics
            val size = android.graphics.Point()
            @Suppress("DEPRECATION")
            getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealSize(size)
            val images = ImageReader.newInstance(size.x, size.y, PixelFormat.RGBA_8888, 2)
            reader = images
            images.setOnImageAvailableListener({ source ->
                val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                val bitmap = try {
                    image.use {
                        if (finished) return@setOnImageAvailableListener
                        val plane = it.planes[0]
                        val padded = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, it.height, Bitmap.Config.ARGB_8888)
                        val cropped = try {
                            padded.copyPixelsFromBuffer(plane.buffer)
                            Bitmap.createBitmap(padded, 0, 0, it.width, it.height)
                        } catch (e: RuntimeException) { padded.recycle(); throw e }
                        if (cropped !== padded) padded.recycle()
                        cropped
                    }
                } catch (_: RuntimeException) { null }
                finish(bitmap)
            }, handler)
            display = p.createVirtualDisplay("Huanger user screenshot", size.x, size.y, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, images.surface, null, handler)
        } catch (_: RuntimeException) { finish(null) }
    }

    private fun finish(bitmap: Bitmap?) {
        if (finished) { bitmap?.recycle(); return }
        finished = true
        release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        LegacyScreenCapture.complete(requestId, bitmap?.let(ScreenAccessibility.MainShot::Ok) ?: ScreenAccessibility.MainShot.Failed(-1))
    }

    private fun release() {
        handler.removeCallbacksAndMessages(null)
        reader?.setOnImageAvailableListener(null, null)
        display?.release()
        display = null
        reader?.close()
        reader = null
        val old = projection
        projection = null
        old?.stop()
    }

    override fun onDestroy() {
        if (active === this) active = null
        finished = true
        release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "user-screen-capture"
        private var active: ScreenCaptureService? = null
        internal fun cancel(id: String) { active?.takeIf { it.requestId == id }?.finish(null) }
    }
}
