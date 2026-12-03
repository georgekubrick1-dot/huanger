package ai.xianhuang.agent.location

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** 仅创建独立provider,不替换手机的GPS/network、不关闭全局定位。 */
@RunWith(AndroidJUnit4::class)
class LocationCompatibilityDeviceTest {
    @Suppress("DEPRECATION", "MissingPermission")
    @Test fun receivesFreshLocationAndCancelsAnOutstandingRequest() = runBlocking {
        val instr = InstrumentationRegistry.getInstrumentation()
        val context = instr.targetContext
        val lm = context.getSystemService(LocationManager::class.java)
        val provider = "huanger-compat-${UUID.randomUUID()}"
        val emptyProvider = "huanger-cancel-${UUID.randomUUID()}"
        val ops = context.getSystemService(AppOpsManager::class.java)
        val oldMode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, context.applicationInfo.uid, context.packageName)
        assertEquals("grant fine location before instrumentation; restore after runner exits",
            PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION))
        try {
            DeviceSupport.sh("appops set ${context.packageName} android:mock_location allow")
            for (name in listOf(provider, emptyProvider)) {
                lm.addTestProvider(name, false, false, false, false, false, false, false, Criteria.POWER_LOW, Criteria.ACCURACY_FINE)
                lm.setTestProviderEnabled(name, true)
            }
            val source = AndroidLocationSource(context, interactive = false)
            val request = async(Dispatchers.Default) { source.fresh(lm, listOf(provider)) }
            repeat(5) {
                delay(150)
                lm.setTestProviderLocation(provider, Location(provider).apply {
                    latitude = 31.2304; longitude = 121.4737; accuracy = 3f
                    time = System.currentTimeMillis(); elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                })
            }
            val result = withTimeout(5_000) { request.await() }
            assertNotNull("fresh location callback absent", result)
            assertEquals(31.2304, result!!.latitude, 0.00001)
            assertEquals(121.4737, result.longitude, 0.00001)
            val cancelled = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                source.fresh(lm, listOf(emptyProvider))
            }
            delay(200)
            assertFalse("empty provider unexpectedly supplied a cached fix", cancelled.isCompleted)
            cancelled.cancelAndJoin()
            assertTrue(cancelled.isCancelled)
        } finally {
            runCatching { lm.removeTestProvider(provider) }
            runCatching { lm.removeTestProvider(emptyProvider) }
            val mode = when (oldMode) {
                AppOpsManager.MODE_ALLOWED -> "allow"
                AppOpsManager.MODE_IGNORED -> "ignore"
                AppOpsManager.MODE_ERRORED -> "deny"
                AppOpsManager.MODE_FOREGROUND -> "foreground"
                else -> "default"
            }
            DeviceSupport.sh("appops set ${context.packageName} android:mock_location $mode")
        }
    }
}
