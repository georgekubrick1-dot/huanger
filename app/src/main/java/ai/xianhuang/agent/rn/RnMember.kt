package ai.xianhuang.agent.rn

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import ai.xianhuang.agent.core.biz.MediaPurpose
import ai.xianhuang.agent.core.general.LocationResult
import ai.xianhuang.agent.location.AndroidLocationSource
import ai.xianhuang.agent.ui.AttachFiles
import ai.xianhuang.agent.ui.biz.BizPage
import ai.xianhuang.agent.core.geo.Gcj02
import ai.xianhuang.agent.ui.biz.NetImages
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume

/**
 * 「我的」与会员、情报站的 RN 页(`rn/src/pages/me/`、`rn/src/pages/membership/`)经原生桥要用的本机能力:
 * 选图(或拍照)并压成 JPEG、把选好的图传到后端换 mediaId(头像、主页封面、投稿图片)、投稿取位置(GCJ-02 加地址)。
 * 选图、压图、上传、定位全照 Compose(`rememberImagePicker`、`BizApiPages.uploadAvatar/uploadTipImage/tipSpot`),
 * JS 只拿到本机缓存里的 `file://` 地址和 mediaId,碰不到别的文件。
 */
object RnMember {
    /** 页面能上传的用途;别的(私聊图片、路线封面、反馈附件)不从这里传。 */
    private val purposes = mapOf(
        "AVATAR" to MediaPurpose.AVATAR,
        "PROFILE_COVER" to MediaPurpose.PROFILE_COVER,
        "SHOP_TIP_IMAGE" to MediaPurpose.SHOP_TIP_IMAGE,
        "PERSONA_FACE" to MediaPurpose.PERSONA_FACE,
    )

    fun purpose(name: String): MediaPurpose? = purposes[name]

    private const val DIR = "rn-picks"
    private val fileName = Regex("^[0-9a-f-]{36}\\.jpg$")
    /** 缓存的图留一天(上传、显示都在这期间用完)。 */
    private const val KEEP_MS = 24 * 3600 * 1000L

    fun dir(context: Context): File = File(context.cacheDir, DIR)

    /** `pickImage` 给出的 `file://` 地址 → 文件;不是本机这个缓存目录里、名字不对的一律 null(防止页面读别的文件)。 */
    fun fileOf(root: File, uri: String): File? {
        val path = uri.removePrefix("file://").takeIf { uri.startsWith("file://") } ?: return null
        val f = File(path)
        if (f.parentFile?.canonicalPath != root.canonicalPath || !fileName.matches(f.name)) return null
        return f
    }

    /** 系统照片选择器(不要权限)选一张;取消为 null。要在主线程调。 */
    suspend fun pick(activity: ComponentActivity): Uri? = suspendCancellableCoroutine { cont ->
        val holder = arrayOfNulls<ActivityResultLauncher<PickVisualMediaRequest>>(1)
        val launcher = activity.activityResultRegistry.register("rn-pick-${UUID.randomUUID()}", ActivityResultContracts.PickVisualMedia()) { uri ->
            holder[0]?.unregister()
            if (cont.isActive) cont.resume(uri)
        }
        holder[0] = launcher
        cont.invokeOnCancellation { launcher.unregister() }
        launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    /** 前置镜头只是系统相机的兼容提示,厂商可以忽略;输出与 URI 授权沿用 TakePicture。 */
    internal class SelfiePicture : ActivityResultContracts.TakePicture() {
        override fun createIntent(context: Context, input: Uri): Intent =
            super.createIntent(context, input).apply {
                putExtra("android.intent.extras.CAMERA_FACING", 1)
                putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
            }
    }

    /** 系统相机优先自拍,写进 [target](不要相机权限);拍成了为 true。要在主线程调,没有相机抛 ActivityNotFoundException。 */
    suspend fun shoot(activity: ComponentActivity, target: Uri): Boolean = suspendCancellableCoroutine { cont ->
        val holder = arrayOfNulls<ActivityResultLauncher<Uri>>(1)
        val launcher = activity.activityResultRegistry.register("rn-shoot-${UUID.randomUUID()}", SelfiePicture()) { ok ->
            holder[0]?.unregister()
            if (cont.isActive) cont.resume(ok)
        }
        holder[0] = launcher
        cont.invokeOnCancellation { launcher.unregister() }
        try { launcher.launch(target) } catch (e: Exception) { launcher.unregister(); throw e }
    }

    /** 读出选好的图压成 JPEG(长边 ≤1600、质量 85,同 Compose `readJpeg`)存进缓存,返回 `file://` 地址;读不出为 null。 */
    fun saveJpeg(context: Context, uri: Uri): String? {
        val root = dir(context).apply { mkdirs() }
        val now = System.currentTimeMillis()
        root.listFiles()?.filter { now - it.lastModified() > KEEP_MS }?.forEach { it.delete() }
        val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val bmp = NetImages.decode(raw, 1600) ?: return null
        val bytes = ByteArrayOutputStream().use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 85, out); out.toByteArray() }
        val f = File(root, "${UUID.randomUUID()}.jpg")
        f.writeBytes(bytes)
        return "file://${f.absolutePath}"
    }

    /** 投稿位置:手机给的 WGS-84 换成 GCJ-02(后端与高德要的),带地址;没权限、定不到为 null(同 `BizApiPages.tipSpot`)。 */
    suspend fun tipSpot(context: Context): Triple<Double, Double, String?>? {
        val l = (AndroidLocationSource(context, purpose = ai.xianhuang.agent.location.LocationPurpose.General).current() as? LocationResult.Ok)?.location
            ?: return null
        val (lat, lng) = Gcj02.fromWgs84(l.latitude, l.longitude)
        return Triple(lat, lng, l.address)
    }

    fun okBody(mediaId: String): String = buildJsonObject { put("mediaId", mediaId) }.toString()

    /** 同后端统一错误格式,JS 那边 `errorOf` 照常解析。 */
    fun errorBody(code: String, message: String): String =
        buildJsonObject { put("error", buildJsonObject { put("code", code); put("message", message) }) }.toString()
}

