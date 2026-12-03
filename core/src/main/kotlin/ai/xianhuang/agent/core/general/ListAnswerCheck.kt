package ai.xianhuang.agent.core.general

/**
 * 列表类只读回答交出前的确定性核对(0727 gap7,不调模型,各退回一次):
 * - [missedHigher]「评分高、挑三家」(s4-mt-1):这次读到的列表卡片里有比回答所选最低分更高的店,回答却没提它
 *   (13R r21a3 漏了屏上 4.9 分的沙县小吃)。美团外卖没有评分排序,只能按读到的分数挑,所以只看分数、不看排序。
 * - [priceClaimedMissing]「多少钱」(s4-dy-2):回答说某家「列表没价格 / 看不到价格」,其实价格常在卡片下半截、屏外。
 * - [missedTrains]「有哪几班」(s4-ctrip-2):这次读到的车次列表里,比回答里最晚一班还早发车、又在所问时段内的车次,回答漏了
 *   (S23 g7.2 r40a2:第 3 屏读到 07:38 起的 4 班,回答从 08:27 起)。
 * - [outsideWindow]「上午有哪几班」:回答多列了所问时段以外的车次(0729 r2c ctrip-2:上午列进 12:18、12:26)。
 */
object ListAnswerCheck {
    private val WANTS_RATING = Regex("评分(最)?高|分(最)?高|高分|口碑(最)?好")
    private val WANTS_PRICE = Regex("多少钱|价格|价钱|几块")
    /** 从列表里挑几家的题(「挑三个」「哪几家」「前三」);单个商品问价不查。 */
    private val PICKS_MANY = Regex("挑[一二两三四五六七八九十\\d几]|哪几|前[二两三四五\\d]|[两三四五\\d]家|几家|有什么.{0,8}团购")
    private val SCORE = Regex("(\\d\\.\\d)\\s*分")
    private val NO_PRICE = Regex("(没|没有|未|看不到|读不到|不显示|未显示|没显示|没标)[^。\\n，,]{0,4}(价格|价钱|标价|价)")
    private val NAME_CUT = Regex("[\\s|｜]")

    data class Card(val name: String, val score: Double)

    /** 读屏文字里的「店名 … 4.8 分」卡片行(一行一家,店名是行首到第一个空白)。 */
    fun cards(reads: List<String>): List<Card> = reads.asSequence()
        .flatMap { it.lineSequence() }
        .mapNotNull { line ->
            val s = SCORE.find(line) ?: return@mapNotNull null
            val name = line.trim().split(NAME_CUT).firstOrNull()?.trim().orEmpty()
            if (name.length < 2 || name.length > 30 || SCORE.containsMatchIn(name)) null
            else s.groupValues[1].toDoubleOrNull()?.let { Card(name, it) }
        }
        .distinctBy { it.name }
        .toList()

    /** 回答漏掉的更高分卡片(按分数从高到低);不是挑评分的题、回答里没分数、没漏为空。 */
    fun missedHigher(task: String, answer: String, reads: List<String>): List<Card> {
        if (!WANTS_RATING.containsMatchIn(task)) return emptyList()
        val picked = SCORE.findAll(answer).mapNotNull { it.groupValues[1].toDoubleOrNull() }.toList()
        if (picked.isEmpty()) return emptyList()
        val floor = picked.min()
        return cards(reads).filter { c -> c.score > floor && !mentions(answer, c.name) }.sortedByDescending { it.score }
    }

    /** 问价的题,回答却说某家没价格 / 看不到价格:返回那句话;否则 null。 */
    fun priceClaimedMissing(task: String, answer: String): String? {
        if (!WANTS_PRICE.containsMatchIn(task) || !PICKS_MANY.containsMatchIn(task)) return null
        return NO_PRICE.find(answer)?.let { m ->
            val from = answer.lastIndexOfAny(charArrayOf('。', '\n'), m.range.first).let { if (it < 0) 0 else it + 1 }
            answer.substring(from, minOf(answer.length, m.range.last + 1)).trim().take(80)
        }
    }

    private val WANTS_TRAINS = Regex("高铁|动车|火车|车次")
    private val LISTS_TRAINS = Regex("哪几班|几班|哪些班|班次|有哪些|最早|都有")
    private val CLOCK = Regex("^([01]?\\d|2[0-3])[:：]([0-5]\\d)$")
    private val DURATION = Regex("^\\d+时\\d+分$")
    private val TRAIN = Regex("^[GDC]\\d{1,5}$")
    private const val CARD = "trainlistitem_rootview"

