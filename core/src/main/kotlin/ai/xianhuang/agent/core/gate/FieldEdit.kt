package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.IrrevAction

/**
 * 清空、改写输入框和搜索框里的字是编辑,不是删除:不论用什么手段(clear_text、框里的清空 ×、全选删除、退格、type_text 覆盖)都不先问。
 * 只有删 App 里的数据、记录、订单、地址、聊天、收藏、文件,删提醒、日程,清空购物车,注销,退群才算删除。
 *
 * 0.7.2.0 线上(11-21「iPhone 折叠屏比价」):模型被检测器误拦十几次后,自己申报了
 * 「action=delete,对象:闲鱼搜索框中已有的关键词「电瓶车二手」,内容:清空搜索框里的旧搜索词…换成 iPhone Duo 512G」,
 * 出了一张「要你同意:删除 · 删除后找不回来」卡。这里在申报入口把这种申报认出来,不出卡,直接放行。
 */
object FieldEdit {
    /**
     * 说的是输入框、搜索框和框里的字。「框里 / 框中 / 框内」前面是确认、对话、弹、提示时说的是弹窗(确认框里、对话框中),不算。
     */
    private const val FIELD_WORDS =
        "搜索框|搜索栏|搜索条|输入框|输入栏|文本框|文字框|编辑框|地址栏|搜索词|关键词|关键字|(?<!确认|对话|弹|提示)框[里中内]|已输入|输入的(?:文字|内容)|" +
            "search ?(?:box|bar|field|query|term)|text ?(?:box|field)|input ?(?:box|field)|keyword"
    private val FIELD = Regex(FIELD_WORDS, RegexOption.IGNORE_CASE)
    /** 动作是清空、删字、改写。 */
    private val EDIT = Regex("清空|清除|删除|删掉|删去|去掉|改成|换成|替换|覆盖|改写|重写|重新输入|clear|delete|erase|replace|overwrite", RegexOption.IGNORE_CASE)
    /** App 里的数据、记录:这些照旧先问(搜索历史也是记录)。只有框里原来的词([BOX_WORDS])不看,别的引号里的字照看。 */
    private val RECORD = Regex(
        "历史|记录|订单|聊天|会话|消息|地址簿|收货地址|收藏|购物车|文件|照片|相册|提醒|日程|闹钟|账号|账户|注销|群|草稿|评论|联系人|好友|笔记|备忘|" +
            "history|record|order|chat|message|cart|file|photo|reminder|account|contact",
        RegexOption.IGNORE_CASE,
    )
    /**
     * 说的是弹窗和按钮(确认框、对话框、弹窗里的「删除」按钮):点它是在做那件事,不是改输入框里的字,一律不走这条放行。
     * 0.7.2.1 荣耀 AGI-AN00 系统时钟(run 20261122-081103-xv6ad1):申报「时钟删除确认框里的「删除」按钮」被「框里」认成输入框,
     * 「闹钟」又只在引号里被去掉了,回了 approved:true 却没出卡、没登记同意;点按那边照旧拦,模型两头对不上,只能转人工。
     */
    private val DIALOG = Regex("确认框|对话框|提示框|弹窗|弹框|弹出框|按钮|dialog|button|pop-?up", RegexOption.IGNORE_CASE)
    private const val QUOTES = "「[^」]*」|“[^”]*”|\"[^\"]*\"|『[^』]*』|‘[^’]*’|'[^']*'"
    private val QUOTED = Regex(QUOTES)
    /** 框里原来的词:紧跟在输入框词后面的那一对引号(中间最多隔「里的」「中已有的」这样几个字)。只有它不参与「是不是记录、是不是弹窗」的判断。 */
    private val BOX_WORDS = Regex("(?:$FIELD_WORDS)[^「“\"『‘'，。；,.;\\s]{0,6}($QUOTES)", RegexOption.IGNORE_CASE)

    /** 这次申报的只是清空、改写输入框或搜索框里的字。 */
    fun declared(action: IrrevAction, target: String, content: String): Boolean {
        if (action != IrrevAction.delete && action != IrrevAction.other) return false
        val said = "$target $content"
        // 引号里的字不能把一句话变成「说的是输入框」「动作是清空」
        val bare = said.replace(QUOTED, " ")
        // 记录词、弹窗词:除了框里原来的词,连引号里的一起看
        val outside = BOX_WORDS.replace(said) { m -> m.value.removeSuffix(m.groupValues[1]) + " " }
        return FIELD.containsMatchIn(bare) && EDIT.containsMatchIn(bare) && !RECORD.containsMatchIn(outside) && !DIALOG.containsMatchIn(outside)
    }

    /** 给模型的话:不用申请,直接改框里的字。 */
    const val HINT = "Clearing or rewriting the text in an input or search box is editing, not deleting: it needs no approval and no card was shown. " +
        "Do it directly: phone_clear_text on the box (or its point), then phone_type_text the new words. " +
        "Do not tap search-history delete buttons to change a search word."
}
