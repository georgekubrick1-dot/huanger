package ai.xianhuang.agent.ui.biz

import android.content.Context

/**
 * 业务页面与基础层的接线处:把 F1a 的接口客户端(`Biz.of(context).api`、`BizCards`)和 F1b 的私聊仓库
 * 转成页面用的 [BizPages]。页面层只认 [BizPages],基础层的类型只在这个文件和 `BizApiPages.kt` 里出现。
 *
 * 基础层没装上(没登录闲晃账号、用自己的模型)时 [pages] 返回 null:侧栏不显示业务入口,对话里不画卡片。
 */
object BizWiring {
    @Volatile private var override: BizPages? = null

    /** 单测、界面测试换成假的。 */
    fun install(pages: BizPages?) { override = pages }

    fun pages(context: Context): BizPages? = override ?: BizApiPages.of(context.applicationContext)
}
