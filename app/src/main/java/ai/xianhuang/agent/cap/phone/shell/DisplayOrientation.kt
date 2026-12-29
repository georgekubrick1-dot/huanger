package ai.xianhuang.agent.cap.phone.shell

import android.content.pm.ActivityInfo
import java.util.concurrent.ConcurrentHashMap

/** 后台屏不抢主屏焦点时,系统可能把横屏 Activity 缩在竖屏顶部。按系统报告的应用窗口比例纠正屏方向。 */
internal object DisplayOrientation {
    fun rotation(
        bufferWidth: Int,
        bufferHeight: Int,
        current: Int,
        appWidth: Int,
        appHeight: Int,
        requestedOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
    ): Int? {
        if (bufferWidth == bufferHeight) return null
        val appLandscape = isAppLandscape(appWidth, appHeight, requestedOrientation) ?: return null
        val naturalLandscape = bufferWidth > bufferHeight
        val currentLandscape = if (current % 2 == 0) naturalLandscape else !naturalLandscape
        if (currentLandscape == appLandscape) return null
        return if (naturalLandscape == appLandscape) 0 else 1
    }

    internal fun isAppLandscape(
        appWidth: Int,
        appHeight: Int,
        requestedOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
    ): Boolean? = when {
        appWidth > 0 && appHeight > 0 && appWidth != appHeight -> appWidth > appHeight
        else -> requestedLandscape(requestedOrientation)
    }

    private fun requestedLandscape(orientation: Int): Boolean? = when (orientation) {
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> true
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT -> false
        else -> null
    }
}

/** 单次同步时从任务栈和虚拟屏上采到的方向现场,供 [DisplayOrientationController] 判定是否锁横或复位。 */
internal data class DisplaySyncState(
    val bufferWidth: Int,
    val bufferHeight: Int,
    val currentRotation: Int,
    val hasTopTask: Boolean,
    val taskId: Int = -1,
    val packageName: String? = null,
    val topActivity: String? = null,
    val letterboxed: Boolean = true,
    val letterboxFieldPresent: Boolean = true,
    val appWidth: Int = 0,
    val appHeight: Int = 0,
    val requestedOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
)

/**
 * 管理 Huanger 虚拟屏的旋转锁定与自然方向复位(永远不碰主屏 displayId <= 0):
 * - 建屏时先复位到自然方向(0)并解除旋转锁,清掉系统按虚拟屏 uniqueId 残留的上次横屏锁;
 * - 切 App 启动前、放屏/releaseAll 释放前,只要这块屏曾被我们锁过(或仍处在非自然方向),立刻复位到 0 并解锁;
 * - 同步时若 [DisplayOrientation.rotation] 返回 0,复位到 0 并解锁(不再只 freeze(0) 留着锁);
 * - 安卓 14 上 letterbox 宽高为 0 且 requestedOrientation=UNSPECIFIED 时探测返回 null:
 *   若这块屏此前被我们锁成非自然方向,且顶层任务/包/页面已变、或原锁来自 requestedOrientation,主动解锁复位;
 *   若是原本未锁横的正常竖屏,或锁横的同一个横屏任务/页面仍在运行,不误操作也不来回抖动。
 */
