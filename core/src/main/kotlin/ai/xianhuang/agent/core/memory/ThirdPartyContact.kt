package ai.xianhuang.agent.core.memory

import ai.xianhuang.agent.core.privacy.Pii
import ai.xianhuang.agent.core.rules.EffectRules
import ai.xianhuang.agent.core.rules.Rules
import java.text.Normalizer

/**
 * 别人的联系方式不自动记(F-12,0.7.3.5 荣耀全量回归;产品 12-10 拍板「不记」):任务里出现的别人——联系人、收件人、家人、
 * 朋友、同事这些人——的手机号、座机、邮箱、住址、微信 / QQ 号,只有用户这次明说要记(「记住」「记一下」「帮我记着」,
 * 见 [RememberRequest.asked])时才进记忆。任务结束后的自动提取([MemoryExtractor])和任务里的 memory_save 都过这一关;
 * 用户自己的号码、邮箱、地址照常记。证件号不归这里:[SensitiveFilter] 本来就不让它进记忆。
 *
 * 纯函数,只看这一条的内容、检索词和含引文的那句原话,不看屏幕。认作「别人的联系方式」要内容里有联系方式,并且是别人的:
 * 1. 内容里这处联系方式所在的小句,或同一句里紧挨着的一段,提到了别人(关系、联系人 / 收件人、「林先生」这类称呼、他 / 她,
 *    见 [OTHERS]);所在小句说的是用户(「用户的手机号是…」)就不再往外看;检索词里提到别人也算;
 * 2. 有号码、邮箱,内容却根本没提用户(「张三的电话是…」);
 * 3. 内容写成了用户的,含引文的原话里这个号码却是别人的(「新建联系人:姓名…,电话 138…」被转述成「用户的电话是 138…」)。
 * 只有住址的只按第 1 条认:「用户常去的健身房在张江路 100 号」照常记。「收件人是我」「联系人填我自己」算用户自己。
 *
 * 局限:没有称呼、关系词的别人(「用户给小王打电话的号码是…」)认不出,靠提示词(roles/memory_extract.md)和结果卡片上用户过目。
 */
object ThirdPartyContact {
    /**
     * 这一条不存:记的是别人的联系方式,用户这次又没明说要记。规则键 [EffectRules.MEMORY_THIRD_PARTY] 默认 on,
     * 服务端下发 shadow / off 时照旧存(回退开关)。
     */
    fun blocked(content: String, keywords: List<String>, quote: String, said: UserUtterances): Boolean {
        val context = said.containing(quote).ifEmpty { listOf(quote) }
        return Rules.fires(EffectRules.MEMORY_THIRD_PARTY, isOthers(content, keywords, context) && !asked(quote, context))
    }

    /** 用户明说要记:引文本身或含引文的那句原话里说了「记住」「记一下」「帮我记着」一类话。 */
    internal fun asked(quote: String, context: List<String>): Boolean =
        RememberRequest.asked(quote) || context.any(RememberRequest::asked)

    /** 这一条记的是别人的联系方式(见类注释);[context] 是含引文的那几句原话。 */
    internal fun isOthers(content: String, keywords: List<String>, context: List<String>): Boolean {
        val c = norm(content)
        val found = contacts(c)
        if (found.isEmpty()) return false
        if (found.any { othersAt(c, it.range) } || keywords.any { mentionsOthers(norm(it)) }) return true
        val values = found.mapNotNull { it.value }.toSet()
        if (values.isEmpty()) return false
        if (!USER.containsMatchIn(c)) return true
        return context.map(::norm).any { t -> contacts(t).any { it.value != null && it.value in values && othersAt(t, it.range) } }
    }

    /** 一处联系方式:[value] 是统一写法后的号码、邮箱、微信 / QQ 号(住址为 null,不拿来和原话比对)。 */
    private class Contact(val value: String?, val range: IntRange)

    private fun contacts(t: String): List<Contact> =
        Pii.find(t, NUMBERS).map { h ->
            val v = h.value(t)
            Contact(if (h.category == Pii.Category.EMAIL) v.lowercase() else v.filter(Char::isDigit).takeLast(11), h.range)
        } + LANDLINE.findAll(t).map { Contact(it.value.filter(Char::isDigit), it.range) } +
            HANDLE.findAll(t).map { Contact(it.groupValues[1].lowercase(), it.groups[1]!!.range) } +
            ADDRESS.findAll(t).map { Contact(null, it.range) }

    /** [t] 里 [r] 这处是别人的:所在小句提到了别人;小句里没提别人也没提用户时,再看同一句里前后紧挨的一段。 */
    private fun othersAt(t: String, r: IntRange): Boolean {
        val clause = around(t, r, CLAUSE_END, t.length)
        if (mentionsOthers(clause)) return true
        if (USER.containsMatchIn(clause)) return false
        return mentionsOthers(around(t, r, SENTENCE_END, WINDOW))
    }

