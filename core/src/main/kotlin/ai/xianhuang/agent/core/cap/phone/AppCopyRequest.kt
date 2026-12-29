package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.uistate.Hant

/**
 * 用户点名要 App 的另一份(分身、双开、第二个 X、工作资料里的那份)。只看用户自己说的话。
 * 用户点名要分身而手机上没有时,phone_launch_app 先拦一次,不拿主应用静默顶替(0.6.14 K12s S13b)。
 */
internal object AppCopyRequest {
    private val COPY = Regex(
        "分身|双开|多开|克隆|第二个|第2个|工作资料|工作空间|" +
            "(?i)\\b(?:clone|second\\s+(?:copy|account)|another\\s+copy|work\\s+profile)\\b",
    )
    /** 说的是「第二个视频」「第二个结果」这类东西,不是第二份 App。 */
    private val NOT_APP = Regex("第[二2]个(视频|结果|商品|帖子|链接|选项|评论|笔记|店|家|人|按钮|标签|页|文件|群|照片|图片|消息|聊天|联系人|地址|订单|号码|位置)")

    fun asked(said: List<String>): Boolean = said.any { s ->
        val t = Hant.fold(s)
        COPY.findAll(t).any { m -> NOT_APP.find(t, m.range.first)?.range?.first != m.range.first }
    }
}
