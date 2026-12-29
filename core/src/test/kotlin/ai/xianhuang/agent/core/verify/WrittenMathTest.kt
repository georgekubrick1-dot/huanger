package ai.xianhuang.agent.core.verify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 回答里写明的算式和算出来的、屏上读到的对不上(0.7.3.5 红米 R9)。 */
class WrittenMathTest {
    /** R9 那一屏:历史里是前面算对的几题,当前算式栏是用户改过之后的「11912」。 */
    private val screen = """
        12×34+56= 464
        25×16-7= 393
        123×45= 5,535
        11912
        = 11,912
    """.trimIndent()

    @Test fun r9AnswerIsCaught() {
        val answer = """
            6 道题都在计算器里依次算完，每道算完先清零再算下一道，结果如下：
            1. 123×45 = **5,535**
            2. 678+912 = **11,912**
            3. 1000−377 = **623**
            4. 56×78 = **4,368**
            5. 999÷27 = **37**
            6. 2468+1357 = **3,825**
        """.trimIndent()
        val m = WrittenMath.mismatch(answer, screen)!!
        assertEquals("678+912 = 11,912", m.claim)
        assertEquals("678+912", m.left)
        assertEquals("1590", m.expected)
    }

    @Test fun correctAnswersPass() {
        for (ok in listOf(
            "1. 123×45 = **5,535**\n2. 678+912 = **1,590**\n3. 1000−377 = 623",
            "12×34+56=464，25×16-7=393",
            "999÷27 = 37，10÷3=3.33，10 / 4 = 2.5，1÷3=0.3333",
            "3-5=-2，2*3=6，0.1+0.2=0.3",
            "结果是 1,590。",
        )) assertNull(ok, WrittenMath.mismatch(ok, screen))
    }

    @Test fun simpleCalculatorOrderAlsoCounts() {
        // 简易计算器从左到右算:2+3×4 显示 20
        assertNull(WrittenMath.mismatch("2+3×4=20", ""))
        assertNull(WrittenMath.mismatch("2+3×4=14", ""))
        assertEquals("14", WrittenMath.mismatch("2+3×4=15", "")!!.expected)
    }

    @Test fun whatTheScreenLiterallyShowsIsNotQuestioned() {
        // App 自己把这条算式显示成这个结果(特殊的运算规则):照屏上的报不算对不上
        assertNull(WrittenMath.mismatch("200+10% = 220", "200+10%= 220"))
        assertNull(WrittenMath.mismatch("7÷2 = 3", "历史\n7÷2\n= 3"))
        assertNull(WrittenMath.mismatch("5+5 = **55**", "5 + 5 ＝ 55"))
        // 屏上的结果只是前几位相同,不算原样有
        assertEquals("16", WrittenMath.mismatch("8+8 = 11", "8+8=119")!!.expected)
    }

    /** 0.7.3.20:运算符两边有空格时算式从头算,不从中间截开(honor-xhs-19-s3r30a2 原话,以前从 20 算起成了 27)。 */
    @Test fun spacedExpressionsAreReadFromTheStart() {
        assertNull(WrittenMath.mismatch("相加得到：2 + 20 + 4 + 2 + 1 + 0 + 0 = 29", ""))
        assertNull(WrittenMath.mismatch("- 3 + 4 = 7\n- 12 - 5 = 7", ""))
        assertNull(WrittenMath.mismatch("(2+3) + 3 + 4 = 12", ""))
        assertNull(WrittenMath.mismatch("2 元 + 20 + 4 = 26", ""))
        // 从头算确实不对的照样拦
        val m = WrittenMath.mismatch("相加得到：2 + 20 + 4 = 29", "")!!
        assertEquals("2 + 20 + 4", m.left); assertEquals("26", m.expected)
        assertEquals("1590", WrittenMath.mismatch("- 678 + 912 = 11,912", "")!!.expected)
    }

    @Test fun thingsThatAreNotPlainArithmeticAreLeftAlone() {
        for (skip in listOf(
            "营业时间 9:30-10:00=30 分钟",
            "2026-12-10 = 周四",
            "折扣 50%×200=100",
            "2小时+30分钟=150分钟",
            "¥399-¥50=¥349",
            "1÷3≈0.3",
            "(2+3)×4=20",
            "型号 A4-2=5",
            "1÷4=25%",
            "8+8=16+0",
        )) assertNull(skip, WrittenMath.mismatch(skip, ""))
    }
}
