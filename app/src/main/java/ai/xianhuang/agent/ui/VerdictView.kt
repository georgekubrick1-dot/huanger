package ai.xianhuang.agent.ui

/**
 * 0732 修法 E1(U-1 对话页、U-2 后台通知、U-5 胶囊):交出回答后判的结局怎么显示。三种显示由同一个开关项决定([mode]):
 * - [VerdictMode.Unconfirmed](默认):判成非办成的(没办成、只办了一部分、办错、核不了、没判成)一律写「未确认,建议看一眼」,不写「没有完成」。
 *   离线评测:判没办成的里约 14–16% 其实办成了,引用了读屏文字的那部分也约 15%,读屏证据筛不出更可信的子集。
 * - [VerdictMode.Evidence]:判没办成 / 只办了一部分、且是看屏判定给的(有读屏证据)写「没有完成」,其余非办成的写「未确认」。
 * - [VerdictMode.Legacy]:线上紧急回退,和 0.7.2.12 一样(只在卡片上加「可能没办成」一行,顶栏、通知、胶囊照旧写已完成)。
 * 判定还没出来([JUDGING])时写「已结束,核对中」。
 */
enum class VerdictMode(val wire: String) {
    Unconfirmed("unconfirmed"), Evidence("evidence"), Legacy("legacy");

    companion object {
        fun ofWire(s: String?): VerdictMode? = entries.firstOrNull { it.wire == s }
    }
}

/** 一轮办完(交出了回答)的这一轮在界面上算哪种。 */
enum class Verdict { Checking, Done, Unconfirmed, NotDone, ExternalSource, UserStopped }

object VerdictView {
    /** 交出回答后、判定出来之前存在 [ai.xianhuang.agent.core.agent.Turn.result] 里的占位。 */
    const val JUDGING = "judging"

    /** JG-2 (D1): 外部来源(如网页)查到但未在点名 App 内查到的存储前缀: `external_source:<来源>|<点名App>`。 */
    const val EXTERNAL_SOURCE_PREFIX = "external_source:"

    /** JG-3: 用户中途插话叫停,不判不学,界面显示「已按你的要求停下」。 */
    const val USER_STOPPED = "user_stopped"

    /** 「核对中」最长挂这么久:判定的两个模型调用都有超时(30 秒 / 45 秒),过了还没回写(进程被杀等)就当没判成,写「未确认」。 */
    const val JUDGING_STALE_MS = 10 * 60_000L

    /** 当前显示方式;App 启动和每轮收尾时按开关刷新(见 FeatureFlags.verdictMode)。 */
    @Volatile var mode: VerdictMode = VerdictMode.Unconfirmed

    /** 拼装存进 [ai.xianhuang.agent.core.agent.Turn.result] 的外部来源标记。 */
    fun externalSourceWire(sourceLabel: String, requestedApp: String? = null): String {
        val src = sourceLabel.replace("|", "").trim().ifEmpty { "网页" }
        val app = requestedApp?.replace("|", "")?.trim().orEmpty()
        return if (app.isEmpty()) "$EXTERNAL_SOURCE_PREFIX$src" else "$EXTERNAL_SOURCE_PREFIX$src|$app"
    }

    /** 把外部来源标记格式化为用户可见文案(D1:给出答案并注明来源,不直接写「没办成」)。 */
    fun externalSourceLine(result: String?): String? {
        if (result == null || !result.startsWith(EXTERNAL_SOURCE_PREFIX)) return null
        val payload = result.removePrefix(EXTERNAL_SOURCE_PREFIX)
        val parts = payload.split("|", limit = 2)
        val src = parts.getOrNull(0)?.trim().orEmpty().ifEmpty { "网页" }
        val app = parts.getOrNull(1)?.trim().orEmpty()
        return if (app.isNotEmpty()) ai.xianhuang.agent.i18n.tr(ai.xianhuang.agent.R.string.chat_verdict_external_source_in, src, app)
        else ai.xianhuang.agent.i18n.tr(ai.xianhuang.agent.R.string.chat_verdict_external_source, src)
    }

    /**
     * 交出了回答的一轮,按存下的结局 [result]([ai.xianhuang.agent.core.agent.RunOutcome.wire] 或 [JUDGING])、是不是看屏判的 [seen] 定显示。
     * [result] 为 null 是没走判定的旧记录:不改显示(按办成)。[endedAt]/[now] 用来认出挂太久的「核对中」。[Legacy] 下返回 null(照旧)。
     */
    fun of(result: String?, seen: Boolean, endedAt: Long = 0L, now: Long = System.currentTimeMillis(), m: VerdictMode = mode): Verdict? = when {
        result == USER_STOPPED -> Verdict.UserStopped
        result?.startsWith(EXTERNAL_SOURCE_PREFIX) == true -> Verdict.ExternalSource
        m == VerdictMode.Legacy -> null
        result == null || result == "done" -> Verdict.Done
        result == JUDGING -> if (endedAt > 0 && now - endedAt > JUDGING_STALE_MS) Verdict.Unconfirmed else Verdict.Checking
        m == VerdictMode.Evidence && seen && (result == "not_possible" || result == "partial") -> Verdict.NotDone
        else -> Verdict.Unconfirmed
    }
}