    private fun around(t: String, r: IntRange, stops: String, max: Int): String {
        var from = r.first
        while (from > 0 && r.first - from < max && t[from - 1] !in stops) from--
        var to = r.last + 1
        while (to < t.length && to - r.last - 1 < max && t[to] !in stops) to++
        return t.substring(from, to)
    }

    private fun mentionsOthers(text: String): Boolean = OTHERS.containsMatchIn(SELF.replace(text, " "))

    // 全角标点、数字先换成半角(「，」→「,」),号码和停顿符才认得出
    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC)

    private val NUMBERS = setOf(Pii.Category.PHONE_CN, Pii.Category.EMAIL)
    private const val CLAUSE_END = ",、:;。!?\n"
    private const val SENTENCE_END = ";。!?\n"
    /** 同一句里往前后看几个字:「联系人:姓名「晃测试甲」,电话 138…」里「联系人」离号码 16 个字。 */
    private const val WINDOW = 20

    /** 座机:带区号(0 开头 3-4 位,可加括号)的 7-8 位号码。 */
    private val LANDLINE = Regex("(?<![0-9])(?:\\(0\\d{2,3}\\)\\s*|0\\d{2,3}[- ]?)\\d{7,8}(?![0-9])")
    /** 微信号(字母开头)、QQ 号(5-12 位数字),前面要写着微信 / QQ。 */
    private val HANDLE = Regex("(?<![A-Za-z])(?:微信号?|vx|wx|QQ号?|扣扣号?)\\s*(?:是|为|:)?\\s*([A-Za-z][A-Za-z0-9_-]{4,19}|[1-9][0-9]{4,11})(?![A-Za-z0-9_-])", RegexOption.IGNORE_CASE)
    /** 具体住址:路名加门牌、楼栋单元室、小区公寓,或写明了住址、收货地址。只写到城市、区县的不算。 */
    private val ADDRESS = Regex("\\p{IsHan}(?:路|街|大道|巷|弄|胡同)\\s*\\d+\\s*号|\\d+\\s*(?:号楼|号院|栋|幢|单元|室)|\\p{IsHan}{2}(?:小区|公寓|大厦|新村)|住址|收货地址|收件地址|邮寄地址")
    /** 说的是用户本人(内容是第三人称「用户…」,原话是「我…」)。 */
    private val USER = Regex("用户|我|本人|自己")

    /** 「收件人是我」「联系人填我自己」:说的是用户本人,先去掉再找别人。 */
    private val SELF = Regex("(?:收件人|收货人|联系人)\\s*(?:是|填|写|为|就是|填写|:)?\\s*(?:我自己|我本人|我|本人|用户本人|用户自己|用户)(?!的)")

    /** 常见姓氏:只用来认「王老师」「李经理」「张总」这类称呼(「产品经理」「数学老师」的头一个字不是姓)。 */
    private const val SURNAMES = "王李张刘陈杨黄赵吴周徐孙马朱胡郭何高林罗郑梁谢宋唐许韩冯邓曹彭曾肖田董袁潘蒋蔡余杜叶程苏魏吕丁任沈姚卢姜崔钟谭陆汪范金石廖贾夏韦傅方白邹孟熊秦邱江尹薛闫段雷侯龙史陶黎贺顾毛郝龚邵万钱严覃武戴莫孔汤"

    /** 提到了别人:联系人 / 收件人、亲属、朋友同事这类关系、「先生」「女士」这类称呼、他 / 她(「其他」「吉他」不算)。 */
    private val OTHERS = Regex(
        "联系人|收件人|收货人|通讯录|朋友|同事|同学|客户(?!端)|老板|领导|上司|下属|房东|租客|邻居|熟人|对象|" +
            "男朋友|女朋友|男友|女友|老公|老婆|丈夫|妻子|爱人|媳妇|太太|先生|女士|小姐|师傅|保姆|快递员|家人|家里人|亲戚|" +
            "爸|妈|父亲|母亲|儿子|女儿|孩子|哥哥|姐姐|弟弟|妹妹|爷爷|奶奶|外公|外婆|姥姥|姥爷|公公|婆婆|岳父|岳母|" +
            "叔叔|阿姨|舅舅|舅妈|姑姑|姑父|姨妈|姨父|伯伯|伯父|伯母|婶婶|表[哥姐弟妹]|堂[哥姐弟妹]|侄子|侄女|外甥|孙子|孙女|" +
            "(?<![其吉])[他她]|[$SURNAMES](?:老师|经理|总(?![价额数计共部结体是])|医生|大夫|律师|主任|姐|哥)",
    )
}
