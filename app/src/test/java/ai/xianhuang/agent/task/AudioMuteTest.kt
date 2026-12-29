package ai.xianhuang.agent.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryMarker : MarkerStore {
    var saved: Map<String, String?>? = null
    override fun load() = saved
    override fun save(values: Map<String, String?>) { saved = values }
    override fun clear() { saved = null }
}

class AudioMuteTest {
    private class FakeAudio(val modes: MutableMap<String, String>) : AudioPort {
        var online = true
        override fun mode(packageName: String) = if (online) modes[packageName] ?: "default" else null
        override fun mute(packageName: String): Boolean = online.also { if (it) modes[packageName] = "deny" }
        override fun setMode(packageName: String, mode: String): Boolean = online.also { if (it) modes[packageName] = mode }
    }

    @Test
    fun restoresPriorModesAfterCrash() {
        val audio = FakeAudio(mutableMapOf("a.app" to "allow"))
        val store = MemoryMarker()
        val mute = AudioMute(audio, store)
        assertTrue(mute.mute("a.app"))
        assertTrue(mute.mute("b.app"))
        assertTrue(mute.mute("a.app")) // 再次静音不能把 deny 记成原值
        assertEquals("deny", audio.modes["a.app"])

        // 进程崩溃:新实例按持久化记录恢复
        assertTrue(AudioMute(audio, store).restoreAll())
        assertEquals("allow", audio.modes["a.app"])
        assertEquals("default", audio.modes["b.app"])
        assertNull(store.saved)
    }

    @Test
    fun unreadableModeMeansNotMuted() {
        val audio = FakeAudio(mutableMapOf()).apply { online = false }
        val store = MemoryMarker()
        assertFalse(AudioMute(audio, store).mute("a.app"))
        assertNull(store.saved)
    }

    @Test
    fun failedRestoreKeepsRecord() {
        val audio = FakeAudio(mutableMapOf("a.app" to "allow"))
        val store = MemoryMarker()
        AudioMute(audio, store).mute("a.app")
        audio.online = false
        assertFalse(AudioMute(audio, store).restoreAll())
        assertEquals(mapOf("a.app" to "allow"), store.saved)
    }

    @Test
    fun restoreOneForTakeoverThenMuteAgain() {
        val audio = FakeAudio(mutableMapOf("a.app" to "allow"))
        val store = MemoryMarker()
        val mute = AudioMute(audio, store)
        mute.mute("a.app")
        mute.mute("b.app")
        assertTrue(mute.restore("a.app"))
        assertEquals("allow", audio.modes["a.app"])
        assertEquals("deny", audio.modes["b.app"])
        assertEquals(mapOf("b.app" to "default"), store.saved)
        // 交还后重新静音,原值仍是 allow
        assertTrue(mute.mute("a.app"))
        assertTrue(mute.restoreAll())
        assertEquals("allow", audio.modes["a.app"])
    }

    @Test
    fun remuteAfterUpgradeKeepsPriorRecordedByOldVersion() {
        // 旧版本静音时(设成 ignore)记下原值 allow,升级后新版本接着静:不重读,不把 ignore 当原值;收尾恢复 allow
        val audio = FakeAudio(mutableMapOf("a.app" to "ignore"))
        val store = MemoryMarker().apply { saved = mapOf("a.app" to "allow") }
        assertTrue(AudioMute(audio, store).mute("a.app"))
        assertEquals("deny", audio.modes["a.app"])
        assertEquals(mapOf("a.app" to "allow"), store.saved)
        assertTrue(AudioMute(audio, store).restoreAll())
        assertEquals("allow", audio.modes["a.app"])
    }

    /** OPPO PLD110(ColorOS 16):shell 读得到 appops,设不了(没有 MANAGE_APP_OPS_MODES)。 */
    private class ReadOnlyAudio(val modes: MutableMap<String, String>) : AudioPort {
        var sets = 0
        override fun mode(packageName: String) = modes[packageName] ?: "default"
        override fun mute(packageName: String): Boolean { sets++; return false }
        override fun setMode(packageName: String, mode: String): Boolean { sets++; return false }
    }

    // PLD110 实测:每个任务都留下一份恢复不了的静音记录,攒到 130 多份,下个任务建副屏前逐份去恢复,从 20s 涨到 50s
    @Test
    fun failedMuteLeavesNoRecord() {
        val audio = ReadOnlyAudio(mutableMapOf())
        val store = MemoryMarker()
        assertFalse(AudioMute(audio, store).mute("a.app"))
        assertNull(store.saved)
        // 已有别的包的记录时只撤掉这一项
        store.saved = mapOf("b.app" to "allow")
        assertFalse(AudioMute(audio, store).mute("a.app"))
        assertEquals(mapOf("b.app" to "allow"), store.saved)
    }

    // 旧版本留下的这类记录:设不回去,但包本来就没被静音(还是原值),直接清掉,不再每次开工都去试
    @Test
    fun recordOfMuteThatNeverTookIsDroppedOnRestore() {
        val audio = ReadOnlyAudio(mutableMapOf())
        val store = MemoryMarker().apply { saved = mapOf("a.app" to "default", "b.app" to "default") }
        assertTrue(AudioMute(audio, store).restoreAll())
        assertNull(store.saved)
        // 第二次没有记录,不再碰 appops
        val before = audio.sets
        assertTrue(AudioMute(audio, store).restoreAll())
        assertEquals(before, audio.sets)
    }

