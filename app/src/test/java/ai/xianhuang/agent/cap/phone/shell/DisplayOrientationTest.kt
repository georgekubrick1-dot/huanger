package ai.xianhuang.agent.cap.phone.shell

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayOrientationTest {
    @Test fun landscapeLetterboxTurnsPortraitDisplay() {
        assertEquals(1, DisplayOrientation.rotation(720, 1600, 0, 720, 324))
    }
    @Test fun portraitLetterboxTurnsItBack() {
        assertEquals(0, DisplayOrientation.rotation(720, 1600, 1, 324, 720))
    }
    @Test fun alreadyMatchingAxesLeaveSystemRotationAlone() {
        for (rotation in listOf(1, 3)) assertNull(DisplayOrientation.rotation(720, 1600, rotation, 1600, 720))
        for (rotation in listOf(0, 2)) assertNull(DisplayOrientation.rotation(720, 1600, rotation, 720, 1600))
    }
    @Test fun naturalLandscapeAndInvalidWindowsAreHandled() {
        assertEquals(1, DisplayOrientation.rotation(1600, 720, 0, 324, 720))
        assertNull(DisplayOrientation.rotation(720, 1600, 0, -1, -1))
        assertNull(DisplayOrientation.rotation(720, 1600, 0, 500, 500))
    }
    @Test fun fixedActivityOrientationFillsMissingWindowGeometry() {
        for (orientation in listOf(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE)) {
            assertEquals(1, DisplayOrientation.rotation(720, 1600, 0, -1, -1, orientation))
            assertNull(DisplayOrientation.rotation(720, 1600, 1, -1, -1, orientation))
        }
        for (orientation in listOf(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT, ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT)) {
            assertEquals(0, DisplayOrientation.rotation(720, 1600, 1, -1, -1, orientation))
            assertNull(DisplayOrientation.rotation(720, 1600, 0, -1, -1, orientation))
        }
    }
    @Test fun unconstrainedActivityOrientationDoesNotInventRotation() {
        for (orientation in listOf(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR, ActivityInfo.SCREEN_ORIENTATION_LOCKED)) {
            assertNull(DisplayOrientation.rotation(720, 1600, 0, -1, -1, orientation))
        }
    }
    @Test fun realWindowGeometryTakesPrecedenceOverUnconstrainedRequest() {
        assertEquals(1, DisplayOrientation.rotation(720, 1600, 0, 720, 324,
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED))
    }

    // --- DisplayOrientationController (APP-1) ---

    private fun newController(): Triple<DisplayOrientationController, MutableList<String>, MutableList<String>> {
        val ops = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val controller = DisplayOrientationController(
            freeze = { id, rot -> ops += "freeze($id,$rot)"; true },
            thaw = { id -> ops += "thaw($id)"; true },
            log = { logs += it },
        )
        return Triple(controller, ops, logs)
    }

    @Test fun createDisplayResetsToNaturalAndUnlocks() {
        val (ctrl, ops, logs) = newController()
        ctrl.onDisplayCreated(7)
        assertEquals(listOf("freeze(7,0)", "thaw(7)"), ops)
        assertFalse(ctrl.isLocked(7))
        assertTrue(logs.any { "display_created" in it })

        // 主屏(0)永不触碰
        ops.clear()
        ctrl.onDisplayCreated(0)
        assertTrue(ops.isEmpty())
    }

    @Test fun lockLandscapeThenReleaseDisplayResetsAndUnlocks() {
        val (ctrl, ops, _) = newController()
        ctrl.sync(
            5,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 0,
                hasTopTask = true, taskId = 101,
                packageName = "com.PigeonGames.Phigros", topActivity = "GameActivity",
                letterboxed = true, letterboxFieldPresent = false,
                appWidth = 720, appHeight = 324,
            ),
        )
        assertTrue(ctrl.isLocked(5))
        assertEquals(listOf("freeze(5,1)"), ops)

        ops.clear()
        ctrl.onDisplayReleased(5, currentRotation = 1)
        assertFalse(ctrl.isLocked(5))
        assertEquals(listOf("freeze(5,0)", "thaw(5)"), ops)
    }

    @Test fun switchingAppBeforeLaunchResetsLockedLandscapeButKeepsSameApp() {
        val (ctrl, ops, _) = newController()
        ctrl.sync(
            5,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 0,
                hasTopTask = true, taskId = 101,
                packageName = "com.PigeonGames.Phigros", topActivity = "GameActivity",
                appWidth = 720, appHeight = 324,
            ),
        )
        ops.clear()

        // 同一横屏 App 再次拉起不来回抖动
        ctrl.onBeforeStartApp(5, "com.PigeonGames.Phigros", currentRotation = 1)
        assertTrue(ops.isEmpty())
        assertTrue(ctrl.isLocked(5))

        // 切换到其他竖屏 App 前立刻解锁并复位 0
        ctrl.onBeforeStartApp(5, "com.vivo.health", currentRotation = 1)
        assertEquals(listOf("freeze(5,0)", "thaw(5)"), ops)
        assertFalse(ctrl.isLocked(5))
    }

    @Test fun android14NullReturnAfterLockUnlocksWhenTaskOrActivityChanges() {
        val (ctrl, ops, logs) = newController()
        // 1. Phigros 触发锁横
        ctrl.sync(
            5,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 0,
                hasTopTask = true, taskId = 101,
                packageName = "com.PigeonGames.Phigros", topActivity = "GameActivity",
                letterboxed = true, letterboxFieldPresent = false,
                appWidth = 720, appHeight = 324,
            ),
        )
        assertTrue(ctrl.isLocked(5))
        ops.clear()

        // 2. 同一横屏游戏仍在运行,安卓 14 返回 0x0 + UNSPECIFIED -> 保持横屏锁,不振荡,诊断日志只记一次
        val sameTaskState = DisplaySyncState(
            bufferWidth = 720, bufferHeight = 1600, currentRotation = 1,
            hasTopTask = true, taskId = 101,
            packageName = "com.PigeonGames.Phigros", topActivity = "GameActivity",
            letterboxed = true, letterboxFieldPresent = false,
            appWidth = 0, appHeight = 0,
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
        )
        ctrl.sync(5, sameTaskState)
        ctrl.sync(5, sameTaskState)
        assertTrue(ops.isEmpty())
        assertTrue(ctrl.isLocked(5))
        assertEquals(1, logs.count { "null_keep_same_task" in it })

        // 3. 换到新竖屏任务,安卓 14 依然返回 0x0 + UNSPECIFIED(rotation=null) -> 主动解锁并复位 0
        ctrl.sync(
            5,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 1,
                hasTopTask = true, taskId = 102,
                packageName = "com.vivo.health", topActivity = "MainActivity",
                letterboxed = true, letterboxFieldPresent = false,
                appWidth = 0, appHeight = 0,
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            ),
        )
        assertEquals(listOf("freeze(5,0)", "thaw(5)"), ops)
        assertFalse(ctrl.isLocked(5))
        assertTrue(logs.any { "sync_null_unlock" in it && "lbField=false" in it })
    }

    @Test fun android14NullReturnUnlocksWhenRequestedOrientationClearedOrTaskRemoved() {
        val (ctrl, ops, _) = newController()
        // 通过 requestedOrientation 锁横(如视频全屏)
        ctrl.sync(
            6,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 0,
                hasTopTask = true, taskId = 201,
                packageName = "tv.danmaku.bili", topActivity = "PlayerActivity",
                letterboxed = false, letterboxFieldPresent = false,
                appWidth = 0, appHeight = 0,
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ),
        )
        assertEquals(listOf("freeze(6,1)"), ops)
        ops.clear()

        // 退出全屏后 requestedOrientation 回到 UNSPECIFIED,同一任务也要主动解锁
        ctrl.sync(
            6,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 1,
                hasTopTask = true, taskId = 201,
                packageName = "tv.danmaku.bili", topActivity = "PlayerActivity",
                letterboxed = false, letterboxFieldPresent = false,
                appWidth = 0, appHeight = 0,
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            ),
        )
        assertEquals(listOf("freeze(6,0)", "thaw(6)"), ops)
        assertFalse(ctrl.isLocked(6))

        // 再次锁横后,屏上无任务时也要主动解锁
        ops.clear()
        ctrl.sync(
            6,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 0,
                hasTopTask = true, taskId = 202,
                packageName = "com.PigeonGames.Phigros", topActivity = "GameActivity",
                appWidth = 720, appHeight = 324,
            ),
        )
        ops.clear()
        ctrl.sync(
            6,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 1,
                hasTopTask = false,
            ),
        )
        assertEquals(listOf("freeze(6,0)", "thaw(6)"), ops)
        assertFalse(ctrl.isLocked(6))
    }

    @Test fun explicitPortraitRotationResetsAndThawsInsteadOfLeavingLocked() {
        val (ctrl, ops, _) = newController()
        ctrl.sync(
            8,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 0,
                hasTopTask = true, taskId = 301,
                packageName = "com.PigeonGames.Phigros", topActivity = "GameActivity",
                appWidth = 720, appHeight = 324,
            ),
        )
        ops.clear()

        // 竖屏 letterbox 出现 -> 复位 0 并解锁
        ctrl.sync(
            8,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 1,
                hasTopTask = true, taskId = 302,
                packageName = "com.taobao.taobao", topActivity = "MainActivity",
                letterboxed = true, appWidth = 324, appHeight = 720,
            ),
        )
        assertEquals(listOf("freeze(8,0)", "thaw(8)"), ops)
        assertFalse(ctrl.isLocked(8))
    }

    @Test fun normalUnlockedDisplayDoesNotMistakenlyFreezeOrThaw() {
        val (ctrl, ops, _) = newController()
        // 正常未锁横的竖屏:安卓 14 返回 null、切 App、放屏都不误操作
        ctrl.sync(
            9,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 0,
                hasTopTask = true, taskId = 401,
                packageName = "com.vivo.health", topActivity = "MainActivity",
                letterboxed = true, letterboxFieldPresent = false,
                appWidth = 0, appHeight = 0,
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            ),
        )
        ctrl.onBeforeStartApp(9, "com.taobao.taobao", currentRotation = 0)
        ctrl.onDisplayReleased(9, currentRotation = 0)
        assertTrue(ops.isEmpty())
        assertFalse(ctrl.isLocked(9))
    }

    @Test fun syncSkipsModificationIfDisplayNoLongerOwned() {
        val (ctrl, ops, _) = newController()
        ctrl.sync(
            10,
            DisplaySyncState(
                bufferWidth = 720, bufferHeight = 1600, currentRotation = 0,
                hasTopTask = true, taskId = 501,
                appWidth = 720, appHeight = 324,
            ),
            isOwned = { false },
        )
        assertTrue(ops.isEmpty())
        assertFalse(ctrl.isLocked(10))
    }
}