    /** [price]:卡片上车次号后面第一个三四位整数(列表的「¥371 起」,通常就是二等座);读不到为 null。 */
    data class Train(val code: String, val depart: String, val price: String? = null)
    private val PRICE = Regex("^\\d{3,4}$")

    /**
     * 读屏文字里的车次行:发车时刻那一行紧跟着历时(「5时24分」),其后第一个车次号(G/D/C)属于它。
     * 到达时刻后面不跟历时,不会被当成发车。
     */
    fun trains(reads: List<String>): List<Train> {
        val out = LinkedHashSet<Train>()
        for (r in reads) {
            val lines = r.lines().map { it.trim() }.filter { it.isNotEmpty() }
            var pending: String? = null
            for ((i, l) in lines.withIndex()) {
                val c = CLOCK.find(l)
                if (c != null && lines.drop(i + 1).take(2).any { DURATION.matches(it) }) {
                    pending = "%02d:%s".format(c.groupValues[1].toInt(), c.groupValues[2]); continue
                }
                if (pending != null && TRAIN.matches(l)) {
                    // S23 g7.4 r40a1:提醒只带车次,首屏读屏已被挤出上下文,模型补不出价钱 —— 价钱一起带上
                    val price = lines.drop(i + 1).takeWhile { it != CARD && !TRAIN.matches(it) }.firstOrNull { PRICE.matches(it) }
                    out += Train(l, pending, price); pending = null
                }
            }
        }
        return out.toList()
    }

    /** 回答漏掉的车次(按发车时刻):只看比回答里最晚一班更早、且在所问时段(上午 / 下午 / 晚上)内的。 */
    fun missedTrains(task: String, answer: String, reads: List<String>): List<Train> {
        if (!WANTS_TRAINS.containsMatchIn(task) || !LISTS_TRAINS.containsMatchIn(task)) return emptyList()
        val all = trains(reads)
        val named = all.filter { it.code in answer }
        if (named.isEmpty()) return emptyList()
        val last = named.maxOf { it.depart }
        val (from, to) = window(task)
        return all.filter { it.code !in answer && it.depart < last && it.depart >= from && it.depart < to }
            .distinctBy { it.code }.sortedBy { it.depart }
    }

    /**
     * 所问时段(上午 = 发车 < 12:00,下午 12:00–18:00,晚上 18:00 起);没问时段为全天。
     * 只按发车时刻算,到达时刻不管(0729 r2c ctrip-2 / 0728 r1:「上午」的回答里列了 12:18 D3008、12:26 G3244)。
     */
    internal fun window(task: String): Pair<String, String> = when {
        "上午" in task || "早上" in task -> "00:00" to "12:00"
        "下午" in task -> "12:00" to "18:00"
        "晚上" in task -> "18:00" to "24:00"
        else -> "00:00" to "24:00"
    }

    /** 回答里列了、但发车时刻不在所问时段里的车次(按读屏里的发车时刻判);没问时段、都在时段里为空。 */
    fun outsideWindow(task: String, answer: String, reads: List<String>): List<Train> {
        if (!WANTS_TRAINS.containsMatchIn(task) || !LISTS_TRAINS.containsMatchIn(task)) return emptyList()
        val (from, to) = window(task)
        if (from == "00:00" && to == "24:00") return emptyList()
        val all = trains(reads)
        // 同一车次号有一班在时段里(同车不同到站)就不算多列
        val inside = all.filter { it.depart >= from && it.depart < to }.map { it.code }.toSet()
        return all.filter { (it.depart < from || it.depart >= to) && it.code !in inside && namesTrain(answer, it.code) }
            .distinctBy { it.code }.sortedBy { it.depart }
    }

    /** 回答里提到这个车次号(前后不连着字母数字:G12 不算 G1234 里的)。 */
    private fun namesTrain(answer: String, code: String): Boolean {
        var i = answer.indexOf(code)
        while (i >= 0) {
            val before = answer.getOrNull(i - 1)
            val after = answer.getOrNull(i + code.length)
            if ((before == null || !before.isLetterOrDigit() || before.code > 127) && (after == null || !after.isDigit())) return true
            i = answer.indexOf(code, i + 1)
        }
        return false
    }

    /** 店名在回答里(长名截断、括号分店名不同,取前 4 个字也算)。 */
    private fun mentions(answer: String, name: String): Boolean {
        val core = name.substringBefore('（').substringBefore('(').trim()
        return name in answer || (core.length >= 2 && core.take(4) in answer)
    }
}
