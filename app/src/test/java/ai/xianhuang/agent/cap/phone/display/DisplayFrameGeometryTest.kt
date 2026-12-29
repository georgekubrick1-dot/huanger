package ai.xianhuang.agent.cap.phone.display

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayFrameGeometryTest {
    @Test fun portraitAndUpsideDownKeepLogicalDimensions() {
        for (rotation in listOf(0, 2)) {
            val geometry = DisplayFrameGeometry(720, 1600, rotation)
            assertEquals(720, geometry.width)
            assertEquals(1600, geometry.height)
            assertEquals(360 to 800, geometry.previewSize(geometry.previewWidth(360)))
        }
    }

    @Test fun bothLandscapeDirectionsSwapDimensionsAndPreviewAspect() {
        for (rotation in listOf(1, 3)) {
            val geometry = DisplayFrameGeometry(720, 1600, rotation)
            assertEquals(1600, geometry.width)
            assertEquals(720, geometry.height)
            assertEquals(800 to 360, geometry.previewSize(geometry.previewWidth(360)))
        }
    }

    @Test fun naturallyLandscapeDisplayCanRotateToPortrait() {
        for ((rotation, expected) in listOf(1 to (360 to 800), 0 to (800 to 360))) {
            val geometry = DisplayFrameGeometry(1600, 720, rotation)
            assertEquals(expected, geometry.previewSize(geometry.previewWidth(360)))
        }
    }

    @Test fun previewDoesNotUpscaleSmallFrames() {
        val geometry = DisplayFrameGeometry(36, 80, 3)
        assertEquals(80 to 36, geometry.previewSize(geometry.previewWidth(360)))
    }

    @Test fun highResPreviewUses1080OrTheRealShortSide() {
        // 平时 360,拉满时 1080
        assertEquals(360, DisplayFrameGeometry(1080, 2340, 0).previewShortSide(false))
        assertEquals(1080, DisplayFrameGeometry(1080, 2340, 0).previewShortSide(true))
        // 屏幕本身窄于 1080 时用实际短边,不放大
        assertEquals(720, DisplayFrameGeometry(720, 1600, 0).previewShortSide(true))
        // 1440p 的屏不超过 1080
        assertEquals(1080, DisplayFrameGeometry(1440, 3200, 0).previewShortSide(true))
        // 横屏按短边算:1080 高的横屏出 2340×1080
        val land = DisplayFrameGeometry(1080, 2340, 1)
        assertEquals(2340 to 1080, land.previewSize(land.previewWidth(land.previewShortSide(true))))
    }
}
