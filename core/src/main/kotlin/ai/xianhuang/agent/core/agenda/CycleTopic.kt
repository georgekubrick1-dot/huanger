package ai.xianhuang.agent.core.agenda

/**
 * 经期话题接续(6300,0.7.1.2):上一轮在聊经期(开启关怀、读美柚、问推算),这一轮是一句很短、没再说「经期」的追问
 * (「11月去哪了？」「怎么直接到12月了」),这句多半还在说经期,不是要查行程路线。
 * 只认这种短追问;这句自己就说了经期,或明显换了话题(很长、带别的事)时不接。
 */
object CycleTopic {
    private val TERMS = Regex("经期|生理期|月经|大姨妈|姨妈|例假|来潮|美柚|cycle_care|period", RegexOption.IGNORE_CASE)

    /** 追问最长几个字(去掉空白)。 */
    const val MAX_FOLLOWUP_CHARS = 24

    fun mentions(text: String): Boolean = TERMS.containsMatchIn(text)

    /** 上一轮([priorUser]/[priorOutcome])在聊经期,这句 [words] 是不提经期的短追问。 */
    fun continues(priorUser: String?, priorOutcome: String?, words: String): Boolean {
        val said = words.filterNot(Char::isWhitespace)
        if (said.isEmpty() || said.length > MAX_FOLLOWUP_CHARS || mentions(said)) return false
        return mentions(priorUser.orEmpty()) || mentions(priorOutcome.orEmpty())
    }
}
