package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.ModelError
import org.junit.Assert.assertEquals
import org.junit.Test

/** 任务因模型出错停下时给用户的说法:闲晃网关的拒绝照服务端原话说,别家服务商照旧。 */
class UserReasonTest {
    @Test fun huangerGatewayWordingIsShownAsIs() {
        assertEquals("操作太快了，请稍等一下", userReason(ModelError.RateLimited(null, "操作太快了，请稍等一下")))
        assertEquals("同时进行的事情太多了，请等一会儿", userReason(ModelError.RateLimited(1000, "同时进行的事情太多了，请等一会儿")))
        // 每日上限(429 quota_exceeded)和点数(402 out_of_credits)是两回事:说清楚不是点数不够
        assertEquals("今天的用量到上限了（不是点数不够），明天 0 点恢复", userReason(ModelError.PolicyRefused("quota_exceeded", "今天的使用额度已用完，明天再来")))
        assertEquals("今天的请求次数到上限了（不是点数不够），明天 0 点恢复", userReason(ModelError.PolicyRefused("quota_exceeded", "今天的使用次数已用完，明天再来")))
        assertEquals("今天的请求次数到上限了（不是点数不够），明天 0 点恢复", userReason(ModelError.PolicyRefused("quota_exceeded", "")))
        assertEquals("闲晃的点数用完了,明天再来。", userReason(ModelError.PolicyRefused("out_of_credits", "")))
        assertEquals("今天的点数用完了，明天再来", userReason(ModelError.PolicyRefused("out_of_credits", "今天的点数用完了，明天再来")))
    }

    @Test fun otherProvidersKeepTheGenericWording() {
        assertEquals("模型服务限流,重试后仍然请求太频繁。请稍后再试,或检查账户的调用频率限制。", userReason(ModelError.RateLimited(null)))
        assertEquals("模型账户额度已用完,请检查服务商账户的余额或套餐。", userReason(ModelError.QuotaExceeded()))
    }
}
