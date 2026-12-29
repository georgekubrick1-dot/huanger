package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.uistate.Hant

/**
 * 页面规则的客户端硬约束:不管规则(内置的还是服务端下发的)怎么写,要点的节点都得过这一关。
 *
 * - 只点「关掉」一类:关闭、×、以后再说、暂不…、跳过、取消、不允许、我知道了(见 [ALLOW])。
 * - 目标(连同它里面的文字)命中禁点名单就不点:领取、开通、付款、立即购买、确认、提交订单、同意、授权、开心收下、领红包……
 *   (见 [DENY]),以及 [IrreversibleDetector.matchName] 认得的付款、下单、发送、删除一类动作——两边对齐,禁点为准。
 * - 前面带「不、暂不、别、拒绝、残忍」的否定说法(「暂不开启」「不允许」「不同意」)不算命中禁词,但还得在 [ALLOW] 里才点。
 * - 没有文字的目标(只有图标的 ×):规则写了 unlabeledClose、资源名像关闭键,或者是小图标(长宽都不超过屏宽的 [ICON_MAX_FRACTION])且里面没有字,才点。
 *
 * 服务端下发的规则改不了这里;名单只能随 App 发版改动。
 */
object PageRuleGuard {
    /** 禁词:出现就不点(否定说法除外)。 */
    val DENY: List<String> = listOf(
        "领取", "领", "收下", "开通", "付款", "支付", "付", "购买", "买", "下单", "结算",
        "确认", "确定", "提交", "同意", "授权", "允许", "开启", "打开", "立即", "抢", "兑换",
        "升级", "更新", "下载", "安装", "订阅", "关注", "绑定", "登录", "注册", "加入", "参与", "签到",
        "红包", "抽奖", "助力", "分享", "邀请", "续费", "试用", "去看看", "查看", "使用",
        "ok", "yes", "allow", "agree", "accept", "confirm", "claim", "buy", "pay", "open", "install", "update", "upgrade", "subscribe",
    )

    /** 否定前缀:禁词紧跟在它们后面时是「不做这件事」。 */
    private val NEGATIONS = listOf("暂不", "不", "别", "拒绝", "残忍", "don't", "dont", "not")

    /** 允许点的说法:去空白、小写后完全相等。 */
    val ALLOW: Set<String> = setOf(
        "关闭", "关闭弹窗", "关闭按钮", "×", "✕", "✖", "x", "╳",
        "以后再说", "下次再说", "稍后再说", "以后", "稍后", "下次",
        "暂不", "暂不需要", "暂不开启", "暂不更新", "暂不升级", "暂不允许", "暂时不用", "暂不领取",
        "跳过", "取消", "不允许", "禁止", "不用了", "不需要", "不了", "我知道了", "知道了", "忽略", "残忍拒绝", "不感兴趣",
        "close", "skip", "cancel", "later", "notnow", "nothanks", "dismiss", "deny", "don'tallow", "gotit",
    )

    /** 允许的前缀说法:「跳过 3」「跳过广告」「暂不更新版本」一类,后面最多多几个字。 */
    private val ALLOW_PREFIXES = listOf("跳过", "暂不", "以后再说", "稍后再说", "下次再说", "关闭")
    private const val PREFIX_SLACK = 4

    /** 文字长于这个就是内容,不是按钮。 */
    const val MAX_LABEL = 12

    /** 资源名里像关闭键的单词。 */
    private val CLOSE_VID_WORDS = setOf("close", "cancel", "skip", "dismiss", "later", "ignore", "closebtn", "btnclose", "iv_close", "x")

    /** 没有文字的目标按图标算时,长宽都不超过屏宽的这么多。 */
    const val ICON_MAX_FRACTION = 0.16

    /** 往下读子节点文字最多读这么多个(数完不看了,当作有字拒绝)。 */
    private const val SUBTREE_BUDGET = 24

    sealed interface Verdict {
        val label: String
        data class Allow(override val label: String) : Verdict
        data class Deny(override val label: String, val reason: String) : Verdict
    }

    /** 拒点「领取、开通」类按钮时记进运行记录的状态名(与安全感 `SafetyMoments.CLAIM_REFUSED` 一致)。 */
    const val CLAIM_REFUSED_EVENT = "safety_claim_refused"

    private val CLAIM_WORDS = setOf(
        "deny:领取", "deny:领", "deny:收下", "deny:开通", "deny:红包", "deny:抽奖", "deny:兑换", "deny:续费", "deny:试用",
        "deny:claim", "deny:subscribe",
        "never:开通", "never:领取", "never:续费",
    )

    /** 一次拒点原因是不是因为命中了「领取 / 开通」类(给安全时刻记数用)。 */
    fun isClaimRefusal(reason: String, label: String = ""): Boolean {
        if (reason in CLAIM_WORDS) return true
        val n = norm(label)
        return n.isNotEmpty() && listOf("领取", "领券", "领红包", "开心收下", "开通", "续费", "免密").any { w ->
            val i = n.indexOf(w)
            i >= 0 && NEGATIONS.none { n.substring(0, i).endsWith(it) }
        }
    }

