package ai.xianhuang.agent.cap.phone.shell

import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.core.uistate.AppCopies
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 不创建系统用户、不选真实 App；没有合法双实例时，仅验证实际枚举边界和纯 profile fixture。 */
@RunWith(AndroidJUnit4::class)
class AppCopyBoundaryDeviceTest {
    @Test fun actualUsersAndControlledProfileFixture() {
        val actual = DeviceSupport.sh("cmd user list -v")
        val ids = Regex("(?m)^\\d+: id=(\\d+),").findAll(actual).map { it.groupValues[1].toInt() }.toList()
        assertTrue("user enumeration must be readable", ids.isNotEmpty())
        println("COPY_BOUNDARY actualUserIds=$ids (no user names or installed-app list recorded)")
        val owner = AppCopies.User(0, 0, "android.os.usertype.full.SYSTEM", AppCopies.NO_PROFILE_GROUP, true)
        val clone = AppCopies.User(128, 0, "android.os.usertype.profile.CLONE", 0, true)
        val work = AppCopies.User(11, 0, AppCopies.TYPE_MANAGED, 0, true)
        assertEquals(listOf(128, 11), AppCopies.usable(0, listOf(owner, clone, work)))
        assertEquals(emptyList<Int>(), AppCopies.usable(0, listOf(owner)))
        assertEquals(emptyList<Int>(), AppCopies.usable(0, listOf(owner, clone.copy(hidden = true))))
        assertEquals(emptyList<Int>(), AppCopies.usable(0, listOf(owner, work.copy(unlocked = false))))
        println("COPY_BOUNDARY fixtureOnly requestedUser=128 acceptedProfile=128; hidden/locked rejected; not an actual clone launch")
    }
}
