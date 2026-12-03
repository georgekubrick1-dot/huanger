package ai.xianhuang.agent.core.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityListTest {
    private val huanger = PermissionCommands.accessibilityService("ai.xianhuang.agent")
    private val huangerLong = "ai.xianhuang.agent/ai.xianhuang.agent.a11y.HuangerAccessibilityService"
    private val other = "com.example.reader/.ReaderService"
    private val other2 = "org.sample.keys/org.sample.keys.KeyService"

    @Test
    fun emptyOrUnsetValues() {
        listOf(null, "", "   ", "null", "null\n", ":", " : ").forEach { raw ->
            assertEquals("raw=$raw", emptyList<String>(), AccessibilityList.entries(raw))
            assertFalse(AccessibilityList.contains(raw, huanger))
            assertEquals(huanger, AccessibilityList.with(raw, huanger))
            assertEquals("", AccessibilityList.without(raw, huanger))
        }
    }

    @Test
    fun appendKeepsOtherServicesInOrder() {
        assertEquals("$other:$huanger", AccessibilityList.with(other, huanger))
        assertEquals("$other:$other2:$huanger", AccessibilityList.with("$other:$other2\n", huanger))
    }

    @Test
    fun alreadyPresentIsNotDuplicated() {
        assertEquals("$other:$huanger", AccessibilityList.with("$other:$huanger", huanger))
        // 系统里存的是完整类名写法,也算已经有了
        assertEquals("$huangerLong:$other", AccessibilityList.with("$huangerLong:$other", huanger))
        assertTrue(AccessibilityList.contains(huangerLong, huanger))
    }

    @Test
    fun removeKeepsOthersAndHandlesBothSpellings() {
        assertEquals("$other:$other2", AccessibilityList.without("$other:$huanger:$other2", huanger))
        assertEquals(other, AccessibilityList.without("$huangerLong:$other", huanger))
        assertEquals(other, AccessibilityList.without(other, huanger))
        assertEquals("", AccessibilityList.without(huanger, huanger))
    }

    @Test
    fun strayColonsAndSpacesAreCleanedUp() {
        assertEquals("$other:$other2:$huanger", AccessibilityList.with(":$other:: $other2 :", huanger))
        assertEquals("$other:$other2", AccessibilityList.without("$other::$huanger:$other2:", huanger))
    }

    @Test
    fun differentServiceOfSamePackageIsNotConfused() {
        val sibling = "ai.xianhuang.agent/.a11y.OtherService"
        assertFalse(AccessibilityList.contains(sibling, huanger))
        assertEquals(sibling, AccessibilityList.without("$sibling:$huanger", huanger))
    }
}
