package ai.xianhuang.agent.core.agent

/**
 * 随调用写的旁白(进度说明)语言不对时换成这一步工具的界面说法(0.7.1.2 问题 1:淘宝那次界面是中文、晃儿旁白写成英文)。
 * 只看显示,不重问模型、不多调一次模型;界面语言是中文时才管,英文等其他界面语言不过滤。
 * 旁白很短,判定门槛比回答语言检查([ReplyLanguage.MIN_ANSWER_UNITS])低:引号、括号里的字(商品名、页面原文)不算;短短一句英文(六个词以内)也算外文。
 */
internal object NarrationLanguage {
    /** 旁白里至少这么多个可数的字词才判(「OK」「Taobao」这类一两个词不判)。 */
    const val MIN_UNITS = 3
    /** 中文单位占比低于它就算外文旁白。 */
    const val CHINESE_SHARE = 0.3

    /** 界面语言([replyLanguage],FallbackLanguage 的英文语言名,如 Simplified Chinese)是中文。没给时按默认简体中文。 */
    fun chineseUi(replyLanguage: String?): Boolean = (replyLanguage ?: FallbackLanguage.DEFAULT).contains("Chinese", ignoreCase = true)

    /**
     * 界面是中文而旁白 [text] 明显是外文时返回 true。用户自己就是用外文说的([userWords] 里外文多于中文,如全英文提问)不算:
     * 照用户那句的语言写旁白是对的。
     */
    fun foreign(text: String, replyLanguage: String?, userWords: String = ""): Boolean {
        if (!chineseUi(replyLanguage) || text.isBlank()) return false
        val said = ReplyLanguage.units(userWords, skipNames = false)
        if (said.values.sum() >= ReplyLanguage.MIN_USER_UNITS && (said[ReplyLanguage.CHINESE] ?: 0) < said.values.sum() * CHINESE_SHARE) return false
        val units = ReplyLanguage.units(ReplyLanguage.stripQuoted(text), skipNames = false)
        val total = units.values.sum()
        if (total < MIN_UNITS) return false
        val chinese = units[ReplyLanguage.CHINESE] ?: 0
        return chinese < total * CHINESE_SHARE
    }

    /**
     * 要显示的旁白:语言对就原样;外文时换成 [label](这一步工具的界面说法,如「打开 App」),取不到工具说法时为空串(不显示)。
     */
    fun shown(text: String, replyLanguage: String?, label: String?, userWords: String = ""): String =
        if (!foreign(text, replyLanguage, userWords)) text else label?.trim().orEmpty()
}