/** `XhHostModule` 里「我的」那几个桥方法的实现(结果经 Promise 回 JS)。 */
internal class RnMemberBridge(private val react: com.facebook.react.bridge.ReactApplicationContext, private val scope: kotlinx.coroutines.CoroutineScope) {
    private val app = react.applicationContext

    /** 选一张图 → `file://` 地址;取消为 null;读不出 reject(消息同 Compose「读不出这张图片」)。 */
    fun pickImage(promise: com.facebook.react.bridge.Promise) {
        val activity = react.currentActivity as? ComponentActivity
        if (activity == null) { promise.resolve(null); return }
        scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val uri = try { RnMember.pick(activity) } catch (e: Exception) { android.util.Log.w(TAG, "pickImage: ${e.message}"); null }
            if (uri == null) { promise.resolve(null); return@launch }
            val file = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { RnMember.saveJpeg(app, uri) }.getOrNull() }
            if (file == null) promise.reject("read_failed", "读不出这张图片") else promise.resolve(file)
        }
    }

    /** 拍一张 → 同 [pickImage] 的 `file://` 地址;取消为 null;没有相机 reject「没有可用的相机」,读不出 reject「读不出这张图片」。 */
    fun takePhoto(promise: com.facebook.react.bridge.Promise) {
        val activity = react.currentActivity as? ComponentActivity
        if (activity == null) { promise.resolve(null); return }
        scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val target = AttachFiles.newCameraUri(app)
            val ok = try {
                RnMember.shoot(activity, target)
            } catch (e: android.content.ActivityNotFoundException) {
                AttachFiles.discardCamera(app, target)
                promise.reject("no_camera", "没有可用的相机")
                return@launch
            } catch (e: Exception) {
                android.util.Log.w(TAG, "takePhoto: ${e.message}")
                false
            }
            val file = if (ok) withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { RnMember.saveJpeg(app, target) }.getOrNull() } else null
            AttachFiles.discardCamera(app, target)
            when {
                !ok -> promise.resolve(null)
                file == null -> promise.reject("read_failed", "读不出这张图片")
                else -> promise.resolve(file)
            }
        }
    }

    /**
     * 上传一张选好的图(只认 [pickImage] 给的地址),结果同 `request` 的 `{status, body}`:成功 200、body `{"mediaId":"…"}`;
     * 后端拒绝时 status 与 `{error:{code,message}}`;网络失败 status 0。用途只收 AVATAR、PROFILE_COVER、SHOP_TIP_IMAGE、PERSONA_FACE(AI 形象自拍)。
     */
    fun uploadImage(uri: String, purpose: String, promise: com.facebook.react.bridge.Promise) {
        val p = RnMember.purpose(purpose)
        val file = RnMember.fileOf(RnMember.dir(app), uri)
        if (p == null || file == null || !file.isFile) { promise.reject("bad_request", "不支持的上传:$purpose"); return }
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val (status, body) = try {
                val id = ai.xianhuang.agent.biz.Biz.of(app).api.media.uploadImage(p, file.readBytes(), "image/jpeg")
                200 to RnMember.okBody(id)
            } catch (e: ai.xianhuang.agent.core.biz.BizApiError) {
                e.status to RnMember.errorBody(e.code, e.message)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                0 to ""
            }
            promise.resolve(com.facebook.react.bridge.Arguments.createMap().apply { putInt("status", status); putString("body", body) })
        }
    }

    fun tipSpot(promise: com.facebook.react.bridge.Promise) {
        scope.launch {
            val spot = try { RnMember.tipSpot(app) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            promise.resolve(spot?.let { (lat, lng, address) ->
                com.facebook.react.bridge.Arguments.createMap().apply {
                    putDouble("lat", lat); putDouble("lng", lng)
                    if (address != null) putString("address", address) else putNull("address")
                }
            })
        }
    }

    /**
     * 干饭雷达选一个视频(系统照片选择器,只看视频,不要权限)→ `{handle, fileName, mimeType, sizeBytes, durationMs, thumbnail}`;取消为 null。
     * 原片不复制(可能几百 MB):宿主记下系统给的 Uri,JS 只拿到 `video:<uuid>` 句柄,分片上传时按句柄读。封面是缓存里的 JPEG(`file://`,取不到为 null)。
     */
    fun pickVideo(promise: com.facebook.react.bridge.Promise) {
        val activity = react.currentActivity as? ComponentActivity
        if (activity == null) { promise.resolve(null); return }
        scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val uri = try { RnVideos.pick(activity) } catch (e: Exception) { android.util.Log.w(TAG, "pickVideo: ${e.message}"); null }
            if (uri == null) { promise.resolve(null); return@launch }
            val info = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { RnVideos.describe(app, uri) }.getOrNull() }
            if (info == null) { promise.reject("read_failed", "读不出这个视频"); return@launch }
            promise.resolve(com.facebook.react.bridge.Arguments.createMap().apply {
                putString("handle", info.handle); putString("fileName", info.fileName); putString("mimeType", info.mimeType)
                putDouble("sizeBytes", info.sizeBytes.toDouble())
                if (info.durationMs != null) putDouble("durationMs", info.durationMs.toDouble()) else putNull("durationMs")
                if (info.thumbnail != null) putString("thumbnail", info.thumbnail) else putNull("thumbnail")
            })
        }
    }

    /**
     * 传一片:按句柄读原片 `[(partNumber-1)*partSize, +partSize)` 这一段,PUT 到后端签好的 OSS 地址(只收 https,不带令牌、不带 Content-Type)。
     * 结果 `{status, body}`;读不出 status -1,网络失败 status 0。
     */
    fun uploadVideoPart(handle: String, partNumber: Double, partSize: Double, url: String, promise: com.facebook.react.bridge.Promise) {
        val uri = RnVideos.uriOf(handle)
        val n = partNumber.toLong(); val size = partSize.toLong()
        if (uri == null || n < 1 || size < 1 || size > RnVideos.MAX_PART || !RnVideos.safeUploadUrl(url)) {
            promise.reject("bad_request", "不支持的上传"); return
        }
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val result = com.facebook.react.bridge.Arguments.createMap()
            val bytes = runCatching { RnVideos.readPart(app, uri, (n - 1) * size, size) }.getOrNull()
            if (bytes == null || bytes.isEmpty()) {
                result.putInt("status", -1); result.putString("body", "")
            } else try {
                val req = okhttp3.Request.Builder().url(url).put(okhttp3.RequestBody.create(null, bytes)).build()
                ai.xianhuang.agent.account.HuangerAccount.http.newCall(req).execute().use { r ->
                    result.putInt("status", r.code); result.putString("body", r.body?.string().orEmpty().take(2000))
                }
            } catch (e: java.io.IOException) {
                result.putInt("status", 0); result.putString("body", "")
            }
            promise.resolve(result)
        }
    }

    private companion object { const val TAG = "XhHost" }
}

