package ai.xianhuang.agent.voice

import org.junit.Assert.assertEquals
import org.junit.Test

/** 朗读前的断句:中文按句号和够长的逗号切;英语不切开缩写和小数,分句长度放大后一句话里的逗号不切。 */
class SentenceSplitterTest {
    private fun split(text: String, minClause: Int = 8, step: Int = 3): List<String> {
        val s = SentenceSplitter(minClause)
        // 像模型流式输出那样一小段一小段喂
        return text.chunked(step).flatMap { s.push(it) } + listOfNotNull(s.flush())
    }

    @Test fun chineseSplitsAtSentenceEnds() {
        assertEquals(listOf("好的。", "请问两周内能到岗吗？"), split("好的。请问两周内能到岗吗？"))
    }

    @Test fun englishAbbreviationsAndDecimalsStayTogether() {
        assertEquals(
            listOf("The shift runs from six a.m. to two p.m. on weekdays.", "Does that work for you?"),
            split("The shift runs from six a.m. to two p.m. on weekdays. Does that work for you?", minClause = 60),
        )
        assertEquals(listOf("The pay is 21.50 an hour."), split("The pay is 21.50 an hour.", minClause = 60))
    }

    @Test fun englishCommasDoNotSplitAShortSentence() {
        assertEquals(
            listOf("Okay, got it, thanks.", "Do you have a forklift certification?"),
            split("Okay, got it, thanks. Do you have a forklift certification?", minClause = 60),
        )
    }

    @Test fun trailingPeriodIsFlushedAtTheEnd() {
        assertEquals(listOf("Thanks.", "Goodbye."), split("Thanks. Goodbye.", minClause = 60))
    }

    @Test fun abbreviationsBeforeACapitalDoNotSplit() {
        assertEquals(
            listOf("We start at seven a.m. Monday to Saturday.", "Which days can you work?"),
            split("We start at seven a.m. Monday to Saturday. Which days can you work?", minClause = 60),
        )
        assertEquals(listOf("Ask for Mr. Carter at the yard."), split("Ask for Mr. Carter at the yard.", minClause = 60))
    }
}
