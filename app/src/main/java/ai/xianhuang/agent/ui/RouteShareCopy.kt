package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.account.PublishGate
import ai.xianhuang.agent.account.ShareResult
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.routebook.ShareEvent
import java.util.Locale

/** 路书界面上的说法:提交结果、状态、开路人勋章等级。 */
object RouteShareCopy {
    /**
     * 上传完那一句。[ShareEvent.Shared.status] 为 null(没生成、或服务器只存档)说「已记录」,带上服务器说的差什么;
     * 待分享说已存进「我的路书」;已分享按服务器判的 match 说:new_book 你是开路人、new_path 给已有路书补了一条新路径
     * (比例由服务器按贡献度判)、same_path 和已有路线相同。金额、比例都以服务器为准;服务器的 reason 原样附在下一行。
     * 0.7.2 起不再有返点和贡献值(决定 8,契约 I-5:rebate、percent 恒为 0):办成的写「计开路人积分」,
     * 卡住的(role=fixer)写「计修路人积分」,一律不提点数。
     */
    fun done(e: ShareEvent.Shared): String {
        // 录制的路书出卡但不计分(契约 §11):不提积分
        if (e.recorded) return tr(R.string.rb_done_recorded)
        val main = when (e.status) {
            null -> listOfNotNull(tr(R.string.rb_done_logged), e.gate?.let(::reasons)).joinToString(" · ")
            ShareResult.STATUS_PENDING -> tr(R.string.rb_done_pending)
            else -> when {
                e.role == ROLE_FIXER -> tr(R.string.rbc_done_fixer)
                e.match == ShareResult.MATCH_NEW_PATH -> tr(R.string.rb_done_new_path_growth)
                e.match == ShareResult.MATCH_SAME_PATH -> tr(R.string.rb_done_same_path)
                e.match == ShareResult.MATCH_NEW_BOOK || e.role == ShareResult.ROLE_PIONEER -> tr(R.string.rb_done_new_book_growth)
                else -> tr(R.string.rb_done_plain)
            }
        }
        val head = if (e.auto && e.status == ShareResult.STATUS_SHARED) tr(R.string.rb_done_auto_prefix) + " · " + main else main
        return e.reason?.takeIf { it.isNotBlank() }?.let { "$head\n${it.trim()}" } ?: head
    }

    /** 0.7.2 契约 I-5:没办成的分享 role=fixer(修路人)。 */
    const val ROLE_FIXER = "fixer"

    /** 我在这一条里的身份:开路人(办成)/ 修路人(卡住);老数据的 contributor 也是办成的,按开路人;不认识或没给为 null。 */
    fun role(role: String?): String? = when (role) {
        ShareResult.ROLE_PIONEER, ShareResult.ROLE_CONTRIBUTOR -> tr(R.string.rb_role_pioneer)
        ROLE_FIXER -> tr(R.string.rbc_role_fixer)
        else -> null
    }

    /** 结果卡片「已分享」那一行带的身份:办成的分享都计开路人(0.7.2 不再有「贡献人」)。 */
    fun roleOfMatch(match: String?): String? = when (match) {
        ShareResult.MATCH_NEW_BOOK, ShareResult.MATCH_NEW_PATH, ShareResult.MATCH_SAME_PATH -> tr(R.string.rb_role_pioneer)
        else -> null
    }

    /** 我的路书里一条的状态:待分享 / 已分享(路书 v3 只给这两种);不认识的原样显示。 */
    fun status(s: String): String = when (s) {
        ShareResult.STATUS_PENDING -> tr(R.string.rb_status_pending)
        ShareResult.STATUS_SHARED -> tr(R.string.rb_status_shared)
        else -> s
    }

    /** 差的那几条,用「、」连起来;都不差(或码都不认识)为 null。 */
    fun reasons(g: PublishGate): String? = listOfNotNull(
        tr(R.string.rb_reason_goal).takeIf { g.goalMissing },
        tr(R.string.rb_reason_steps, g.steps, g.minSteps).takeIf { g.stepsMissing },
    ).joinToString(tr(R.string.rb_reason_sep)).ifEmpty { null }

