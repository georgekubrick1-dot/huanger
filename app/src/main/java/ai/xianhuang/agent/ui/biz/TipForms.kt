package ai.xianhuang.agent.ui.biz

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.math.roundToInt

/**
 * 情报投稿的纯逻辑(单测覆盖):`details` 与页面字段互转、提交前的检查、状态的说法。
 * 规则(字数、图片数、推荐理由个数)以后端 `GET /v1/tips/options` 为准,这里只照着它检查;
 * 字数按码点数(一个 emoji 算一个字),与后端一致。
 */
object TipForms {
    /** 只发这一类型认得的字段;后端对多余字段一律拒绝。 */
    fun detailsJson(kind: TipKind, d: TipDetails): JsonObject = buildJsonObject {
        when (kind) {
            TipKind.Dining -> {
                putJsonArray("reasonCodes") { d.reasonCodes.forEach { add(JsonPrimitive(it)) } }
                d.perPersonCents?.let { put("perPersonCents", it) }
                d.recommendedDishes?.trim()?.takeIf(String::isNotEmpty)?.let { put("recommendedDishes", it) }
            }
            TipKind.Fun -> {
                d.categoryCode?.let { put("categoryCode", it) }
                d.ticketCents?.let { put("ticketCents", it) }
            }
            TipKind.Photo -> d.bestTime?.trim()?.takeIf(String::isNotEmpty)?.let { put("bestTime", it) }
        }
    }

