package ai.xianhuang.agent.calls

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 电话伴侣登记(0.7.3.20):重启后系统会丢掉登记,下一次拨号前重做;接管在哪个阶段点都不挂电话。 */
class CallTelecomAccessTest {
    /** 一台手机:重启后登记没了,「管理进行中的通话」的授权还在(真机如此)。 */
    private class Device : CallTelecomAccess.Phone {
        override val supported = true
        override val packageName = "ai.xianhuang.agent"
        override val user = 0
        override var boot: String? = "7"
        override var defaultDialer: String? = "com.samsung.android.dialer"
        var op = "default"
        var companion = false
        val ran = mutableListOf<String>()
        override fun hasPhonePermissions() = true
        override fun managesOngoingCalls() = op == "allow"
        override fun packageManagePermission() = false

        fun reboot() { boot = "${boot!!.toInt() + 1}"; companion = false }

        fun run(command: String): Pair<Int, String> {
            ran += command
            return when {
                command.startsWith("cmd appops get") -> 0 to if (op == "default") "No operations.\nDefault mode: default" else "MANAGE_ONGOING_CALLS: $op"
                command.startsWith("cmd appops set") -> { op = command.substringAfterLast(' '); 0 to "" }
                command.startsWith("cmd telecom add-or-remove-call-companion-app") -> { companion = command.endsWith(" 1"); 0 to "" }
                else -> 255 to "Unknown command"
            }
        }
    }

    private val device = Device()
    private val saved = MemoryPrefs()
    private fun access() = CallTelecomAccess(device, saved)

    @Test fun registrationIsRedoneAfterARestart() {
        val before = access()
        assertFalse("还没登记过", before.ready())
        assertNull(before.prepareWith(device::run))
        assertTrue(before.ready() && device.companion)
        assertTrue("App 重新起来、手机没重启:不用重做", access().ready())

        device.reboot()
        val after = access()
        assertFalse("手机重启过:系统已经丢了登记,拨号前要重做", after.ready())
        device.ran.clear()
        assertNull(after.prepareWith(device::run))
        assertTrue("授权还在也要重新登记", device.companion)
        assertTrue(after.ready())
        assertEquals("授权没丢就不再改", 0, device.ran.count { it.startsWith("cmd appops set") })
    }

    /** 同一次开机里登记也可能丢:电话拨出去、系统没交过来时忘掉这条记录,下一次拨号前会重做,不会一直失败。 */
    @Test fun aLostRegistrationIsRedoneOnTheNextCall() {
        val a = access()
        assertNull(a.prepareWith(device::run))
        device.companion = false
        assertTrue("本机记录看不出丢了", a.ready())
        a.forgetRegistration()
        assertFalse(a.ready())
        assertNull(a.prepareWith(device::run))
        assertTrue(device.companion && a.ready())
    }

    @Test fun takingOverNeverHangsUpWhateverTheStage() {
        // 响铃时、刚接通时、说到一半时都经它定状态;只有 taken_over 留着电话
        assertEquals(CallEnd(CallRecord.TAKEN_OVER, ""), CallEnd.of(CallEnd.TAKEOVER))
        assertEquals(CallEnd(CallRecord.HUNG_UP_BY_USER, "hangup"), CallEnd.of("hangup"))
        assertEquals(CallEnd(CallRecord.HUNG_UP_BY_USER, "task_stopped"), CallEnd.of("task_stopped"))
        assertEquals(CallEnd(CallRecord.CUT_OFF, "remote_hangup"), CallEnd.of("remote"))
        assertEquals(CallEnd(CallRecord.COMPLETED, ""), CallEnd.of("said_bye"))
    }

    private class MemoryPrefs : SharedPreferences {
        private val values = HashMap<String, Any?>()
        override fun getAll(): Map<String, *> = values.toMap()
        override fun getString(key: String, defValue: String?) = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = defValues
        override fun getInt(key: String, defValue: Int) = values[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long) = values[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float) = values[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = values[key] as? Boolean ?: defValue
        override fun contains(key: String) = key in values
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val changes = mutableListOf<() -> Unit>()
            private fun set(key: String, value: Any?) = apply { changes += { values[key] = value } }
            override fun putString(key: String, value: String?) = set(key, value)
            override fun putStringSet(key: String, values: Set<String>?) = set(key, values)
            override fun putInt(key: String, value: Int) = set(key, value)
            override fun putLong(key: String, value: Long) = set(key, value)
            override fun putFloat(key: String, value: Float) = set(key, value)
            override fun putBoolean(key: String, value: Boolean) = set(key, value)
            override fun remove(key: String) = apply { changes += { values.remove(key) } }
            override fun clear() = apply { changes += { values.clear() } }
            override fun commit(): Boolean { changes.forEach { it() }; return true }
            override fun apply() { commit() }
        }
    }
}
