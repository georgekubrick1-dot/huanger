package ai.xianhuang.agent.location

import ai.xianhuang.agent.core.general.DeviceLocation
import ai.xianhuang.agent.core.general.LocationResult
import ai.xianhuang.agent.core.general.LocationSource
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * 用系统自带的定位(不依赖谷歌服务,国产手机也能用)取手机此刻的位置,并尽量解析成地址。
 * 没给权限时经 [LocationPermissionGate] 先说一句用途、再弹系统授权框并等用户回答,给了就在这一次里接着定位。
 * [interactive] 为 false(定时任务、条件触发这类没人在看的运行)时不弹框不发通知,没权限直接返回 NoPermission。
 * [purpose] 是要位置做什么,授权页按它说那一句:不给时按晃儿在办用户交代的事说(任务里的 get_location 就是这样建的),
 * 页面自己要位置的(发现页、店铺页)给 [LocationPurpose.Places]。
 */
class AndroidLocationSource(
    context: Context,
    private val interactive: Boolean = true,
    private val purpose: LocationPurpose = LocationPurpose.Task,
) : LocationSource {
    private val app = context.applicationContext

    override suspend fun current(): LocationResult {
        if (!granted(app)) {
            when (gate(app).request(interactive, purpose)) {
                PermissionAnswer.Granted -> if (!granted(app)) return LocationResult.NoPermission
                PermissionAnswer.Denied -> return LocationResult.NoPermission
                PermissionAnswer.Blocked -> return LocationResult.Blocked
            }
        }
        val lm = app.getSystemService(LocationManager::class.java) ?: return LocationResult.Unavailable
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, "fused")
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return LocationResult.Disabled
        val fix = fresh(lm, providers) ?: lastKnown(lm, providers) ?: return LocationResult.Unavailable
        return LocationResult.Ok(DeviceLocation(fix.latitude, fix.longitude, if (fix.hasAccuracy()) fix.accuracy else null, fix.time, address(fix)))
    }

    /**
     * 接任务开局用(0.6.18.1 先看上下文):没有权限直接返回 NoPermission,不弹框、不发通知;
     * 有权限时先用系统记着的十分钟内的位置,没有再定一次(调用方另有总时限)。
     */
    override suspend fun ifGranted(): LocationResult {
        if (!granted(app)) return LocationResult.NoPermission
        val lm = app.getSystemService(LocationManager::class.java) ?: return LocationResult.Unavailable
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, "fused")
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return LocationResult.Disabled
        val fix = lastKnown(lm, providers) ?: fresh(lm, providers) ?: return LocationResult.Unavailable
        return LocationResult.Ok(DeviceLocation(fix.latitude, fix.longitude, if (fix.hasAccuracy()) fix.accuracy else null, fix.time, address(fix)))
    }

    /** 先拿一次新的定位(最多等 8 秒);拿不到为 null。 */
    @SuppressLint("MissingPermission")
    internal suspend fun fresh(lm: LocationManager, providers: List<String>): Location? {
        for (p in providers) {
            val loc = withTimeoutOrNull(8_000) {
                suspendCancellableCoroutine<Location?> { cont ->
                    val signal = CancellationSignal()
                    cont.invokeOnCancellation { signal.cancel() }
                    runCatching {
                        LocationManagerCompat.getCurrentLocation(lm, p, signal, EXECUTOR) {
                            if (cont.isActive) cont.resume(it)
                        }
                    }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }
            if (loc != null) return loc
        }
        return null
    }

    /** 系统记着的最近一次位置(十分钟内的才用)。 */
    @SuppressLint("MissingPermission")
    private fun lastKnown(lm: LocationManager, providers: List<String>): Location? =
        providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 10 * 60_000 }
            .maxByOrNull { it.time }

    /** 解析地址:先用系统的地理编码,没有(很多国产手机)时问闲晃网关;都不行为 null。 */
    private suspend fun address(l: Location): String? = system(l) ?: gateway(l)

    /** 闲晃网关的逆地理(高德),要登录;没登录、没网时为 null。 */
    private suspend fun gateway(l: Location): String? = withContext(Dispatchers.IO) {
        if (runCatching { ai.xianhuang.agent.account.HuangerAccount.get(app).signedIn }.getOrDefault(false) != true) return@withContext null
        runCatching {
            val url = "${ai.xianhuang.agent.account.HuangerAccount.base()}/geo/regeo?lat=${l.latitude}&lng=${l.longitude}"
            val req = okhttp3.Request.Builder().url(url).build()
            ai.xianhuang.agent.account.HuangerAccount.http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val o = kotlinx.serialization.json.Json.parseToJsonElement(r.body!!.string()) as kotlinx.serialization.json.JsonObject
                (o["address"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.ifBlank { null }
            }
        }.getOrNull()
    }

    private suspend fun system(l: Location): String? = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext null
        val list = withTimeoutOrNull(4_000) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { cont ->
                    runCatching { Geocoder(app, Locale.CHINA).getFromLocation(l.latitude, l.longitude, 1) { cont.resume(it) } }
                        .onFailure { cont.resume(emptyList()) }
                }
            } else {
                @Suppress("DEPRECATION")
                runCatching { Geocoder(app, Locale.CHINA).getFromLocation(l.latitude, l.longitude, 1) }.getOrNull().orEmpty()
            }
        }
        val a = list?.firstOrNull() ?: return@withContext null
        (0..a.maxAddressLineIndex).joinToString(" ") { a.getAddressLine(it) }.trim().ifBlank { null }
    }

    companion object {
        private val EXECUTOR = Executors.newSingleThreadExecutor()

        @Volatile
        private var shared: LocationPermissionGate? = null

        /** 整个进程共用的一个授权请求器:同一时刻只弹一个授权框。 */
        fun gate(context: Context): LocationPermissionGate = shared ?: synchronized(this) {
            shared ?: LocationPermissionGate(AndroidLocationPermissionHost(context)).also { shared = it }
        }

        val PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

        fun granted(context: Context): Boolean = PERMISSIONS.any {
            context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }
    }
}