/** 干饭雷达投稿视频的本机部分:选视频、记句柄、读分片(纯逻辑部分 [safeUploadUrl] 有单测)。 */
object RnVideos {
    /** 后端分片 8MB;这里多留余量,防止页面传离谱的值把内存撑爆。 */
    const val MAX_PART = 16L * 1024 * 1024
    private val handles = java.util.concurrent.ConcurrentHashMap<String, Uri>()

    data class Info(val handle: String, val fileName: String, val mimeType: String, val sizeBytes: Long, val durationMs: Long?, val thumbnail: String?)

    fun uriOf(handle: String): Uri? = handles[handle]

    /** 只往 https 的外部地址 PUT(OSS 签名地址);不许本机、不许带用户信息。 */
    fun safeUploadUrl(url: String): Boolean {
        val u = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        return u.scheme == "https" && !u.host.isNullOrBlank() && u.userInfo == null && url.none { it.isWhitespace() }
    }

    suspend fun pick(activity: ComponentActivity): Uri? = suspendCancellableCoroutine { cont ->
        val holder = arrayOfNulls<ActivityResultLauncher<PickVisualMediaRequest>>(1)
        val launcher = activity.activityResultRegistry.register("rn-video-${UUID.randomUUID()}", ActivityResultContracts.PickVisualMedia()) { uri ->
            holder[0]?.unregister()
            if (cont.isActive) cont.resume(uri)
        }
        holder[0] = launcher
        cont.invokeOnCancellation { launcher.unregister() }
        launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
    }

