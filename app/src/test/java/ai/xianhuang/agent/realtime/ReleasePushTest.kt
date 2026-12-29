package ai.xianhuang.agent.realtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 新版本提醒(app.release):事件解析、版本比较、同一版本只提醒一次、前台不弹系统通知。 */
class ReleasePushTest {
    private fun release(name: String = "0.6.16.1", code: Int = 97, force: Boolean = false) =
        RealtimeEvent.AppRelease(name, code, "新功能\n- 新版本提醒", force)

    @Test
    fun parsesAppReleaseEvent() {
        val f = RealtimeProtocol.parse(
            """{"type":"event","channel":"account:a1","event":"app.release","data":{"versionName":"0.6.16.1","versionCode":97,"notes":"修复","force":true}}""",
        ) as ServerFrame.Event
        assertEquals(RealtimeEvent.AppRelease("0.6.16.1", 97, "修复", true), f.event)
        // 少了 notes / force:按空说明、不强更
        assertEquals(
            RealtimeEvent.AppRelease("0.6.17", 98, "", false),
            RealtimeProtocol.event("app.release", kotlinx.serialization.json.Json.parseToJsonElement("""{"versionName":"0.6.17","versionCode":98}""") as kotlinx.serialization.json.JsonObject),
        )
        // 缺版本名或 versionCode:不认
        val bad = RealtimeProtocol.parse("""{"type":"event","channel":"account:a1","event":"app.release","data":{"versionName":"0.6.17"}}""") as ServerFrame.Event
        assertNull(bad.event)
        val blank = RealtimeProtocol.parse("""{"type":"event","channel":"account:a1","event":"app.release","data":{"versionName":" ","versionCode":3}}""") as ServerFrame.Event
        assertNull(blank.event)
    }

    @Test
    fun handshakeAdvertisesAppRelease() {
        assertTrue("app.release" in RealtimeProtocol.SUPPORTED_EVENTS)
        assertEquals("X-Realtime-Events", RealtimeProtocol.EVENTS_HEADER)
    }

    @Test
    fun comparesVersionsByCodeThenName() {
        val store = ReleasePushPolicy.MemoryStore()
        assertTrue(ReleasePushPolicy("0.6.16", 96, store).isOlder(release()))
        assertFalse(ReleasePushPolicy("0.6.16.1", 97, store).isOlder(release()))
        assertFalse(ReleasePushPolicy("0.6.17", 98, store).isOlder(release()))
        // versionCode 优先:名字看着旧但 code 已经够新
        assertFalse(ReleasePushPolicy("0.6.16", 97, store).isOlder(release()))
        // 没有 versionCode(0)时按版本名比,四段也认
        assertTrue(ReleasePushPolicy("0.6.16", 0, store).isOlder(release()))
        assertFalse(ReleasePushPolicy("0.6.16.1", 0, store).isOlder(release()))
        assertFalse(ReleasePushPolicy("0.6.16.2", 0, store).isOlder(release()))
    }

    @Test
    fun notifiesOncePerVersion() {
        val store = ReleasePushPolicy.MemoryStore()
        val p = ReleasePushPolicy("0.6.16", 96, store)
        assertEquals(ReleasePushPolicy.Decision.Notify, p.decide(release(), appVisible = false))
        assertEquals(ReleasePushPolicy.Decision.Skip, p.decide(release(), appVisible = false))
        assertEquals(ReleasePushPolicy.Decision.Skip, p.decide(release(), appVisible = true))
        // 记录跨进程:同一个 store 新建的策略也不再提醒
        assertEquals(ReleasePushPolicy.Decision.Skip, ReleasePushPolicy("0.6.16", 96, store).decide(release(), false))
        // 旧一点的版本也不再提醒;更新的版本照常
        assertEquals(ReleasePushPolicy.Decision.Skip, p.decide(release("0.6.16.0", 96), false))
        assertEquals(ReleasePushPolicy.Decision.Notify, p.decide(release("0.6.17", 98), false))
        assertEquals(98, store.lastNotifiedCode())
    }

    @Test
    fun foregroundAlsoNotifies() {
        // 0.6.17:前台也弹系统通知(横幅),弹不了才退回 App 内提示,见 ReleasePushPolicy.delivery
        val p = ReleasePushPolicy("0.6.16", 96, ReleasePushPolicy.MemoryStore())
        assertEquals(ReleasePushPolicy.Decision.Notify, p.decide(release(), appVisible = true))
    }

    @Test
    fun upToDateDoesNotConsumeTheOnce() {
        val store = ReleasePushPolicy.MemoryStore()
        assertEquals(ReleasePushPolicy.Decision.Skip, ReleasePushPolicy("0.6.16.1", 97, store).decide(release(), false))
        assertEquals(0, store.lastNotifiedCode())
    }
}
