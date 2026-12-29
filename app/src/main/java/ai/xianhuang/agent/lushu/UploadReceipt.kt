package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.account.LushuRejected
import ai.xianhuang.agent.account.ShareResult
import ai.xianhuang.agent.core.lushu.ShareRejectCode

/**
 * 一次自动上传(自动分享)的结果,写进运行记录排查用(0.7.3.7 的短上传服务端回 200,
 * 一半没存成原料,以前客户端只记 ok=true)。只有结果和原因码,不带任务原话、路线、屏幕文字。
 *
 * - [ok]:上传请求成了没有(服务端回了 2xx)。
 * - [why]:没上传成的原因码:本机没走到上传([NOT_READY])、不在自动发布的授权范围([LushuAutoScope.NOT_COVERED])、
 *   本机拒绝([ShareRejectCode.wire])、没达成(goal_not_achieved)、
 *   服务端拒收([REJECTED] 加服务端的 code,比如 `rejected:not_pending`)、没登录([UNAUTHORIZED])、上传失败(upload_failed / upload_limited)。
 * - 上传成了的带回包里的:[created] 生成了路书没有、[lifecycle]、[material] 服务端把它存成 App 知识原料没有(kept / duplicate / limit / unchecked,
 *   0.7.3.7 起服务端只在授权 v4、办成、步数不到它的发布门槛时给)、[scoring] 不计分原因、[missing] 离发布门槛差什么(服务端还有步数门槛时)。
 *
 * 服务端给的值只收小写字母、数字、下划线(至多 [CODE_MAX] 个字),别的一律记成 [OTHER],保证不会把内容带进记录。
 */
data class UploadReceipt(
    val ok: Boolean,
    val why: String? = null,
    val created: Boolean? = null,
    val lifecycle: String? = null,
    val material: String? = null,
    val scoring: String? = null,
    val missing: List<String> = emptyList(),
) {
    /** 运行记录里的 detail:`ok=true created=false material=kept scoring=material missing=too_few_steps`;没有的项不写。 */
    fun detail(): String = buildList {
        add("ok=$ok")
        why?.let { add("why=$it") }
        created?.let { add("created=$it") }
        lifecycle?.let { add("lifecycle=$it") }
        material?.let { add("material=$it") }
        scoring?.let { add("scoring=$it") }
        if (missing.isNotEmpty()) add("missing=" + missing.joinToString("+"))
    }.joinToString(" ")

    /** 自动分享那条(`lushu_share`)的 detail:`auto:<路线>:submitted|not_submitted ok=… created=…`(前半截是原来的写法)。 */
    fun shareDetail(routeId: String): String = "auto:$routeId:" + (if (ok) "submitted" else "not_submitted") + " " + detail()

    companion object {
        const val NOT_READY = "not_ready"
        const val REJECTED = "rejected"
        const val UNAUTHORIZED = "unauthorized"
        const val OTHER = "other"
        const val CODE_MAX = 32
        private val CODE = Regex("^[a-z0-9_]{1,32}$") // 长度上限同 CODE_MAX

        /** 服务端给的原因码;不像原因码的(有空格、中文、太长)记成 [OTHER]。 */
        fun code(s: String?): String? = s?.trim()?.takeIf { it.isNotEmpty() }?.let { if (CODE.matches(it)) it else OTHER }

        fun not(why: String) = UploadReceipt(ok = false, why = code(why))

        fun of(r: ShareResult) = UploadReceipt(ok = true, created = r.created, lifecycle = code(r.lifecycle), material = code(r.material),
            scoring = code(r.scoring?.reason), missing = r.publish?.missing.orEmpty().mapNotNull(::code).distinct().take(4))

        /** 上传抛错:[upload] 是 LushuShareFlow 按错误归的上传失败码(服务端拒收、没登录时为 null)。 */
        fun failed(e: Exception, upload: ShareRejectCode?): UploadReceipt = UploadReceipt(ok = false, why = when {
            upload != null -> upload.wire
            e is LushuRejected -> code(e.code)?.let { "$REJECTED:$it" } ?: REJECTED
            e is HuangerError && e.status == 401 -> UNAUTHORIZED
            else -> ShareRejectCode.UploadFailed.wire
        })
    }
}
