package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ThirdPartyLocationTest {
    private fun result(text: String, exit: Int = 0) = SystemCommandResult(exit, text)
    private val pkg = "com.sankuai.meituan"
    private fun dump() = """
        Package [$pkg] (abc):
          requested permissions:
            android.permission.ACCESS_FINE_LOCATION
          User 0: installed=true
            runtime permissions:
              android.permission.ACCESS_FINE_LOCATION: granted=true, flags=[]
              android.permission.ACCESS_COARSE_LOCATION: granted=true, flags=[]
          User 10: installed=true
            runtime permissions:
              android.permission.ACCESS_FINE_LOCATION: granted=false, flags=[]
              android.permission.ACCESS_COARSE_LOCATION: granted=true, flags=[]
    """.trimIndent()

    @Test fun targetUserCoarseIsNotDeniedAndDoesNotBorrowUserZero() {
        val (fine, coarse) = ThirdPartyLocation.permissions(result(dump()), pkg, 10)
        assertEquals(LocationTruth.No, fine)
        assertEquals(LocationTruth.Yes, coarse)
        val state = ThirdPartyLocationState(pkg, 10, LocationTruth.Yes, fine, coarse, LocationTruth.No)
        assertEquals("approximate_permission", state.precision)
        assertEquals(LocationTruth.No, state.systemEnabled)
    }

    @Test fun missingUserFailureAndTruncationAreUnknown() {
        for (r in listOf(null, result(dump(), 1), result(dump() + "\n[truncated]"), result("Unknown command"))) {
            assertEquals(LocationTruth.Unknown to LocationTruth.Unknown, ThirdPartyLocation.permissions(r, pkg, 10))
        }
        assertEquals(LocationTruth.Unknown to LocationTruth.Unknown, ThirdPartyLocation.permissions(result(dump()), pkg, 11))
        assertFalse(ThirdPartyLocation.validTarget("$pkg;cmd", 10))
    }

    @Test fun onlyExactPackagePresenceAndSingleBooleanAreEvidence() {
        assertEquals(LocationTruth.Yes, ThirdPartyLocation.installed(result("package:$pkg"), pkg))
        assertEquals(LocationTruth.Unknown, ThirdPartyLocation.installed(result("package:$pkg.clone"), pkg))
        assertEquals(LocationTruth.Unknown, ThirdPartyLocation.installed(result(""), pkg))
        assertEquals(LocationTruth.No, ThirdPartyLocation.systemEnabled(result("false\n")))
        for (text in listOf("Unknown command: is-location-enabled", "true\nSecurityException", "", "true\nfalse")) {
            assertEquals(LocationTruth.Unknown, ThirdPartyLocation.systemEnabled(result(text)))
        }
    }
}
