package ai.xianhuang.agent.realtime

import ai.xianhuang.agent.account.HuangerAccount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/**
 * 实时连接和私聊需要的登录态:根地址、账号、业务访问令牌与刷新。实现是 [BizRealtimeAuth];
 * 实时与私聊只认这个小接口,测试里可替换。
 */
interface RealtimeAuth {
    /** 根地址(决定 2:`https://<域名>/huanger/api`),没有结尾斜杠。 */
    val baseUrl: String

    /** 当前登录账号;没登录、退出登录为 null。实时连接、JuggleIM、前台服务跟着它启停。 */
    val accountId: StateFlow<String?>

    /** 当前业务访问令牌;没登录为 null。 */
    suspend fun accessToken(): String?

    /** 强制刷新(和接口客户端串行);返回新令牌,刷新失败返回 null(登录态由基础层清掉)。 */
    suspend fun refreshAccessToken(): String?
}

/**
 * 基于业务令牌层([ai.xianhuang.agent.core.biz.BizSession])的实现:令牌与接口客户端共用一把刷新锁,
 * 刷新被服务端拒绝时登录态由基础层清掉,[accountId] 随之变 null,实时连接停下。
 */
class BizRealtimeAuth(private val account: HuangerAccount, scope: CoroutineScope) : RealtimeAuth {
    override val baseUrl: String get() = HuangerAccount.endpoints.root
    override val accountId: StateFlow<String?> =
        account.user.map { it?.accountId }.stateIn(scope, SharingStarted.Eagerly, account.user.value?.accountId)

    override suspend fun accessToken(): String? = withContext(Dispatchers.IO) { account.session.accessToken() }

    override suspend fun refreshAccessToken(): String? = withContext(Dispatchers.IO) {
        val current = account.session.peekAccessToken() ?: return@withContext null
        account.session.refreshAfter(current)
    }
}
