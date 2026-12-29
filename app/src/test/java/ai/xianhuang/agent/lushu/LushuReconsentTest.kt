package ai.xianhuang.agent.lushu

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LushuReconsentTest {
    private val asked = mutableSetOf<String>()
    private val store = object : LushuReconsent.Store {
        override fun asked(key: String) = key in asked
        override fun markAsked(key: String) { asked += key }
    }
    private var account: String? = "a1"
    private var switchOn = true
    private var sharingOn = true
    private var autoOn = true
    private var agreed = false
    private var agreeCalls = 0
    private val r = LushuReconsent(store, { account }, { switchOn }, { sharingOn }, { autoOn }, { agreed }, { agreeCalls++; agreed = true })

    @Test fun asksOnlyWhenEverythingHolds() {
        assertTrue(r.shouldAsk())
        switchOn = false; assertFalse("服务端开关关着不问", r.shouldAsk()); switchOn = true
        sharingOn = false; assertFalse("路书分享关了不问", r.shouldAsk()); sharingOn = true
        autoOn = false; assertFalse("没开自动分享不问", r.shouldAsk()); autoOn = true
        account = null; assertFalse("没登录不问", r.shouldAsk()); account = "a1"
        agreed = true; assertFalse("同意过不问", r.shouldAsk()); agreed = false
        assertTrue(r.shouldAsk())
    }

    @Test fun acceptRecordsV4AndAsksOnce() {
        r.accept()
        assertTrue(agreed)
        agreed = false
        assertFalse("问过一次就不再问", r.shouldAsk())
        account = "a2"
        assertTrue("别的账号照问", r.shouldAsk())
    }

    @Test fun laterKeepsOldRulesAndDoesNotAskAgain() {
        r.later()
        assertFalse(agreed)
        assertTrue(agreeCalls == 0)
        assertFalse(r.shouldAsk())
    }

    /** 老用户:0.7.3.7 及以前就开着自动分享、记的是 v3、没问过 → 还要问。 */
    @Test fun legacyAutoShareUserOnV3IsAsked() {
        autoOn = true; agreed = false
        assertTrue(r.shouldAsk())
    }

    /** 0.7.3.8 起在开启确认框里打开自动发布(设置、我的路书、结果下面都一样):说明就是授权 → 记 v4,之后不弹窗(连 v4 记录丢了也不再追问)。 */
    @Test fun turningOnAutoShareRecordsV4AndNeverAsks() {
        autoOn = false
        r.enabledAutoShare()
        autoOn = true
        assertTrue(agreed)
        assertTrue(agreeCalls == 1)
        assertFalse(r.shouldAsk())
        agreed = false
        assertFalse(r.shouldAsk())
    }

    /** 路书分享总开关关着时打开自动发布:不替他记 v4(记了会把总开关打开),也不弹窗。 */
    @Test fun turningOnAutoShareWithSharingOffDoesNotRecordV4() {
        sharingOn = false
        r.enabledAutoShare()
        assertFalse(agreed)
        assertTrue(agreeCalls == 0)
        sharingOn = true
        assertFalse(r.shouldAsk())
    }

    /** 老用户(开着自动分享、记的是 v3)关掉再从任何入口打开:确认框里的说明就是授权 → 记 v4,不再弹窗。 */
    @Test fun legacyUserTurningOnAgainRecordsV4() {
        autoOn = true; agreed = false
        assertTrue(r.shouldAsk())
        autoOn = false
        r.enabledAutoShare()
        autoOn = true
        assertTrue(agreed)
        assertTrue(agreeCalls == 1)
        assertFalse(r.shouldAsk())
        // 只记在这个账号上:别的账号(v5 没同意过的老用户)照问
        account = "a2"; agreed = false
        assertTrue("别的账号(老用户)照问", r.shouldAsk())
    }

    @Test fun storedKeyDoesNotHoldTheRawAccountId() {
        assertFalse(LushuReconsent.keyOf("acct-123456").contains("acct-123456"))
        assertTrue(LushuReconsent.keyOf("a1").startsWith("lushu-v5:"))
    }

    @Test fun brokenSwitchReadMeansNoAsk() {
        val broken = LushuReconsent(store, { "a1" }, { error("prefs") }, { true }, { true }, { false }, {})
        assertFalse(broken.shouldAsk())
    }
}
