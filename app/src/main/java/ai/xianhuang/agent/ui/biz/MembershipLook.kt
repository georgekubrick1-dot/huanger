package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.biz.LevelLabel
import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * 会员中心的展示规则,照老版小程序 `subpackages/account/history/membership-center.ts`:
 * 勋章分「行为 / 贡献 / 认证」三组,每条线有自己的计量单位(家、处、个、人、条、天)。
 * 分数、等级、门槛都来自后端 `/v1/membership/me`,这里只决定怎么摆、怎么说。
 */

/** 勋章墙的一组。 */
enum class MedalGroup(val label: String) { Behavior("行为勋章"), Contribution("贡献勋章"), Certification("认证勋章") }

/** 一条线的计量:「已贡献 3 家店铺」。 */
data class Quantity(val unit: String, val subject: String, val action: String)

/** 勋章墙上的一枚。[level] 认证为 null;[lit] 是否已点亮(线到 L1 或认证有效)。 */
data class Medal(
    val code: String,
    val name: String,
    val group: MedalGroup,
    val level: Int?,
    val lit: Boolean,
    val status: String,
)

/**
 * 推荐行动(会员中心「推荐行动」与勋章详情底部按钮)。只放现在真能加分、App 里有入口的事:
 * 情报投稿被采纳计贡献线,路书发布计开路人;交给晃儿办事是晃儿的本职。
 * (原来的发布路线 / 参加路线 / 宝藏店铺对应的局头、吃货线后端还没接业务,不再推荐。)
 */
enum class MemberAction(val title: String, val description: String, val button: String) {
    SubmitTip("投稿情报", "推荐宝藏店铺、好玩去处或机位，被采纳可点亮贡献勋章", "去投稿"),
    ShareRoutebook("分享路书", "分享办成的计开路人积分，分享卡住的计修路人积分", "去分享"),
    AskHuanger("交给晃儿办件事", "说一句话，晃儿替你在手机上把事办成", "去试试"),
}

object MembershipLook {
    /** 认证目录:`/me` 只返回有效的认证,未获得的也要在墙上显示成灰的。 */
    val CERTIFICATIONS = listOf(CertInfo("LOCAL_GUIDE", "本地推荐官"))

    val BEHAVIOR = listOf("DINING_FOODIE", "PLACE_PLAYER", "ACTIVE_DAYS")
    val CONTRIBUTION = listOf("DINING_RADAR", "FUN_DETECTIVE", "PHOTO_SPOT_HUNTER", "GROWTH_AMBASSADOR", "ROUTE_PIONEER", "ROUTE_FIXER")
    /** 开路人、修路人,勋章墙贡献组里排最前(修路人紧挨开路人)。 */
    private val ROUTE_FIRST = listOf("ROUTE_PIONEER", "ROUTE_FIXER")

    private val QUANTITY = mapOf(
        "DINING_RADAR" to Quantity("家", "店铺", "已贡献"),
        "FUN_DETECTIVE" to Quantity("处", "好玩去处", "已贡献"),
        "PHOTO_SPOT_HUNTER" to Quantity("个", "机位", "已贡献"),
        "GROWTH_AMBASSADOR" to Quantity("人", "有效新用户", "已成功邀请"),
        "DINING_FOODIE" to Quantity("家", "店铺", "已消费"),
        "PLACE_PLAYER" to Quantity("条", "有效路线", "已发起并完成"),
        "ACTIVE_DAYS" to Quantity("天", "", "已累计活跃"),
        // 开路人(0.7.2 新规则):分享办成的任务计分(契约 v1 I-3)
        "ROUTE_PIONEER" to Quantity("次", "办成的分享", "已分享"),
        // 修路人(0.7.2 新规则):分享卡住的任务计分(契约 v1 I-3)
        "ROUTE_FIXER" to Quantity("次", "卡住的分享", "已分享"),
    )

    fun quantity(code: String): Quantity = QUANTITY[code] ?: Quantity("次", "有效行为", "已累计")

    fun groupOf(code: String): MedalGroup = when (code) {
        in BEHAVIOR -> MedalGroup.Behavior
        in CONTRIBUTION -> MedalGroup.Contribution
        else -> MedalGroup.Contribution
    }

