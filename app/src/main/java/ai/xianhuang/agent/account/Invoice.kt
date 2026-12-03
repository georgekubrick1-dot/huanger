package ai.xianhuang.agent.account

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 一张开票申请:[status] pending 待开票 / issued 已开票 / rejected 已驳回([adminNote] 是运营写的原因)。 */
data class Invoice(
    val id: String, val status: String, val title: String, val adminNote: String?, val createdAt: Long,
) {
    val rejected: Boolean get() = status == "rejected"

    companion object {
        /** 解析发票对象;响应包了一层 {invoice:{…}} 也认。没有 id 为 null。 */
        fun parse(o: JsonObject?): Invoice? {
            o ?: return null
            val x = (o["invoice"] as? JsonObject) ?: o
            return Invoice(
                id = str(x, "id") ?: return null,
                status = str(x, "status") ?: "pending",
                title = str(x, "title").orEmpty(),
                adminNote = (str(x, "rejectReason") ?: str(x, "adminNote"))?.takeIf { it.isNotBlank() },
                createdAt = time(x, "createdAt"),
            )
        }
    }
}

/**
 * 能开票的已付订单(`GET /me/invoices/eligible`):会员订单,0.6.17 起也有点数包订单([points] = 后端 kind=points)。
 * [canApply] 现在能不能直接申请(会员服务期结束 / 点数包点数用完、没有在办或已开的票);
 * [canEarly] 还没到但可以提前开(0.6.17):用户先同意「开票后这笔订单不能退款」,提交带 earlyConsent。
 * 老后端没有 canEarly 字段时,按「会员服务期没结束且没有在办的票」推断。
 * [reason] 不能申请时服务端给的原因,[invoice] 最近一张申请(没有为 null)。
 */
data class InvoiceOrder(
    val orderId: String, val tier: String, val tierName: String, val amountYuan: Double,
    val paidAt: Long, val serviceEndsAt: Long, val canApply: Boolean, val reason: String?, val invoice: Invoice?,
    val points: Boolean = false,
    val canEarly: Boolean = false,
) {
    companion object {
        /** 响应是数组,或 {items:[…]} / {orders:[…]}。 */
        fun parseList(o: JsonObject): List<InvoiceOrder> {
            val arr = (o["items"] as? JsonArray) ?: (o["orders"] as? JsonArray) ?: return emptyList()
            return arr.mapNotNull { (it as? JsonObject)?.let(::parse) }
        }

        fun parseList(arr: JsonArray): List<InvoiceOrder> = arr.mapNotNull { (it as? JsonObject)?.let(::parse) }

        fun parse(x: JsonObject): InvoiceOrder? {
            val id = str(x, "orderId") ?: return null
            return InvoiceOrder(
            orderId = id,
            tier = str(x, "tier").orEmpty(),
            tierName = str(x, "tierName").orEmpty(),
            amountYuan = str(x, "amountYuan")?.toDoubleOrNull() ?: 0.0,
            paidAt = time(x, "paidAt"),
            serviceEndsAt = time(x, "serviceEndsAt"),
            canApply = str(x, "canApply") == "true",
            reason = (str(x, "reasonText") ?: str(x, "reason"))?.takeIf { it.isNotBlank() },
            invoice = Invoice.parse(x["invoice"] as? JsonObject),
            points = str(x, "kind") == "points" || str(x, "tier") == "points",
            canEarly = when (str(x, "canEarly")) {
                "true" -> true
                "false" -> false
                else -> str(x, "reason") == "in_service" || str(x, "reason") == "points_left"
            },
            )
        }
    }
}

/** 开票表单(`POST /me/invoices`)。[company] 企业抬头(税号必填);空的可选项不发。 */
data class InvoiceForm(
    val orderId: String, val company: Boolean, val title: String, val taxNo: String, val email: String,
    val address: String = "", val phone: String = "", val bankName: String = "", val bankAccount: String = "", val remark: String = "",
    /** 用户在确认框里同意了「现在开票后,这笔订单不能退款」(0.6.17 提前开票);只在 true 时发。 */
    val earlyConsent: Boolean = false,
) {
    /** 第一处填得不对的说明;都对为 null。 */
    fun problem(): String? = InvoiceRules.problem(this)

    fun body(): JsonObject = buildJsonObject {
        put("orderId", orderId)
        put("titleType", if (company) "company" else "personal")
        put("title", title.trim())
        if (company) put("taxNo", InvoiceRules.normTaxNo(taxNo))
        put("email", email.trim())
        fun opt(k: String, v: String) { if (v.isNotBlank()) put(k, v.trim()) }
        opt("address", address); opt("phone", phone); opt("bankName", bankName); opt("bankAccount", bankAccount); opt("remark", remark)
        if (earlyConsent) put("earlyConsent", true)
    }
}

/** 开票表单的本地校验(纯函数,单测见 InvoiceTest)。 */
object InvoiceRules {
    private val TAX_NO = Regex("^[0-9A-Z]{15}$|^[0-9A-Z]{18}$|^[0-9A-Z]{20}$")
    private val EMAIL = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

    /** 税号去掉空格、转大写。 */
    fun normTaxNo(s: String): String = s.filterNot { it.isWhitespace() }.uppercase()

    /** 纳税人识别号:15、18 或 20 位字母数字(统一社会信用代码是 18 位)。 */
    fun validTaxNo(s: String): Boolean = TAX_NO.matches(normTaxNo(s))

    fun validEmail(s: String): Boolean = s.trim().length <= 254 && EMAIL.matches(s.trim())

    fun problem(f: InvoiceForm): String? = when {
        f.title.isBlank() -> if (f.company) "请填写公司名称" else "请填写发票抬头"
        f.company && f.taxNo.isBlank() -> "企业抬头要填税号"
        f.company && !validTaxNo(f.taxNo) -> "税号应为 15、18 或 20 位字母或数字"
        f.email.isBlank() -> "请填写接收发票的邮箱"
        !validEmail(f.email) -> "邮箱格式不对"
        else -> null
    }
}

private fun str(x: JsonObject?, k: String) = (x?.get(k) as? JsonPrimitive)?.contentOrNull

/** 时间:毫秒数,或 ISO-8601 字符串;取不到为 0。 */
private fun time(x: JsonObject, k: String): Long {
    val v = str(x, k) ?: return 0L
    v.toLongOrNull()?.let { return it }
    v.toDoubleOrNull()?.let { return it.toLong() }
    return runCatching { java.time.Instant.parse(v).toEpochMilli() }.getOrDefault(0L)
}
