package ai.xianhuang.agent.core.biz

import okhttp3.Interceptor
import okhttp3.Response

/**
 * 给发往业务后端(地址以 [BizEndpoints.root] 开头)的请求带上访问令牌;回 401 时经 [BizSession.refreshAfter] 串行刷新,
 * 换到新令牌就用它重发一次(只一次)。请求自己写了 Authorization 的、或发往别处(OSS 直传)的不动。
 *
 * 晃儿接口(`/v1/huanger/…`)把 `ACCESS_TOKEN_EXPIRED` 映射成小写的 `unauthorized`,和别的 401 分不开,
 * 所以这里对带了令牌的所有 401 都试刷新:令牌其实没过期而是会话被吊销时,刷新同样被拒,登录态照样清掉。
 */
class BizAuthInterceptor(private val endpoints: BizEndpoints, private val session: BizSession) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        if (req.header("Authorization") != null || !req.url.toString().startsWith(endpoints.root)) return chain.proceed(req)
        val token = session.accessToken() ?: return chain.proceed(req)
        val first = chain.proceed(req.newBuilder().header("Authorization", "Bearer $token").build())
        if (first.code != 401) return first
        val fresh = session.refreshAfter(token)
        if (fresh == null || fresh == token) return first
        first.close()
        return chain.proceed(req.newBuilder().header("Authorization", "Bearer $fresh").build())
    }
}
