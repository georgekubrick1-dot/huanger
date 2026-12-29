package ai.xianhuang.agent.wxapi

import ai.xianhuang.agent.account.WechatLogin
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.tencent.mm.opensdk.modelbase.BaseReq
import com.tencent.mm.opensdk.modelbase.BaseResp
import com.tencent.mm.opensdk.modelmsg.SendAuth
import com.tencent.mm.opensdk.openapi.IWXAPIEventHandler

/** 微信授权完成后回到这里:把 code 交给 [WechatLogin],立即关掉自己回到登录页。 */
open class WXEntryActivity : Activity(), IWXAPIEventHandler {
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
        val api = WechatLogin.api(this)
        if (api == null || !api.handleIntent(intent, this)) finish()
    }

    override fun onReq(req: BaseReq?) = finish()

    override fun onResp(resp: BaseResp?) {
        if (resp is SendAuth.Resp) WechatLogin.deliver(resp)
        finish()
    }
}
