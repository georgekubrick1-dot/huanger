package ai.xianhuang.agent.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** vivo Y37 0.6.14 RC1:从「记忆」「路书」返回抽屉,头部先闪打码手机号和默认头像。资料缓存在账号上,重进组合直接有。 */
class ProfileCacheTest {
    @Test fun keepsTheLastProfileForTheSameAccount() {
        val c = ProfileCache()
        assertNull(c.of("a1"))
        c.put("a1", ProfileCard("a1", "闲晃用户0037", "https://x/a.png", "a1", 3))
        // 抽屉重新进组合:同一个账号直接拿到上次的昵称和头像
        assertEquals("闲晃用户0037", c.of("a1")?.displayName)
        assertEquals("https://x/a.png", c.card.value?.avatarUrl)
    }

    @Test fun neverShowsAnotherAccountsProfile() {
        val c = ProfileCache()
        c.put("a1", ProfileCard("a1", "甲"))
        assertNull(c.of("a2"))
        assertNull(c.of(null))
        // 取的过程中换了号:旧账号的资料不记
        c.put("a2", ProfileCard("a1", "甲改名"))
        assertEquals("甲", c.of("a1")?.displayName)
        c.clear()
        assertNull(c.of("a1"))
    }

    @Test fun levelUpdatesKeepTheRest() {
        val c = ProfileCache()
        c.put("a1", ProfileCard("a1", "甲", "u", "a1", 2))
        c.putLevel("a1", 5)
        assertEquals(ProfileCard("a1", "甲", "u", "a1", 5), c.of("a1"))
        c.putLevel("a1", 0)
        c.putLevel("a2", 9)
        assertEquals(5, c.of("a1")?.level)
    }
}