    fun details(o: JsonObject): TipDetails {
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        fun i(k: String) = (o[k] as? JsonPrimitive)?.intOrNull
        return TipDetails(
            reasonCodes = (o["reasonCodes"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
            perPersonCents = i("perPersonCents"), recommendedDishes = s("recommendedDishes"),
            categoryCode = s("categoryCode"), ticketCents = i("ticketCents"), bestTime = s("bestTime"),
        )
    }

    fun chars(s: String): Int = s.trim().let { it.codePointCount(0, it.length) }

    /** 「38.5」元 → 3850 分;空的为 null;认不出返回 -1(页面提示)。 */
    fun cents(yuan: String): Int? {
        val t = yuan.trim()
        if (t.isEmpty()) return null
        val v = t.toDoubleOrNull() ?: return -1
        if (v < 0 || v > MAX_YUAN) return -1
        return (v * 100).roundToInt()
    }

    /** 3850 分 → 「38.5」;整数不带小数。 */
    fun yuan(cents: Int?): String = when {
        cents == null -> ""
        cents % 100 == 0 -> (cents / 100).toString()
        else -> "%.2f".format(cents / 100.0).trimEnd('0')
    }

    /** 提交前的检查:返回第一条问题,没有为 null。 */
    fun problem(rule: TipRule, maxReasons: Int, f: TipFormState): String? {
        val body = chars(f.body)
        return when {
            rule.nameRequired && f.name.isBlank() -> if (rule.kind == TipKind.Dining) "请填写店名" else "请填写地点名称"
            chars(f.name) > NAME_MAX -> "名称最多 $NAME_MAX 个字"
            f.spot == null -> "请先获取位置"
            f.cityCode == null -> "请选择城市"
            body < rule.bodyMin -> "${bodyLabel(rule.kind)}至少 ${rule.bodyMin} 个字(现在 $body 个)"
            body > rule.bodyMax -> "${bodyLabel(rule.kind)}最多 ${rule.bodyMax} 个字"
            f.images.size < rule.imagesMin -> "至少传 ${rule.imagesMin} 张图片"
            f.images.size > rule.imagesMax -> "最多 ${rule.imagesMax} 张图片"
            f.images.any { it.mediaId == null } -> "图片还在上传，请稍等"
            rule.kind == TipKind.Dining && f.reasons.isEmpty() -> "至少选 1 个推荐理由"
            rule.kind == TipKind.Dining && f.reasons.size > maxReasons -> "最多选 $maxReasons 个推荐理由"
            rule.kind == TipKind.Dining && cents(f.price) == -1 -> "人均请填数字"
            rule.kind == TipKind.Dining && chars(f.extra) > EXTRA_MAX -> "推荐菜最多 $EXTRA_MAX 个字"
            rule.kind == TipKind.Fun && f.category == null -> "请选择场所分类"
            rule.kind == TipKind.Fun && cents(f.price) == -1 -> "门票请填数字，免费填 0"
            rule.kind == TipKind.Photo && chars(f.extra) > EXTRA_MAX -> "最佳拍摄时间最多 $EXTRA_MAX 个字"
            else -> null
        }
    }

    fun bodyLabel(kind: TipKind) = if (kind == TipKind.Photo) "拍摄说明" else "体验分享"

    fun submission(kind: TipKind, f: TipFormState, resubmissionOfId: String?): TipSubmission = TipSubmission(
        kind, f.cityCode!!, f.name.trim().ifEmpty { null }, f.spot!!, f.body.trim(), f.images.mapNotNull { it.mediaId },
        when (kind) {
            TipKind.Dining -> TipDetails(reasonCodes = f.reasons, perPersonCents = cents(f.price), recommendedDishes = f.extra.trim().ifEmpty { null })
            TipKind.Fun -> TipDetails(categoryCode = f.category, ticketCents = cents(f.price))
            TipKind.Photo -> TipDetails(bestTime = f.extra.trim().ifEmpty { null })
        },
        resubmissionOfId,
    )

    /** 重提:把原投稿填回表单(图片沿用原来的 mediaId)。 */
    fun prefill(t: TipItem): TipFormState = TipFormState(
        name = t.name.orEmpty(), body = t.body, spot = t.spot, cityCode = t.cityCode,
        images = t.images.map { TipFormImage(it.url ?: "", it.mediaId) },
        reasons = t.details.reasonCodes,
        price = yuan(if (t.kind == TipKind.Fun) t.details.ticketCents else t.details.perPersonCents),
        extra = (if (t.kind == TipKind.Photo) t.details.bestTime else t.details.recommendedDishes).orEmpty(),
        category = t.details.categoryCode,
    )

    fun statusLabel(status: String): String = when (status) {
        "SUBMITTED" -> "待审核"
        "REVIEWING" -> "审核中"
        "ADOPTED" -> "已采纳"
        "REJECTED" -> "未通过"
        "DUPLICATE" -> "重复"
        else -> status
    }

    /** 详情页顶上一句话。 */
    fun statusHint(t: TipItem): String = when (t.status) {
        "SUBMITTED", "REVIEWING" -> "运营正在看，审核结果会发到消息盒子"
        "ADOPTED" -> "已采纳，「${t.kind?.label ?: "成长线"}」成长值已计入会员中心"
        "REJECTED" -> when {
            t.canResubmit -> "没有通过，可以修改后重新提交一次"
            t.resubmissionId != null -> "没有通过，已经重新提交过"
            else -> "没有通过，这条不能再重新提交"
        }
        "DUPLICATE" -> "这个地方已经有人推荐过了"
        else -> ""
    }

    const val NAME_MAX = 80
    const val EXTRA_MAX = 50
    private const val MAX_YUAN = 100_000.0
}

/** 表单里的一张图:[localUri] 是本地或网络地址(显示用),[mediaId] 上传好了才有。 */
data class TipFormImage(val localUri: String, val mediaId: String? = null)

/** 投稿表单。[price] 是人均或门票(元,字符串),[extra] 是推荐菜或最佳拍摄时间。 */
data class TipFormState(
    val name: String = "",
    val body: String = "",
    val spot: TipSpot? = null,
    val cityCode: String? = null,
    val images: List<TipFormImage> = emptyList(),
    val reasons: List<String> = emptyList(),
    val price: String = "",
    val extra: String = "",
    val category: String? = null,
)
