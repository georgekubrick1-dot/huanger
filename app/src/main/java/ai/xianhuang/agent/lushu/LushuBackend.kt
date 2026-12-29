package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.account.LikeState
import ai.xianhuang.agent.account.MyLushu
import ai.xianhuang.agent.account.PlazaDetail
import ai.xianhuang.agent.account.PlazaPage
import ai.xianhuang.agent.account.PlazaSort
import ai.xianhuang.agent.account.LushuConsent
import ai.xianhuang.agent.account.LushuClient
import ai.xianhuang.agent.account.ShareResult
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/** 界面用到的路书接口(见 [LushuClient]);单测换成假的。 */
interface LushuBackend {
    suspend fun share(body: JsonObject): ShareResult
    suspend fun mine(): MyLushu
    /** 手动分享我的一条待分享(POST /me/lushu/:id/share);已分享过抛 409 not_pending。 */
    suspend fun shareMine(shareId: String): ai.xianhuang.agent.account.MyShare?
    suspend fun withdraw(shareId: String): Int
    suspend fun plaza(packageName: String?, query: String?, sort: PlazaSort, cursor: String?, brand: String? = null): PlazaPage
    /** 广场可选品牌;老服务端没有为 null(不显示品牌筛选)。 */
    suspend fun plazaBrands(): List<ai.xianhuang.agent.account.PlazaBrand>? = null
    suspend fun plazaDetail(id: String): PlazaDetail
    suspend fun like(id: String, on: Boolean): LikeState
    /** 上报本机没分享成的原因码(见 [RejectionReporter]);失败照常抛,由调用方静默处理。 */
    suspend fun reportRejection(reason: String, pkg: String?, source: String)
}

class ClientBackend(private val c: LushuClient) : LushuBackend {
    override suspend fun share(body: JsonObject) = c.share(body)
    override suspend fun mine() = c.mine()
    override suspend fun shareMine(shareId: String) = c.shareMine(shareId)
    override suspend fun withdraw(shareId: String) = c.withdraw(shareId)
    override suspend fun plaza(packageName: String?, query: String?, sort: PlazaSort, cursor: String?, brand: String?) = c.plaza(packageName, query, sort, cursor, brand)
    override suspend fun plazaBrands() = c.plazaBrands()
    override suspend fun plazaDetail(id: String) = c.plazaDetail(id)
    override suspend fun like(id: String, on: Boolean) = c.like(id, on)
    override suspend fun reportRejection(reason: String, pkg: String?, source: String) = c.reportRejection(reason, pkg, source)
}

/** 设置里「路书分享」开关在界面这边的样子(0.7.1.2 起默认开,不再单独授权);单测换成假的。 */
interface ConsentGate {
    val granted: StateFlow<Boolean>
    fun grant()
    /** 撤销授权;[withdrawShared] 时一并撤回已分享的全部,返回撤回了几条。 */
    suspend fun revoke(withdrawShared: Boolean): Int
    /** 上传体的 consent:本人实际同意的那版(见 [ai.xianhuang.agent.account.LushuConsent.uploadVersion])。 */
    fun uploadVersion(): String = ai.xianhuang.agent.core.lushu.LushuRules.CONSENT
    /** 同意过当前版本(lushu-v5):办成的路书不论长短都可以自动发布(见 [LushuAutoScope])。 */
    fun agreedCurrent(): Boolean = false
}

/** 开关和「要不要再问」一起改:打开了就重新开始问,关掉了就不再在结果卡片上问。 */
class AppConsentGate(private val consent: LushuConsent, private val policy: ShareAskPolicy) : ConsentGate {
    override val granted: StateFlow<Boolean> get() = consent.granted
    override fun grant() {
        consent.grant()
        policy.setOptedOut(false)
    }
    override suspend fun revoke(withdrawShared: Boolean): Int {
        policy.setOptedOut(true)
        return consent.revoke(withdrawShared)
    }
    override fun uploadVersion(): String = consent.uploadVersion()
    override fun agreedCurrent(): Boolean = consent.agreedCurrent()
}
