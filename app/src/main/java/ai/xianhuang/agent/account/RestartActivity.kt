package ai.xianhuang.agent.account

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Process

/**
 * 重启主进程的跳板(独立进程 `:restart`,思路同 ProcessPhoenix):主进程起它之后自杀,它再把主界面打开。
 * 退出登录封存、登录后解开个人数据都要一个干净的新进程([AccountData.restart])。在前台由用户操作触发,允许启动界面。
 */
class RestartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val main = intent.getIntExtra(EXTRA_PID, -1)
        if (main > 0) Process.killProcess(main)
        packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ?.let(::startActivity)
        finish()
        Process.killProcess(Process.myPid())
    }

    companion object {
        const val EXTRA_PID = "main_pid"
        const val PROCESS_SUFFIX = ":restart"
    }
}
