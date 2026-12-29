package ai.xianhuang.agent.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 旧手机核对框「取消」真的拒绝请求;新手机收到「已拒绝」后停止倒计时并说明;安全中心实时刷新(0.7.0.3)。 */
class HandoffRejectUiTest {
    private val dialogs get() = File("src/main/java/ai/xianhuang/agent/ui/SyncKeyDialogs.kt").readText()

    @Test fun cancelInApproveDialogCallsReject() {
        val approve = dialogs.substringAfter("internal fun HandoffApproveDialog(")
        val cancel = approve.substringAfter("handoff-approve-reject").let { approve.substringBefore("handoff-approve-reject") }
        assertTrue(cancel.contains("actions.rejectHandoff(pending)"))
        assertTrue(cancel.contains("onRejected()"))
    }

    @Test fun newPhoneStopsCountdownOnRejected() {
        assertTrue(dialogs.contains("E2eSync.HandoffPoll.Rejected -> {\n                            session.wipe(); handoffDone = true"))
        assertTrue(dialogs.contains("e.action == \"approved\" || e.action == \"rejected\""))
        assertTrue(dialogs.contains("对方已拒绝"))
        // 倒计时文案只在没结束时显示
        assertTrue(dialogs.contains("if (!handoffDone && handoffLeftSec > 0)"))
    }

    @Test fun safetyCenterUsesTheLiveWatch() {
        val main = File("src/main/java/ai/xianhuang/agent/ui/MainActivity.kt").readText()
        assertTrue(main.contains("handoffWatch.run(app.realtime.events)"))
    }
}
