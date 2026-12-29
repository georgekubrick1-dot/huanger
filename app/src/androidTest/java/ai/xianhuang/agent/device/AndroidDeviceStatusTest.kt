package ai.xianhuang.agent.device

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 电池电压和进出电池的电流从系统接口读得到(充电功率靠这两项算),不需要任何权限。 */
class AndroidDeviceStatusTest {
    @Test fun readsBatteryVoltageAndCurrent() {
        runBlocking {
        val s = AndroidDeviceStatus(InstrumentationRegistry.getInstrumentation().targetContext).read()
        android.util.Log.i("AndroidDeviceStatusTest", "voltageMv=${s.batteryVoltageMv} currentMa=${s.batteryCurrentMa} charging=${s.charging} plugged=${s.pluggedIn}")
        assertNotNull(s.batteryVoltageMv); assertTrue("${s.batteryVoltageMv}", s.batteryVoltageMv!! in 2500..5000)
        // 电流有的机型不报、充满或插着不充时不读(那就不给功率);读了就得是毫安量级
        s.batteryCurrentMa?.let { assertTrue("$it", it in 1..30_000) }
        }
    }
}
