package ai.xianhuang.agent.core.record

import ai.xianhuang.agent.core.observation.PlaceKind
import ai.xianhuang.agent.core.verify.Grounding

/**
 * 回答里的「信源卡」:结果页没有合适的卡片(这一轮没出业务卡片,也没出内容卡,见 [ContentCards])时的兜底,
 * 用一张富文本小卡说清楚这次的信息是从哪个 App 看来的:App 图标、名字,再一行在那里看了什么(那一页的标题,或读到的第一行像样的字)。
 * 点开在副屏(晃儿的虚拟屏)上打开这个 App,小窗拉满给用户自己看、自己点(见 app 的 SidePeek)。
 *
 * 和内容卡同一道门:只在办完了(succeeded / unverified)、没有对外动作、没经过付款审批的运行里出;
 * 只认真读过界面的第三方 App(观察的出处是 App),闲晃自己、桌面、系统界面和设置不算(另由调用方给 [of] 的 skip 补上本机的桌面);
 * 只看过网页、只聊天的运行不出。按第一次读到的先后排,同一个包只一张,最多 [MAX] 张。
 */
data class SourceCard(
    /** 读过的 App 的包名。 */
    val pkg: String,
    /** 在这个 App 里最后看的那一页说的是什么(标题或第一行像样的字),截短;认不出(只有按钮名、数字)为 null。 */
    val seen: String?,
)

object SourceCards {
    const val MAX = 3
    private val DONE = setOf("succeeded", "unverified")
    private const val SEEN_MAX = 40
    /** 一行至少要有这么多个字母(含汉字),才算「像样的字」:挡住「返回」「搜索」「更多」这类按钮名和纯数字。 */
    private const val MIN_LINE_LETTERS = 4

    /** 不算信源的包:系统界面、设置、权限框、安装器;桌面按名字里的 launcher 认,闲晃自己按 ai.xianhuang 开头认。 */
    private val SYSTEM = setOf(
        "android", "com.android.systemui", "com.android.settings", "com.android.permissioncontroller",
        "com.google.android.permissioncontroller", "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.android.intentresolver", "com.android.documentsui",
    )

    /** 这个包是不是不算信源(系统、桌面、闲晃自己)。 */
    fun isSystem(pkg: String): Boolean =
        pkg in SYSTEM || pkg.startsWith("ai.xianhuang.") || pkg.contains("launcher", ignoreCase = true)

    /**
     * 这次运行的信源卡;不该出(没办完、有对外动作或付款、已经有内容卡、没读过第三方 App)时为空。
     * [skip] 是本机另外不算的包(桌面、闲晃自己的包名),由 App 层给。业务卡片在 App 层另看:有业务卡片的那一轮不画信源卡。
     */
    fun of(events: List<RunEvent>, skip: (String) -> Boolean = { false }): List<SourceCard> {
        val ended = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull() ?: return emptyList()
        if (ended.outcome !in DONE) return emptyList()
        if (events.any { it is RunEvent.Activity && it.outward }) return emptyList()
        if (events.any { it is RunEvent.Approval && it.payment }) return emptyList()
        if (ContentCards.of(events).isNotEmpty()) return emptyList()
        val byPkg = LinkedHashMap<String, MutableList<RunEvent.Observed>>()
        for (o in events.filterIsInstance<RunEvent.Observed>()) {
            val p = o.place?.takeIf { it.kind == PlaceKind.App } ?: continue
            val pkg = p.name.trim()
            if (pkg.isEmpty() || isSystem(pkg) || skip(pkg)) continue
            byPkg.getOrPut(pkg) { mutableListOf() } += o
        }
        val answer = ContentCards.norm(ended.answerOrReason)
        return byPkg.entries.take(MAX).map { (pkg, seen) -> SourceCard(pkg, seenOf(pkg, seen, answer)) }
    }

