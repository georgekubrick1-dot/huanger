package ai.xianhuang.agent.ui.biz

import android.content.Context
import android.content.Intent
import ai.xianhuang.agent.ui.MainActivity

/**
 * 从 App 外面(系统通知、别的组件)打开闲晃的某一页。私聊通知点开进私聊页、消息盒子通知进消息盒子,
 * 都是在 MainActivity 上带 [MainActivity.EXTRA_OPEN_BIZ]。
 */
object BizLinks {
    fun intent(context: Context, page: BizPage): Intent =
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_BIZ, BizPage.encode(page))

    fun conversation(context: Context, conversationId: String): Intent = intent(context, BizPage.Conversation(conversationId))

    fun inbox(context: Context): Intent = intent(context, BizPage.Inbox)
}