    fun isCertification(code: String): Boolean = CERTIFICATIONS.any { it.code == code }

    /** 「L3」,0 级「未解锁」;超过最高门槛也统一写最高级(L10)(不再写「顶级·12天」)。 */
    fun levelText(t: TrackInfo): String = if (t.level <= 0) "未解锁" else LevelLabel.of(t.level)

    /** 勋章墙:贡献、行为、认证三组(贡献在前);贡献组开路人、修路人打头,其余按后端顺序;已下线的线照样显示。 */
    fun wall(m: MembershipInfo): Map<MedalGroup, List<Medal>> {
        val tracks = m.tracks.map { t ->
            Medal(t.code, t.name, groupOf(t.code), t.level, t.level > 0, if (!t.active && t.level == 0) "暂未开放" else levelText(t))
        }
        val certs = (CERTIFICATIONS + m.certifications.filter { c -> CERTIFICATIONS.none { it.code == c.code } }).map { c ->
            val valid = m.certifications.any { it.code == c.code }
            Medal(c.code, c.name, MedalGroup.Certification, null, valid, if (valid) "有效认证" else "未获得")
        }
        val contribution = tracks.filter { it.group == MedalGroup.Contribution }.sortedBy { ROUTE_FIRST.indexOf(it.code).let { i -> if (i < 0) ROUTE_FIRST.size else i } }
        return linkedMapOf(
            MedalGroup.Contribution to contribution,
            MedalGroup.Behavior to tracks.filter { it.group == MedalGroup.Behavior },
            MedalGroup.Certification to certs,
        )
    }

    /** 总等级卡下面一行:「距 L3 还差 120 分」。 */
    fun totalProgress(t: TrackInfo): String = when {
        t.nextGap == null -> if (t.display.startsWith("顶级")) "${LevelLabel.of(t.level)}·${t.points}分" else "已达到最高等级"
        else -> "距 ${LevelLabel.of(t.level + 1)} 还差 ${t.nextGap.coerceAtLeast(0)} 分"
    }

    /** 某一级的累计门槛;后端没给门槛时为 null。 */
    fun threshold(t: TrackInfo, level: Int): Int? = t.thresholds.getOrNull(level - 1)

    /** 老后端只给 7 个门槛,等级一览至少显示这么多级。 */
    const val MIN_LEVEL_COUNT = 7

    /** 等级一览显示几级:至少 7 级(老后端只给 7 个门槛),新后端给到 10 个门槛就显示到 L10。 */
    fun maxLevel(t: TrackInfo): Int = maxOf(MIN_LEVEL_COUNT, t.thresholds.size)

    /** 本级进度 (已走, 本级要走);到顶或不知道门槛时为 null。 */
    fun stepProgress(t: TrackInfo): Pair<Int, Int>? {
        val next = threshold(t, t.level + 1) ?: return null
        val prev = if (t.level <= 0) 0 else threshold(t, t.level) ?: 0
        val need = (next - prev).coerceAtLeast(1)
        return (t.points - prev).coerceIn(0, need) to need
    }

    /** 详情页「距 L4 还差 3 家店铺」。 */
    fun nextLevelText(t: TrackInfo): String {
        val q = quantity(t.code)
        val gap = t.nextGap ?: return "已达到最高等级"
        return "距 ${LevelLabel.of(t.level + 1)} 还差 ${gap.coerceAtLeast(0)} ${q.unit}${q.subject}"
    }

    /** 详情页预览某一级时的状态。 */
    fun previewState(t: TrackInfo, level: Int): String = when {
        level == t.level -> "当前等级"
        level < t.level -> "当前已解锁"
        else -> "尚未解锁"
    }

    /** 勋章详情底部的去处:情报三条线去投稿,开路人去分享路书;其余线现在没有能加分的入口,不给按钮。 */
    fun nextStep(code: String): Pair<String, Any>? = when (code) {
        "DINING_RADAR" -> "提交本地情报" to TipKind.Dining
        "FUN_DETECTIVE" -> "提交本地情报" to TipKind.Fun
        "PHOTO_SPOT_HUNTER" -> "提交本地情报" to TipKind.Photo
        "ROUTE_PIONEER", "ROUTE_FIXER" -> "分享路书" to MemberAction.ShareRoutebook
        else -> null
    }

