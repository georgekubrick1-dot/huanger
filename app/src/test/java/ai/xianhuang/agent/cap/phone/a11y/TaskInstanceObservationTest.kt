package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.uistate.AppInstance
import org.junit.Assert.*
import org.junit.Test

class TaskInstanceObservationTest {
    @Test fun foregroundAbaCannotMixPackageFromBWithUserFromA() {
        var foreground = 10
        val calls = mutableListOf<String>()
        val result = observeTaskInstance(
            top = { calls += "top:$foreground"; foreground },
            packageOf = { task ->
                calls += "package:$task"
                foreground = if (foreground == 10) 20 else 10
                if (task == 10) "com.sankuai.meituan" else "other.app"
            },
            userOf = { task -> calls += "user:$task"; if (task == 10) 128 else 0 },
        )
        assertEquals(AppInstance("com.sankuai.meituan", 128), result)
        assertEquals(listOf("top:10", "package:10", "user:10", "package:10", "user:10", "top:10"), calls)
        // An ABA can still evade non-atomic change detection, but cannot produce B/userA.
    }

    @Test fun changedUserOrPackageOrTopFailsClosed() {
        for (changed in listOf("user", "package", "top")) {
            var tops = 0
            var packages = 0
            var users = 0
            assertNull(observeTaskInstance(
                top = { if (++tops > 1 && changed == "top") 20 else 10 },
                packageOf = { if (++packages > 1 && changed == "package") "other.app" else "com.sankuai.meituan" },
                userOf = { if (++users > 1 && changed == "user") 0 else 128 },
            ))
        }
    }
}
