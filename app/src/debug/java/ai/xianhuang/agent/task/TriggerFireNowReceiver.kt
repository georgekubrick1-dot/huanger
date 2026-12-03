package ai.xianhuang.agent.task

import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.time.ZoneId

/**
 * 只进 debug 包的测试钩子(0.6.17 周期安排新开对话的验收用),不查登录归属,走和真闹钟一样的认领与派发:
 * - `--es op seed --es goal 帮我查一下天气 [--es reminder 该喝水了] [--es at 08:00]`:建一个原对话(用户一句 + 晃儿一句),
 *   在它上面挂一条每天 [at] 的安排,日志打出 thread/plan 编号;
 * - `--es op fire --es match 天气`:按 goal/提醒原文包含 match 找第一条开着的,马上到点派发。
 * `adb shell am broadcast -n xianhuang.mobile.dev/ai.xianhuang.agent.task.TriggerFireNowReceiver --es op seed ...`
 */
class TriggerFireNowReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                when (intent.getStringExtra("op") ?: "fire") {
                    "seed" -> seed(app, intent)
                    else -> {
                        val match = intent.getStringExtra("match").orEmpty()
                        val plan = TriggerRuntime.list(app).firstOrNull { it.enabled && (match.isEmpty() || match in it.goal || match in it.reminderText.orEmpty()) }
                        if (plan == null) Log.w(TAG, "no plan matches '$match'")
                        else { TriggerRuntime.fireForTest(app, plan.id); Log.i(TAG, "fired plan=${plan.id}") }
                    }
                }
            } catch (e: Exception) { Log.e(TAG, "hook failed", e) } finally { pending.finish() }
        }.start()
    }

    private fun seed(context: Context, intent: Intent) {
        val goal = intent.getStringExtra("goal") ?: "帮我查一下天气"
        val reminder = intent.getStringExtra("reminder")
        val at = intent.getStringExtra("at") ?: "08:00"
        val conversations = ConversationStore.shared(context)
        val thread = conversations.newConversation()
        val runKey = "seed-${System.currentTimeMillis()}"
        val now = System.currentTimeMillis()
        val ask = if (reminder != null) "每天 $at 提醒我：$reminder" else "每天 $at $goal"
        conversations.append(thread, Turn(ask, "好的，已经帮你建好，每天 $at 执行。", "succeeded", runKey = runKey, at = now, endedAt = now))
        val zone = ZoneId.systemDefault().id
        val plan = TriggerDefinition("hook-${System.currentTimeMillis()}", thread, goal, now + 3_600_000L, reminderText = reminder,
            calendarTime = at, calendarZone = zone, originRun = runKey)
        TriggerRuntime.schedule(context, plan.copy(nextAtMs = plan.calendarAfter(now)))
        Log.i(TAG, "seeded thread=$thread plan=${plan.id} runKey=$runKey")
    }

    private companion object { const val TAG = "HuangerTriggerHook" }
}