    /** 勋章名:服务器给了就用,没给写「开路人」。 */
    fun levelName(l: PioneerLevel): String = l.name?.takeIf { it.isNotBlank() } ?: tr(R.string.rb_level_default_name)

    /** 「开路人 L3」;没给等级只写名字。 */
    fun levelTitle(l: PioneerLevel): String = l.level?.let { tr(R.string.rb_level_title, levelName(l), it) } ?: levelName(l)

    /** 积分那一行:有下一级写「x / y 分」,只有积分写「x 分」,都没有为 null。 */
    fun levelProgress(l: PioneerLevel): String? {
        val p = l.points ?: return null
        val n = l.nextPoints
        return if (n != null && n > p) tr(R.string.rb_level_points_next, PointsCopy.number(p), PointsCopy.number(n)) else tr(R.string.rb_level_points, PointsCopy.number(p))
    }

    /** 进度 0..1:有积分和下一级门槛才有。 */
    fun levelFraction(l: PioneerLevel): Float? {
        val p = l.points ?: return null
        val n = l.nextPoints?.takeIf { it > 0 } ?: return null
        return (p / n).coerceIn(0.0, 1.0).toFloat()
    }

    /** 成功率 0..1 或 0..100 都认,取整成 0..100。 */
    fun percentValue(rate: Double): Int = Math.round((if (rate <= 1.0) rate * 100 else rate).coerceIn(0.0, 100.0)).toInt()

    /** 日期(毫秒)写成 2026-11-08。 */
    fun date(ms: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(java.util.Date(ms))

    /** 成功率 0..1 或 0..100 都认,写成「92%」。 */
    fun percent(rate: Double): String {
        val p = if (rate <= 1.0) rate * 100 else rate
        return String.format(Locale.ROOT, "%d%%", Math.round(p.coerceIn(0.0, 100.0)))
    }
}

/**
 * 路书界面上 App 的名字:服务端给了 appName 就用;没给就用本机查到的应用名([lookup],PackageManager);
 * 查不到([lookup] 原样返回包名或空)才显示包名。都没有为 null。
 */
object AppNames {
    private val PACKAGE = Regex("[a-zA-Z][\\w]*(\\.[a-zA-Z_][\\w]*)+")

    /** 文字里出现的包名换成 App 名(预览里的「打开 App com.x.y」)。 */
    fun replacePackages(text: String, lookup: (String) -> String): String =
        Regex("[a-zA-Z][\\w]*(\\.[a-zA-Z_][\\w]*){2,}").replace(text) { m -> of(null, m.value, lookup) ?: m.value }

    fun of(appName: String?, packageName: String?, lookup: (String) -> String): String? {
        val pkg = packageName?.trim()?.takeIf(String::isNotEmpty) ?: appName?.trim()?.takeIf { PACKAGE.matches(it) }
        // 服务器没有名字时会把包名填进 appName:那不算名字
        appName?.trim()?.takeIf { it.isNotEmpty() && it != pkg && !PACKAGE.matches(it) }?.let { return it }
        if (pkg == null) return null
        return runCatching { lookup(pkg) }.getOrNull()?.trim()?.takeIf(String::isNotEmpty) ?: pkg
    }

    /**
     * 筛选菜单里用的 App 名:手机上查、查不到用内置知识里登记的名字;还是只有包名时为 null(这一项不进筛选,界面上不出现包名)。
     */
    fun filterName(appName: String?, packageName: String, lookup: (String) -> String): String? =
        (of(appName, packageName, lookup)?.takeIf { it != packageName && !PACKAGE.matches(it) }
            ?: BUNDLED_APP_NAMES[packageName])?.takeIf { !PACKAGE.matches(it) }

    /** [apps](包名 → 服务端名字)换成筛选菜单的选项:只留认得名字的,同名合并成一项(值取第一个包名),按名字排。 */
    fun filterOptions(apps: List<Pair<String, String?>>, lookup: (String) -> String): List<Pair<String, String>> =
        apps.mapNotNull { (pkg, name) -> filterName(name, pkg, lookup)?.let { pkg to it } }
            .distinctBy { it.second }.sortedBy { it.second }
}
