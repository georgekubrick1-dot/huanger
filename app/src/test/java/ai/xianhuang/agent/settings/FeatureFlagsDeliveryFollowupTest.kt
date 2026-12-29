package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.followup.DeliveryFollowup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 外卖/团购送达跟进的开关:键与 settings_set 同名,默认开;settings_set 改它走同一个写入口(关掉时撤计划)。 */
class FeatureFlagsDeliveryFollowupTest {
    @Test fun defaultsOnAndPersistsUnderSharedKey() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val f = FeatureFlags(prefs)
        assertEquals(true, f.deliveryFollowup())
        f.setDeliveryFollowup(false)
        assertEquals(false, f.deliveryFollowup())
        assertEquals(false, prefs.getBoolean(DeliveryFollowup.SETTING_KEY, true))
        f.setDeliveryFollowup(true)
        assertEquals(true, FeatureFlags(prefs).deliveryFollowup())
    }

    @Test fun settingsSetGoesThroughTheSameWriter() {
        val f = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        val removedOnOff = mutableListOf<Boolean>()
        val s = SelfConfigImpl(f, { f.deliveryFollowup() } to { on: Boolean -> f.setDeliveryFollowup(on); removedOnOff += on })
        assertEquals("on", s.options().single { it.key == DeliveryFollowup.SETTING_KEY }.value)
        assertNull(s.set(DeliveryFollowup.SETTING_KEY, "off"))
        assertEquals(false, f.deliveryFollowup())
        assertEquals(listOf(false), removedOnOff)
        assertEquals("off", s.options().single { it.key == DeliveryFollowup.SETTING_KEY }.value)
    }
}
