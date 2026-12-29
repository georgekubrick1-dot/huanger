package ai.xianhuang.agent.core.verify

import java.math.BigDecimal
import java.math.MathContext

/**
 * 回答里写明的算式(「678+912 = 11,912」)自己算不对、屏上也没读到过这条算式:要报的数和屏上的数对不上(0.7.3.5 红米 R9)。
 *
 * R9:用户接管时把计算器里的「678+」清掉留下「11」,晃儿交回后接着按「912」,屏上是「11912」,回答写成「678+912 = 11,912」。
 * 字面核对([Grounding])只看回答里的数在读到的材料里有没有:「11,912」屏上确实有,拦不住;产品路径也不跑字面核对。
 * 这里只做确定的一件事,不问模型:
 * - 回答里的算式是几个不带单位的数用 + - × ÷ 连起来、等号后面一个数;
 * - 按先乘除后加减算、或按从左到右算(简易计算器),有一种对得上就不管;
 * - 都对不上,而读到的屏上原样有「算式=结果」(App 自己这么显示,比如百分号、特殊的运算次序),也不管,照屏上的报不算错;
 * - 否则算对不上([Mismatch])。
 * 带单位、货币、百分号的,约等于(≈、约)的,有括号的一律不判。
 */
object WrittenMath {
    /** [claim] 回答里那条算式的原文;[left] 等号左边;[expected] 按算术算出来的结果。 */
    data class Mismatch(val claim: String, val left: String, val expected: String)

    private const val NUM = "\\d+(?:,\\d{3})*(?:\\.\\d+)?"
    private const val OP = "[+\\-−×*÷/]"
    /**
     * 前面不能紧挨着数、小数点、括号、运算符、字母(那是更长的式子、日期、型号的一部分),也不能是隔着空格的运算符——
     * 「2 + 20 + 4 = 26」只能从 2 算起,从 20 截开就成了 24(0.7.3.20,honor-xhs-19-s3r30a2)。行首的「- 」是列表符号,不算运算符。
     * 冒号只有跟在数后面才是时间(12:30);「相加得到:2 + 20 …」的冒号后面就是算式的开头。
     */
    private val CLAIM = Regex("(?<![\\d.,/()（）^√%$¥€£A-Za-z+\\-−×*÷])(?<!\\d[:：])(?<!\\S\\s{0,2}$OP\\s{1,2})($NUM(?:\\s*$OP\\s*$NUM)+)\\s*[=＝]\\s*([-−]?$NUM)(?![\\d,]*[.:：]?\\d|\\s*[%％+\\-−×*÷/^(（])")
    private val EMPHASIS = Regex("\\*\\*|__|`")
    private val TOKEN = Regex("$NUM|$OP")
    private val MC = MathContext.DECIMAL64

    /** [answer] 里第一条对不上的算式;[screenText] 是本任务读到的屏上文字(各次读屏拼在一起)。没有为 null。 */
    fun mismatch(answer: String, screenText: String): Mismatch? {
        val screen by lazy { normalize(screenText) }
        for (line in answer.lines()) {
            for (m in CLAIM.findAll(EMPHASIS.replace(line, ""))) {
                val left = m.groupValues[1]
                val shown = m.groupValues[2]
                val c = shown.replace(",", "").replace("−", "-").toBigDecimalOrNull() ?: continue
                val tokens = TOKEN.findAll(left).map { it.value }.toList()
                val byPrecedence = evaluate(tokens, precedence = true) ?: continue
                val leftToRight = evaluate(tokens, precedence = false) ?: continue
                if (agrees(c, byPrecedence) || agrees(c, leftToRight)) continue
                val literal = normalize("$left=$shown")
                // 屏上原样有这条算式和这个结果:照屏上的报(后面不能还连着数,「=119」不算「=11」)
                val at = screen.indexOf(literal)
                if (at >= 0 && screen.getOrNull(at + literal.length)?.let { it.isDigit() || it == '.' } != true) continue
                return Mismatch(m.value.trim(), left.trim(), byPrecedence.stripTrailingZeros().toPlainString())
            }
        }
        return null
    }

    /** 写出的 [c] 和算出的 [r] 对得上:差不到 [c] 最后一位的一个单位(整数就是相等;除不尽的按写出的位数取整、截断都算对)。 */
    private fun agrees(c: BigDecimal, r: BigDecimal): Boolean {
        val unit = BigDecimal.ONE.scaleByPowerOfTen(-maxOf(c.scale(), 0))
        return (c - r).abs() < unit
    }

    /** 算 [tokens](数、运算符交替);除以 0 为 null。 */
    private fun evaluate(tokens: List<String>, precedence: Boolean): BigDecimal? {
        val nums = ArrayDeque<BigDecimal>()
        val ops = ArrayDeque<Char>()
        fun apply(op: Char, a: BigDecimal, b: BigDecimal): BigDecimal? = when (op) {
            '+' -> a + b
            '-' -> a - b
            '×' -> a * b
            else -> if (b.signum() == 0) null else a.divide(b, MC)
        }
        for (t in tokens) {
            val n = t.replace(",", "").toBigDecimalOrNull()
            if (n == null) { ops.addLast(op(t[0])); continue }
            val pending = ops.lastOrNull()
            if (nums.isNotEmpty() && pending != null && (!precedence || pending == '×' || pending == '÷')) {
                ops.removeLast()
                nums.addLast(apply(pending, nums.removeLast(), n) ?: return null)
            } else nums.addLast(n)
        }
        var acc = nums.removeFirstOrNull() ?: return null
        while (ops.isNotEmpty()) acc = apply(ops.removeFirst(), acc, nums.removeFirstOrNull() ?: return null) ?: return null
        return acc
    }

    private fun op(c: Char): Char = when (c) { '−' -> '-'; '*' -> '×'; '/' -> '÷'; else -> c }

    /** 比字面用:去掉空白、千分位逗号、强调记号,运算符和等号换成同一种写法。 */
    private fun normalize(s: String): String = buildString {
        for (ch in EMPHASIS.replace(s, "")) when {
            ch.isWhitespace() || ch == ',' -> Unit
            ch == '−' -> append('-')
            ch == '*' -> append('×')
            ch == '/' -> append('÷')
            ch == '＝' -> append('=')
            else -> append(ch)
        }
    }
}