    private fun norm(s: String) = Hant.fold(s).filterNot(Char::isWhitespace).lowercase().replace('’', '\'').replace('‘', '\'')

    /** 这段文字是否命中禁点名单(禁词或不可逆动作);命中返回原因,否则 null。 */
    fun denied(label: String): String? {
        val n = norm(label)
        if (n.isEmpty()) return null
        if (n.length > MAX_LABEL) return "too long"
        IrreversibleDetector.matchName(label)?.let { return "irreversible:${it.name}" }
        for (w in DENY) {
            var i = n.indexOf(w)
            while (i >= 0) {
                val before = n.substring(0, i)
                if (NEGATIONS.none { before.endsWith(it) }) return "deny:$w"
                i = n.indexOf(w, i + 1)
            }
        }
        return null
    }

    /** 这段文字是不是允许点的关掉类说法(不看禁词)。 */
    fun closeWord(label: String): Boolean {
        val n = norm(label).trimEnd { !it.isLetterOrDigit() && it !in "×✕✖╳" }
        if (n.isEmpty()) return false
        if (n in ALLOW) return true
        if (n.matches(Regex("跳过\\d{0,2}s?秒?"))) return true
        return ALLOW_PREFIXES.any { p -> n.startsWith(p) && n.length <= p.length + PREFIX_SLACK }
    }

    /** 判一段文字:命中禁词拒绝;是关掉类说法放行;其余一律拒绝。 */
    fun check(label: String): Verdict {
        denied(label)?.let { return Verdict.Deny(label, it) }
        return if (closeWord(label)) Verdict.Allow(label) else Verdict.Deny(label, "not a close word")
    }

    /**
     * 判要点的节点:节点自己的文字(text,没有时 desc)和它里面所有文字都不能命中禁词;
     * 自己有字时要是关掉类说法;自己没字时看里面的字,都没有时按图标关闭键判。[screenWidth] 是屏宽(像素),不知道时传 0。
     */
    fun check(target: RuleNode, unlabeledClose: Boolean, screenWidth: Int): Verdict {
        val own = label(target)
        val inner = subtreeLabels(target) ?: return Verdict.Deny(own ?: "", "subtree too large")
        for (t in listOfNotNull(own) + inner) denied(t)?.let { return Verdict.Deny(t, it) }
        handlerDenied(target)?.let { return Verdict.Deny(it, "clickable ancestor") }
        if (own != null) return check(own)
        if (inner.isNotEmpty()) {
            // 容器自己没字:里面的字全是关掉类说法才点(「以后再说」包在可点的布局里)
            return if (inner.all(::closeWord)) Verdict.Allow(inner.first()) else Verdict.Deny(inner.first(), "not a close word")
        }
        val vid = target.vid
        val vidClose = vid != null && vidWords(vid).any { it in CLOSE_VID_WORDS }
        if (vidClose) return Verdict.Allow(vid!!.substringAfter(":id/"))
        if (unlabeledClose && smallIcon(target, screenWidth)) return Verdict.Allow("[icon]")
        return Verdict.Deny(vid?.substringAfter(":id/") ?: "", "unlabeled")
    }

    /** 节点自己的字:text,没有时 desc;都没有为 null。 */
    fun label(n: RuleNode): String? = n.text?.trim()?.takeIf { it.isNotEmpty() } ?: n.desc?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * 目标自己不可点时,真正接住这一下的是最近的可点祖先:它(连同里面的字)也不能命中禁词。
     * 返回命中的那段字;没有可点祖先、或祖先干净时为 null。往上最多看 [MAX_HANDLER_DEPTH] 层;子树太大按命中算。
     */
    fun handlerDenied(target: RuleNode): String? {
        if (target.clickable) return null
        var up = target.parent()
        var depth = 0
        while (up != null && depth++ < MAX_HANDLER_DEPTH) {
            if (up.clickable) {
                val texts = (subtreeLabels(up) ?: return "subtree too large") + listOfNotNull(label(up))
                return texts.firstOrNull { denied(it) != null }
            }
            up = up.parent()
        }
        return null
    }

    private const val MAX_HANDLER_DEPTH = 4

    private fun subtreeLabels(root: RuleNode): List<String>? {
        val out = mutableListOf<String>()
        val queue = ArrayDeque<RuleNode>()
        for (i in 0 until root.childCount()) root.child(i)?.let(queue::addLast)
        var seen = 0
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (++seen > SUBTREE_BUDGET) return null
            label(n)?.let(out::add)
            for (i in 0 until n.childCount()) n.child(i)?.let(queue::addLast)
        }
        return out
    }

    private fun vidWords(vid: String): List<String> {
        val name = vid.substringAfter(":id/").lowercase()
        return listOf(name) + name.split('_', '-', '.')
    }

    private fun smallIcon(n: RuleNode, screenWidth: Int): Boolean {
        val b = n.bounds ?: return false
        if (screenWidth <= 0) return false
        val w = b[2] - b[0]; val h = b[3] - b[1]
        val max = screenWidth * ICON_MAX_FRACTION
        return w in 1..max.toInt() && h in 1..max.toInt()
    }
}