    /** 贡献记录一行右边:「+1 家」;撤销的是「-1 家」。 */
    fun unitPoints(u: UnitItem): String {
        val n = if (u.valid) u.points else -u.points
        return "${if (n > 0) "+" else ""}$n ${quantity(u.trackCode).unit}"
    }

    fun unitKind(u: UnitItem): String = if (u.valid) "贡献生效" else "贡献撤销"

    /** 佩戴页:能戴的在前(按等级降序),灰的在后。 */
    fun wearOptions(m: MembershipInfo): List<Medal> {
        val all = wall(m).values.flatten()
        return all.filter { it.lit }.sortedByDescending { it.level ?: 0 } + all.filterNot { it.lit }
    }

    /** 佩戴页点一枚:已选则取消;没选且没满就追加到末尾(按选择顺序展示)。 */
    fun toggle(chosen: List<String>, code: String, max: Int = MembershipState.MAX_FEATURED): List<String> = when {
        code in chosen -> chosen - code
        chosen.size >= max -> chosen
        else -> chosen + code
    }
}

/**
 * 勋章图案:老版小程序同一套图(`cloud-assets/home/membership-ds-20261013a-07-*`),
 * 缩到 288px 转成 webp 打进 `assets/membership/`,不走网络。
 * 开路人(`route-pioneer-*`)取自 Figma「闲晃 App 2.0」勋章母版第 11 类(节点 4173:40956),同样 288px webp。
 * 修路人(`route-fixer-*`)取自设计给的「12 修路人｜母版」SVG,同样切法、288px webp。
 * L8~L10(0.7.1.2,十类成长线 + 总等级):取自 Figma「闲晃 App 2.0」03 图标库「勋章 · 大图」(4561:28648)
 * 各类母版 L8~L10 亮/灰,同样 288px webp;个人主页小图取自「勋章 · 小图」(4561:36522),
 * 成就 24、总等级 26 的 B 版原尺寸按 3.375 倍切(`*-small-lit.webp`)。
 */
object MedalArt {
    /** 勋章图画到 L10(0.7.1.2 起 L8~L10 有自己的图);更高的等级沿用 L10 的图。 */
    const val MAX_ART_LEVEL = 10

    /** 某一级用哪张图:1..MAX_ART_LEVEL,0 级或没给等级用 1 级的图。 */
    fun artLevel(level: Int?): Int = (level ?: 1).coerceIn(1, MAX_ART_LEVEL)

    /** 开路人成长线 code(后端 ROUTE_PIONEER),也是取图名。 */
    const val ROUTE_PIONEER = "ROUTE_PIONEER"
    /** 修路人成长线 code(后端 ROUTE_FIXER,ADR 0049),也是取图名。 */
    const val ROUTE_FIXER = "ROUTE_FIXER"
    private val cache = LruCache<String, ImageBitmap>(64)

    /** 资源路径;认不出的 code 为 null(页面显示占位)。 */
    fun path(code: String, level: Int?, lit: Boolean): String? {
        val slug = when (code) {
            "LOCAL_GUIDE", "LOCAL_RECOMMENDER" -> return "membership/local-recommender-cert-${if (lit) "lit" else "unlit"}.webp"
            "TOTAL" -> return "membership/total-level-l${artLevel(level)}-lit.webp"
            "DINING_RADAR", "FUN_DETECTIVE", "PHOTO_SPOT_HUNTER", "GROWTH_AMBASSADOR",
            "DINING_FOODIE", "PLACE_PLAYER", "ACTIVE_DAYS", "ROUTE_PIONEER", "ROUTE_FIXER" -> code.lowercase().replace('_', '-')
            else -> return null
        }
        return "membership/$slug-l${artLevel(level)}-${if (lit) "lit" else "unlit"}.webp"
    }

    fun cached(path: String): ImageBitmap? = cache.get(path)

    suspend fun load(context: Context, path: String): ImageBitmap? = cache.get(path) ?: withContext(Dispatchers.IO) {
        runCatching { context.assets.open(path).use { BitmapFactory.decodeStream(it) }?.asImageBitmap() }
            .getOrNull()?.also { cache.put(path, it) }
    }
}
