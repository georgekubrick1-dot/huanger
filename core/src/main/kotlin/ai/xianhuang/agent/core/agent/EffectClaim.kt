package ai.xianhuang.agent.core.agent

/**
 * 回答正文里「已确认 / 已完成」这类说法和账本对不上时降级(0732 E 开评测 set-rotate 第 2 次:账本标了未确认,
 * 末尾也附了「没能确认」,正文第一句却是「已确认：自动旋转现在是关闭状态」,实际没生效)。
 *
 * 只在 `e.handback`=on、有未确认(或没做成)的写操作时由 [EffectGate.afterAnswer] 调用;不改提示词,纯文字替换:
 * - 逐句看:句子里有把事说成已确认、已完成的词([CLAIM]),并且这句没有点名任何已确认的写操作,就把那个词换成 [SOFT];
 * - 点名了已确认那一笔(对象文字出现在句子里)、又没点名未确认那几笔的句子保留,真确认了的照常说已确认;
 * - 前面带「没 / 未 / 不 / 无法」的(「没能确认」「未完成」)不是说成,不动。
 */
internal object EffectClaim {
    const val SOFT = "做了但没确认"

    private val CLAIM = Regex("(?<![没未不无能法])(?:已经确认过?|已确认|确认过了|确认好了|已经完成|已完成|完成了|已办好|办好了|已搞定|搞定了)")
    private val SENTENCE = Regex("(?<=[。！？!?\\n])")

    /** [open]:未确认或没做成的几笔;[confirmed]:交回答前读回确认了的几笔。没有要改的原样返回。 */
    fun soften(answer: String, open: List<Effect>, confirmed: List<Effect>): String {
        if (open.isEmpty() || !CLAIM.containsMatchIn(answer)) return answer
        val openNames = open.flatMap(::names)
        val okNames = confirmed.flatMap(::names)
        return answer.split(SENTENCE).joinToString("") { s ->
            val keep = okNames.any { it in s } && openNames.none { it in s }
            if (keep) s else CLAIM.replace(s, SOFT)
        }
    }

    /** 一笔在回答里可能被点名的文字:对象,以及期望里的文字(太短的不算,免得误认)。 */
    private fun names(e: Effect): List<String> = listOfNotNull(
        e.target,
        (e.expect as? EffectExpect.Present)?.text,
        (e.expect as? EffectExpect.Absent)?.text,
        (e.expect as? EffectExpect.Value)?.key,
    ).map { it.trim() }.filter { it.length >= 2 }.distinct()
}
