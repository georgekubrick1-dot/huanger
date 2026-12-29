package ai.xianhuang.agent.core.agent

/**
 * 任务跑着时用户又发的一条并进了当前任务(插话):它要的结果得出现在最终回答里。
 *
 * 0.7.3.5 荣耀回归 F-08:查设置七个页面的任务跑到一半,用户插进来一件文件的事(建文件、读出来、改一行、求和、删掉,
 * 「每一步的结果都告诉我」)。晃儿做完只随调用说了一句「文件任务已经全部完成」,最终回答只讲了七个页面,文件那件事的结果从头到尾没给用户。
 *
 * 纯函数,不调模型:只看回答里提没提到那句话说的东西(英文、数字词和中文二字片段),几乎没提到的算没交代。
 * 宁可漏判不多判:很短的话(「快点」「好的」)不算另一件事;提到了一部分的算交代过。判出来也只在收下回答前提醒一次(见 AgentLoopAnswerGuards)。
 */
internal object SteerReport {
    private val LATIN = Regex("[A-Za-z0-9][A-Za-z0-9._-]+")
    private val CJK = Regex("[\\u4e00-\\u9fff]+")

    /** 少于这么多个片段的话太短,看不出是另一件事。 */
    const val MIN_TERMS = 6
    /** 回答里出现的片段不到这个比例,算没交代。 */
    const val MIN_SHARE = 0.15

    /** 一句话里拿来比对的片段:英文、数字词(小写)和连着的中文每两个字。 */
    fun terms(words: String): Set<String> =
        LATIN.findAll(words).map { it.value.lowercase() }.toSet() +
            CJK.findAll(words).flatMap { it.value.windowed(2) }.toSet()

    /** [steers](本轮并进来的话,先后顺序)里,[answer] 几乎没提到的那些。 */
    fun unreported(steers: List<String>, answer: String): List<String> {
        val a = answer.lowercase()
        return steers.distinct().filter { s ->
            val t = terms(s)
            t.size >= MIN_TERMS && t.count { it in a } < t.size * MIN_SHARE
        }
    }
}