    /**
     * 在这个 App 里看了什么,按先后试:
     * 1. 回答里原样说到的、在这个 App 屏上读到过的一行(最后读到的先;如店名「九牛一锅·活牛火锅(武汉天地店)」),这正是从它那来的信息;
     * 2. 最后看的那一页的标题;3. 最后看的那一页里第一行像样的字(往前找到有为止;并排的几个按钮读成的一行不算,见 [buttonBar])。
     * 一行都挑不出为 null:卡照出,只是没有「看了」这一行。[answer] 是按 [ContentCards.norm] 处理过的回答。
     */
    internal fun seenOf(pkg: String, seen: List<RunEvent.Observed>, answer: String = ""): String? {
        val text = (if (answer.isEmpty()) null else seen.asReversed().firstNotNullOfOrNull { o ->
            lines(o.text, pkg).firstOrNull { line ->
                val key = ContentCards.norm(line)
                key.count(Char::isLetter) >= MIN_ANSWER_LETTERS && answer.contains(key)
            }
        }) ?: seen.asReversed().firstNotNullOfOrNull { o ->
            o.title?.trim()?.takeIf { it.isNotEmpty() && it != pkg } ?: lines(o.text, pkg).firstOrNull { !buttonBar(it) }
        } ?: return null
        return clip(text)
    }

    /** 屏上读到的、像样的那些行:去掉「当前 App」这类开头、小标题、控件编号(rootView、gridView_item_wrapper)、按钮名和纯数字。 */
    private fun lines(text: String, pkg: String): Sequence<String> = text.lineSequence().map(String::trim).filter { line ->
        line.isNotEmpty() && !line.startsWith(Grounding.APP_HEADER) && !line.startsWith("当前网页") && !line.contains(pkg) &&
            !line.endsWith(":") && !line.endsWith("：") && !viewId.matches(line) && line.count(Char::isLetter) >= MIN_LINE_LETTERS
    }

    /**
     * 一行是不是按钮条:用空格(或竖线)隔开的几段,每段都只是一个短词(不超过 [BUTTON_MAX] 个字,没有数字和标点)。
     * 屏上并排的几个按钮、页签读出来就是这样一行,如计算器的「计算 换算 更多」「返回 历史记录 删除」(0.7.3.5 真机回归,红米):
     * 单个按钮名字数不够、早就不算,几个连在一起字数够了,却仍然不是看到的内容。
     * 只认中日韩文字的短词:英文里全是短词的句子(How to get to the zoo)不算;带数字的(「晴 最高 3 度」)也不算。
     */
    internal fun buttonBar(line: String): Boolean {
        val parts = line.trim().split(blank).filter { it.isNotEmpty() }
        return parts.size >= 2 && parts.all { p -> p.length <= BUTTON_MAX && p.all { it.isLetter() && it.code >= CJK_FROM } }
    }

    /** 段与段之间:空白,或屏幕观察把一排格子(`gridRows`)连成一行时用的竖线(「清除 | 退格 | 百分号 | 除」,0.7.3.5 第二轮红米)。 */
    private val blank = Regex("""[\s|｜]+""")
    /** 按钮、页签的名字最多这么多个字(「历史记录」「全部订单」)。 */
    private const val BUTTON_MAX = 4
    /** 从这里往后是中日韩的部首、假名、汉字、谚文和全角字符。 */
    private const val CJK_FROM = 0x2E80

    /** 一整行只是控件编号、资源名(只有英文字母、数字和 _ . , 没有空格)。 */
    private val viewId = Regex("""[A-Za-z0-9_.,]+""")
    /** 回答里说到的一行至少要有这么多个字,短词(「停车场」「美食」)哪个回答里都可能有。 */
    private const val MIN_ANSWER_LETTERS = 6

    private fun clip(s: String): String {
        // 图片占位符(U+FFFC)不是字
        val one = s.replace('\uFFFC', ' ').replace(Regex("\\s+"), " ").trim()
        if (one.length <= SEEN_MAX) return one
        return one.take(SEEN_MAX).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it } + "…"
    }
}