    fun describe(context: Context, uri: Uri): Info? {
        val cr = context.contentResolver
        var name: String? = null; var size = -1L
        cr.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0)
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        if (size <= 0) size = cr.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1
        if (size <= 0) return null
        val mime = cr.getType(uri) ?: "video/mp4"
        val duration = runCatching {
            android.media.MediaMetadataRetriever().run {
                try { setDataSource(context, uri); extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() } finally { release() }
            }
        }.getOrNull()
        val thumb = runCatching {
            val bmp = cr.loadThumbnail(uri, android.util.Size(480, 480), null)
            val root = RnMember.dir(context).apply { mkdirs() }
            val f = File(root, "${UUID.randomUUID()}.jpg")
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            "file://${f.absolutePath}"
        }.getOrNull()
        val handle = "video:${UUID.randomUUID()}"
        handles[handle] = uri
        return Info(handle, (name ?: "video").take(200), mime, size, duration, thumb)
    }

    /** 读 [offset] 起最多 [length] 字节(最后一片会短)。 */
    fun readPart(context: Context, uri: Uri, offset: Long, length: Long): ByteArray? =
        context.contentResolver.openInputStream(uri)?.use { input ->
            var skipped = 0L
            while (skipped < offset) {
                val s = input.skip(offset - skipped)
                if (s <= 0) { if (input.read() == -1) return null; skipped++ } else skipped += s
            }
            val out = ByteArrayOutputStream(length.toInt().coerceAtMost(8 * 1024 * 1024))
            val buf = ByteArray(64 * 1024); var left = length
            while (left > 0) {
                val r = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (r == -1) break
                out.write(buf, 0, r); left -= r
            }
            out.toByteArray()
        }
}

/**
 * 「我的」相关的详情页开关打开时换成哪张 RN 页(登记名见 `rn/src/pages/registry.ts`)与属性;别的页为 null(照旧画 Compose)。
 * 关注 / 粉丝列表、用户主页属于晃友页那一组,不在这里。
 */
object RnMePages {
    data class Target(val name: String, val props: Map<String, Any?> = emptyMap())

    const val MEMBERSHIP = "XhMembership"

    /**
     * 只管会员中心 → 勋章详情这一对:当前是会员中心,或当前是勋章详情且下面紧挨着会员中心时,会员中心常驻
     * (被盖住时藏起来),返回时原样露出。去别的页(管理佩戴、投稿、流水,或从勋章详情再往下走)照常停掉重建。
     */
    fun keepMembership(stack: List<BizPage>): Boolean = when (stack.lastOrNull()) {
        BizPage.Membership -> true
        is BizPage.Badge -> stack.getOrNull(stack.size - 2) == BizPage.Membership
        else -> false
    }

    fun of(page: BizPage): Target? = when (page) {
        BizPage.EditProfile -> Target("XhEditProfile")
        BizPage.Favorites -> Target("XhFavorites")
        BizPage.Membership -> Target(MEMBERSHIP)
        is BizPage.Badge -> Target("XhBadge", mapOf("code" to page.code))
        BizPage.BadgeWear -> Target("XhBadgeWear")
        is BizPage.Contributions -> Target("XhContributions", mapOf("track" to page.track))
        BizPage.Tips -> Target("XhTips")
        is BizPage.Tip -> Target("XhTip", mapOf("id" to page.id))
        is BizPage.TipCompose -> Target("XhTipCompose", mapOf("kind" to page.kind.name, "resubmissionOfId" to page.resubmissionOfId))
        else -> null
    }
}
