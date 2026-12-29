package ai.xianhuang.agent.cap.phone.setup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XiaomiSystemTest {
    @Test fun recognisesXiaomiFamily() {
        assertTrue(XiaomiSystem.matches("Xiaomi", "Redmi"))
        assertTrue(XiaomiSystem.matches("Xiaomi", "Xiaomi"))
        assertTrue(XiaomiSystem.matches("POCO", null))
        assertFalse(XiaomiSystem.matches("Meizu", "meizu"))
        assertFalse(XiaomiSystem.matches(null, null))
    }

    @Test fun recognisesSecurityRefusals() {
        assertTrue(XiaomiSystem.deniedBySecurity("settings put secure x: Exception occurred while executing 'put': java.lang.SecurityException: Permission denial"))
        assertFalse(XiaomiSystem.deniedBySecurity("timeout"))
    }
}