    // 真被静着、又设不回去(比如助手权限中途丢了):记录要留着,下次再恢复,不能因为这次失败把用户的声音永远关掉
    @Test
    fun stillMutedAndUnrestorableKeepsRecord() {
        val audio = ReadOnlyAudio(mutableMapOf("a.app" to "deny", "b.app" to "ignore"))
        val store = MemoryMarker().apply { saved = mapOf("a.app" to "allow", "b.app" to null) }
        assertFalse(AudioMute(audio, store).restoreAll())
        assertEquals(mapOf("a.app" to "allow", "b.app" to null), store.saved)
        assertFalse(AudioMute(audio, store).restore("a.app"))
        assertEquals(mapOf("a.app" to "allow", "b.app" to null), store.saved)
    }

    @Test
    fun stillMutedJudgement() {
        assertTrue(AudioMute.stillMuted(null, "allow"))      // 读不到:留着
        assertTrue(AudioMute.stillMuted("deny", "allow"))
        assertTrue(AudioMute.stillMuted("ignore", null))
        assertFalse(AudioMute.stillMuted("default", null))   // 没设置过,现在也没设置
        assertFalse(AudioMute.stillMuted("allow", "allow"))
        assertFalse(AudioMute.stillMuted("allow", "default")) // 别人已改回能出声
        assertFalse(AudioMute.stillMuted("deny", "deny"))     // 原来就是 deny,不是晃儿静的
    }

    /** 两个任务共用记录的接法(同 TaskRecovery.audioMute):原值抄别的记录,别的在跑的任务还静着就不写回。 */
    private fun runs(audio: AudioPort, stores: Map<String, MemoryMarker>, live: MutableSet<String>, lock: Any = Any()) =
        stores.mapValues { (name, store) ->
            AudioMute(
                audio, store,
                priorElsewhere = { key -> stores.filterKeys { it != name }.values.mapNotNull { it.load() }.firstOrNull { key in it }?.get(key) },
                heldElsewhere = { key -> stores.filterKeys { it != name && it in live }.values.any { it.load()?.containsKey(key) == true } },
                lock = lock,
            )
        }

    // Mika #1049:两个任务先后静同一个 App,不论谁先收尾,最后都回到静音前的原值,不会锁成静音值
    @Test fun sequentialRunsOnTheSameAppRestoreTheOriginalWhicheverEndsFirst() {
        for (firstToEnd in listOf("a", "b")) {
            val audio = FakeAudio(mutableMapOf("qq.app" to "allow", "qq.app@10" to "allow"))
            val stores = mapOf("a" to MemoryMarker(), "b" to MemoryMarker())
            val live = mutableSetOf("a", "b")
            val mutes = runs(audio, stores, live)
            for (key in listOf("qq.app", "qq.app@10")) {
                assertTrue(mutes.getValue("a").mute(key))
                assertTrue(mutes.getValue("b").mute(key))
            }
            val lastToEnd = if (firstToEnd == "a") "b" else "a"
            assertTrue(mutes.getValue(firstToEnd).restoreAll())
            live -= firstToEnd
            // 另一个任务还在用:先放手的不写回
            assertEquals("deny", audio.modes["qq.app"])
            assertTrue(mutes.getValue(lastToEnd).restoreAll())
            assertEquals("allow", audio.modes["qq.app"])
            assertEquals("allow", audio.modes["qq.app@10"])
            assertNull(stores.getValue("a").saved)
            assertNull(stores.getValue("b").saved)
        }
    }

    // 用户要它出声(接管、主屏上看得见)时,别的任务还静着也照样写回
    @Test fun forcedRestoreWritesEvenWhileAnotherRunHoldsIt() {
        val audio = FakeAudio(mutableMapOf("qq.app" to "allow"))
        val stores = mapOf("a" to MemoryMarker(), "b" to MemoryMarker())
        val mutes = runs(audio, stores, mutableSetOf("a", "b"))
        mutes.getValue("a").mute("qq.app")
        mutes.getValue("b").mute("qq.app")
        assertTrue(mutes.getValue("a").restore("qq.app"))
        assertEquals("deny", audio.modes["qq.app"])
        assertTrue(mutes.getValue("b").restore("qq.app", force = true))
        assertEquals("allow", audio.modes["qq.app"])
    }

    // 崩溃恢复:在跑的任务还静着的键只删遗留记录、不写回
    @Test fun crashRecoverySkipsKeysHeldByALiveRun() {
        val audio = FakeAudio(mutableMapOf("qq.app" to "deny"))
        val stale = MemoryMarker().apply { saved = mapOf("qq.app" to "allow") }
        val live = MemoryMarker().apply { saved = mapOf("qq.app" to "allow") }
        assertTrue(TaskRecovery.restoreRuns(mapOf("muted_old" to stale, "muted_live" to live), audio, setOf("muted_live")))
        assertEquals("deny", audio.modes["qq.app"])
        assertNull(stale.saved)
        assertEquals(mapOf("qq.app" to "allow"), live.saved)
    }
}