internal class DisplayOrientationController(
    private val freeze: (displayId: Int, rotation: Int) -> Boolean,
    private val thaw: (displayId: Int) -> Boolean,
    private val log: (String) -> Unit = {},
) {
    private data class DisplayLock(
        val rotation: Int,
        val taskId: Int,
        val packageName: String?,
        val topActivity: String?,
        val viaRequestedOrientation: Boolean,
        val loggedNullKeep: Boolean = false,
    )

    private val locked = ConcurrentHashMap<Int, DisplayLock>()

    /** 建屏完成后立刻复位自然方向并解除可能按 uniqueId 残留的旋转锁。 */
    fun onDisplayCreated(displayId: Int) {
        if (displayId <= 0) return
        locked.remove(displayId)
        resetToNatural(displayId, "display_created")
    }

    /** 往虚拟屏启动其他 App 之前,若屏曾被我们锁横(或仍处于非自然方向),先复位到自然方向。 */
    fun onBeforeStartApp(displayId: Int, packageName: String?, currentRotation: Int = 0) {
        if (displayId <= 0) return
        val prev = locked[displayId]
        if (prev != null) {
            val samePackage = packageName != null && prev.packageName != null && prev.packageName == packageName
            if (samePackage) return
            locked.remove(displayId)
            resetToNatural(displayId, "start_app(prevPkg=${prev.packageName},nextPkg=$packageName,curRot=$currentRotation)")
        } else if (currentRotation != 0) {
            resetToNatural(displayId, "start_app_rotated(nextPkg=$packageName,curRot=$currentRotation)")
        }
    }

    /** 放屏 / releaseAll 释放 VirtualDisplay 之前,解除旋转锁并复位自然方向。 */
    fun onDisplayReleased(displayId: Int, currentRotation: Int = 0) {
        if (displayId <= 0) return
        val prev = locked.remove(displayId)
        if (prev != null) {
            resetToNatural(displayId, "display_released_locked(rot=${prev.rotation},task=${prev.taskId},curRot=$currentRotation)")
        } else if (currentRotation != 0) {
            resetToNatural(displayId, "display_released_rotated(curRot=$currentRotation)")
        }
    }

    fun clearAll() {
        locked.clear()
    }

    fun isLocked(displayId: Int): Boolean = locked.containsKey(displayId)

    /** 按顶层任务与窗口比例同步单块虚拟屏的方向。 */
    fun sync(displayId: Int, state: DisplaySyncState, isOwned: () -> Boolean = { true }) {
        if (displayId <= 0) return
        val prev = locked[displayId]
        if (!state.hasTopTask) {
            if (prev != null && isOwned()) {
                locked.remove(displayId)
                resetToNatural(displayId, "sync_no_task(prevTask=${prev.taskId},curRot=${state.currentRotation})")
            }
            return
        }

        val effectiveAppW = if (state.letterboxed) state.appWidth else 0
        val effectiveAppH = if (state.letterboxed) state.appHeight else 0
        val target = DisplayOrientation.rotation(
            state.bufferWidth,
            state.bufferHeight,
            state.currentRotation,
            effectiveAppW,
            effectiveAppH,
            state.requestedOrientation,
        )

        if (target != null) {
            if (!isOwned()) return
            if (target == 0) {
                locked.remove(displayId)
                resetToNatural(
                    displayId,
                    "sync_natural(task=${state.taskId},pkg=${state.packageName},curRot=${state.currentRotation}," +
                        "lb=${state.letterboxed},lbField=${state.letterboxFieldPresent}," +
                        "app=${state.appWidth}x${state.appHeight},req=${state.requestedOrientation})",
                )
            } else {
                val viaReq = effectiveAppW <= 0 || effectiveAppH <= 0 || effectiveAppW == effectiveAppH
                val ok = freeze(displayId, target)
                if (ok) {
                    locked[displayId] = DisplayLock(
                        rotation = target,
                        taskId = state.taskId,
                        packageName = state.packageName,
                        topActivity = state.topActivity,
                        viaRequestedOrientation = viaReq,
                    )
                }
                log(
                    "orientation lock display=$displayId target=$target ok=$ok task=${state.taskId} " +
                        "pkg=${state.packageName} act=${state.topActivity} curRot=${state.currentRotation} " +
                        "buf=${state.bufferWidth}x${state.bufferHeight} lb=${state.letterboxed} " +
                        "lbField=${state.letterboxFieldPresent} app=${state.appWidth}x${state.appHeight} " +
                        "req=${state.requestedOrientation} viaReq=$viaReq",
                )
            }
            return
        }

        // target == null: 正常未锁横的屏不误操作
        if (prev == null) return

        val appLandscape = DisplayOrientation.isAppLandscape(effectiveAppW, effectiveAppH, state.requestedOrientation)
        val naturalLandscape = state.bufferWidth > state.bufferHeight
        val lockedLandscape = if (prev.rotation % 2 == 0) naturalLandscape else !naturalLandscape
        if (appLandscape != null && appLandscape == lockedLandscape) {
            // 顶层任务仍明确要求当前锁定的方向,更新归属任务后保持锁定
            if (prev.taskId != state.taskId || prev.packageName != state.packageName || prev.topActivity != state.topActivity) {
                locked[displayId] = prev.copy(
                    taskId = state.taskId,
                    packageName = state.packageName,
                    topActivity = state.topActivity,
                    viaRequestedOrientation = effectiveAppW <= 0 || effectiveAppH <= 0 || effectiveAppW == effectiveAppH,
                    loggedNullKeep = false,
                )
            }
            return
        }

        val taskChanged = prev.taskId < 0 || state.taskId < 0 || state.taskId != prev.taskId
        val pkgChanged = prev.packageName != null && state.packageName != null && state.packageName != prev.packageName
        val actChanged = prev.topActivity != null && state.topActivity != null && state.topActivity != prev.topActivity
        if (taskChanged || pkgChanged || actChanged || prev.viaRequestedOrientation) {
            if (!isOwned()) return
            locked.remove(displayId)
            resetToNatural(
                displayId,
                "sync_null_unlock(prevTask=${prev.taskId},curTask=${state.taskId}," +
                    "prevPkg=${prev.packageName},curPkg=${state.packageName}," +
                    "prevAct=${prev.topActivity},curAct=${state.topActivity}," +
                    "viaReq=${prev.viaRequestedOrientation},curRot=${state.currentRotation}," +
                    "lb=${state.letterboxed},lbField=${state.letterboxFieldPresent}," +
                    "app=${state.appWidth}x${state.appHeight},req=${state.requestedOrientation})",
            )
        } else if (!prev.loggedNullKeep) {
            locked[displayId] = prev.copy(loggedNullKeep = true)
            log(
                "orientation null_keep_same_task display=$displayId task=${state.taskId} " +
                    "pkg=${state.packageName} act=${state.topActivity} curRot=${state.currentRotation} " +
                    "lb=${state.letterboxed} lbField=${state.letterboxFieldPresent} " +
                    "app=${state.appWidth}x${state.appHeight} req=${state.requestedOrientation}",
            )
        }
    }

    private fun resetToNatural(displayId: Int, reason: String) {
        val freezeOk = freeze(displayId, 0)
        val thawOk = thaw(displayId)
        log("orientation reset display=$displayId to=0 reason=$reason freezeOk=$freezeOk thawOk=$thawOk")
    }
}
