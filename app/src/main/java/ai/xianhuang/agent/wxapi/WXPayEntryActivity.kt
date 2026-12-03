package ai.xianhuang.agent.wxapi

import ai.xianhuang.agent.account.WechatPay
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.tencent.mm.opensdk.modelbase.BaseReq
import com.tencent.mm.opensdk.modelbase.BaseResp
import com.tencent.mm.opensdk.modelpay.PayResp
import com.tencent.mm.opensdk.openapi.IWXAPIEventHandler

/** 微信支付完成后回到这里:把结果交给 [WechatPay](它再去服务端查单),立即关掉自己。 */
open class WXPayEntryActivity : Activity(), IWXAPIEventHandler {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        val api = WechatPay.api(this)
        if (api == null || !api.handleIntent(intent, this)) finish()
    }

    override fun onReq(req: BaseReq?) = finish()

    override fun onResp(resp: BaseResp?) {
        if (resp is PayResp) WechatPay.deliver(resp)
        finish()
    }
}
