package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.capsule.CapsuleVoice.Box
import ai.xianhuang.agent.capsule.CapsuleVoice.Drop
import ai.xianhuang.agent.voice.HoldToTalk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.0.1 一键停止:晃儿干活时长按胶囊多一个「停止」,松开在上面停的是那件事(和通知栏「停止」同一条 TaskService.cancel)。 */
class CapsuleStopTest {
    private val safe = Box(36f, 120f, 1044f, 2300f)

    @Test fun stopOnlyWhileWorking() {
        assertEquals("k", CapsuleStop.target(CapsuleKind.Running, "k"))
        assertEquals("k", CapsuleStop.target(CapsuleKind.NeedTakeover, "k"))
        assertEquals("k", CapsuleStop.target(CapsuleKind.Held, "k"))
        assertNull(CapsuleStop.target(CapsuleKind.Idle, "k"))
        assertNull(CapsuleStop.target(CapsuleKind.Done, "k"))
        assertNull(CapsuleStop.target(CapsuleKind.Running, null))
        assertNull(CapsuleStop.target(null, "k"))
    }

    @Test fun stopIsTheFourthTargetFarthestFromTheBall() {
        val ball = Box(36f, 1000f, 156f, 1120f)
        val t = CapsuleVoice.targets(ball, DockSide.Left, safe, size = 192f, gap = 36f, offset = 42f, stop = true)
        val stop = t.stop!!
        assertTrue(t.cancel.right < stop.left)
        assertTrue(stop.right <= safe.right)
        assertEquals(Drop.Stop, t.hit(stop.centerX, stop.centerY))
        assertEquals(4, t.all.size)
        // 不要停止时仍是原来那三个
        assertNull(CapsuleVoice.targets(ball, DockSide.Left, safe, 192f, 36f, 42f).stop)
    }

    @Test fun releasingOnStopDropsTheSpeech() {
        // 停止和取消一样,说的话不发出去
        assertEquals(HoldToTalk.Destination.Cancel, CapsuleVoice.destination(Drop.Stop))
    }
}
