package ai.xianhuang.agent.ui

import ai.xianhuang.agent.voice.HoldToTalk.Destination
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceRegionsTest {
    @Test fun actualCardBoundsWinOverDistanceAndEveryOutsideEdgeCancels() {
        val bounds = Rect(10f, 20f, 210f, 120f)
        fun aim(x: Float, y: Float, distance: Float, expected: Destination) {
            assertEquals(expected, voiceDrop(Offset(x, y), distance, 80f, bounds))
        }
        aim(100f, 200f, 80f, Destination.Send)
        aim(10f, 20f, 200f, Destination.Edit)
        aim(209f, 119f, 200f, Destination.Edit)
        aim(100f, 60f, 0f, Destination.Edit)
        for (p in listOf(Offset(9f, 60f), Offset(210f, 60f), Offset(100f, 19f), Offset(100f, 120f))) {
            aim(p.x, p.y, 200f, Destination.Cancel)
        }
        aim(100f, 200f, 0f, Destination.Send)
        assertEquals(Destination.Cancel, voiceDrop(Offset.Zero, 81f, 80f, null))
    }
}
