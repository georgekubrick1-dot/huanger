package ai.xianhuang.agent.core.agent

/**
 * 给用户看的话里不说「预算」:任务的步数上限、点数(Token)上限,模型常照着英文提示翻成「本轮预算已经用完」,
 * 用户读成钱。提示词里已不再出现 budget,这里在显示前兜底(追问、请你处理卡片、做不成的说明、最终回复、随调用写给用户的话)。
 *
 * 只换明确指这次任务上限的说法:前面带「本轮」「这轮」「本次任务」「这次任务」「本任务」「任务」「步数」「点数」「Token」,
 * 或本次运行确实碰到了上限([limitHit])时紧跟「用完、用光、快用完、见底」这类说法的「预算」。
 * 用户自己的预算(「预算 500 元」「人均预算」「预算上限 300」「你的预算已经用完了」这类带钱、带「你的」「人均」的)不动。
 */
internal object LimitWording {
    enum class Kind(val noun: String) { Steps("步数"), Points("点数") }

    private fun reached(k: Kind) = "这次任务用的${k.noun}已经到计划的上限了"
    private fun near(k: Kind) = "这次任务用的${k.noun}快到计划的上限了"
    private fun plain(k: Kind) = "这次任务计划的${k.noun}"

    /** 指这次任务的前缀;「本轮」一类只会是任务的这一轮,「任务」一类也可能是用户在说买东西的钱。 */
    private const val ROUND = "本轮|这轮|这一轮"
    private const val TASK = "本次任务|这次任务|本任务|这个任务|任务"
    private const val UNIT = "步数|点数|[Tt]oken|TOKEN"
    private const val NEAR = "(?:快(?:要)?(?:用完|用光|用尽|耗尽|到上限|见底)|就要用完|即将用完|所剩不多|剩得不多|不多|不太够|快不够)了?"
    private const val DONE = "(?:(?:已经|已)?(?:全部|都)?(?:用完|用光|用尽|耗尽|到上限|到头|见底|超了|超出)|(?:已经|已)?不够)了?"
    private val NEAR_RE = Regex(NEAR)

    /** 前面紧挨着这些的「预算」是用户自己的钱,不动。 */
    private val MONEY_BEFORE = Regex("(?:人均|你的|您的|总|单人|每人|整体|家庭|旅行|装修|购物|月|年|周|日|的|[0-9０-９元块]\\s*)$")
    /** 后面紧跟数字、金额、上下限说法的「预算」是用户自己的钱,不动。 */
    private val MONEY_AFTER = Regex("^\\s*[:：是为在约大概]*\\s*(?:[0-9０-９一二三四五六七八九十百千万两几]|¥|￥|元|块|以内|以下|范围|区间|上限\\s*[0-9])")

    /** 组:1 本轮类前缀,2 任务类前缀,3 单位,4 用完/快用完。 */
    private val PREFIXED = Regex("(?:($ROUND)|($TASK))?(?:的)?(?:($UNIT)\\s*)?预算(?:\\s*($NEAR|$DONE))?")
    private val BARE = Regex("预算\\s*($NEAR|$DONE)")

    /**
     * 把 [text] 里指任务上限的「预算」换成步数或点数的说法。[kind] 是这次运行碰到的上限(没碰到时按步数);
     * [limitHit] 为 true 时没有前缀的「预算用完了」也换(前面不是人均、你的这类)。
     */
    fun fix(text: String, kind: Kind = Kind.Steps, limitHit: Boolean = false): String {
        if ("预算" !in text) return text
        var out = PREFIXED.replace(text) { m ->
            val (round, task, unit, verb) = m.destructured
            // 没有前缀也没有单位的交给下面按 [limitHit] 判断
            if (round.isEmpty() && task.isEmpty() && unit.isEmpty()) return@replace m.value
            val after = text.substring(m.range.last + 1)
            if (verb.isEmpty()) {
                if (MONEY_AFTER.containsMatchIn(after)) return@replace m.value
                // 「这次任务预算有限」可能说的是钱:没说用完时只换「本轮」、步数点数这类
                if (round.isEmpty() && unit.isEmpty()) return@replace m.value
            }
            val k = unitKind(unit) ?: kind
            when {
                verb.isEmpty() -> plain(k)
                NEAR_RE.matches(verb) -> near(k)
                else -> reached(k)
            }
        }
        if (limitHit) {
            val src = out
            out = BARE.replace(src) { m ->
                val before = src.substring(0, m.range.first)
                if (MONEY_BEFORE.containsMatchIn(before) || !standsAlone(before)) return@replace m.value
                if (NEAR_RE.matches(m.groupValues[1])) near(kind) else reached(kind)
            }
        }
        return out
    }

    /** 没有前缀的「预算」前面是句首、标点、空白或「就、也、但、现在」这类虚词才算单独说的(「手机预算不够了」是用户的钱)。 */
    private fun standsAlone(before: String): Boolean {
        val c = before.lastOrNull() ?: return true
        if (!Character.isLetterOrDigit(c)) return true
        return STANDALONE_TAIL.containsMatchIn(before)
    }
    private val STANDALONE_TAIL = Regex("(?:就|也|但|可|而|又|现在|目前|已经|眼下|不过|所以|因为)$")

    private fun unitKind(unit: String): Kind? = when {
        unit.isEmpty() -> null
        unit == "步数" -> Kind.Steps
        else -> Kind.Points
    }
}
