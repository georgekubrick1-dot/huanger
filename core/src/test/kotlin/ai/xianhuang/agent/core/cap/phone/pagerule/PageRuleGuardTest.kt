package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 禁点名单:不管规则怎么写,领取、付款、确认、同意、授权一类都不点;只点关掉一类。 */
class PageRuleGuardTest {
    private fun allowed(label: String) = PageRuleGuard.check(label) is PageRuleGuard.Verdict.Allow

    @Test fun deniesClaimPayConfirmAgreeAuthorize() {
        val deny = listOf(
            "领取", "立即领取", "领红包", "开心收下", "收下红包", "开通", "立即开通", "开通会员", "付款", "立即付款", "去支付",
            "立即购买", "确认", "确定", "提交订单", "同意", "同意并继续", "授权", "允许", "开启通知", "去开启", "立即更新",
            "立即升级", "领取优惠券", "抢购", "领 5 元红包", "OK", "Allow", "Agree", "Claim", "Buy now", "Update",
            // 繁体
            "確認", "領取", "立即購買",
        )
        for (d in deny) assertTrue("$d 不该点", !allowed(d))
    }

    @Test fun allowsCloseWords() {
        val ok = listOf("关闭", "×", "✕", "以后再说", "暂不", "暂不更新", "暂不开启", "跳过", "跳过 3", "跳过广告", "取消", "不允许",
            "我知道了", "知道了", "稍后再说", "下次再说", "Not now", "Skip", "Close", "Later", "不感兴趣", "残忍拒绝")
        for (a in ok) assertTrue("$a 应可点", allowed(a))
    }

    @Test fun negationDoesNotCountAsDenyWord() {
        assertEquals(null, PageRuleGuard.denied("暂不开启"))
        assertEquals(null, PageRuleGuard.denied("不允许"))
        assertTrue(PageRuleGuard.denied("允许") != null)
        assertTrue(PageRuleGuard.denied("暂不开启，立即领取") != null)
    }

    @Test fun unknownWordsAreNotClicked() {
        for (s in listOf("首页", "搜索", "我的", "继续", "下一步", "好的", "进入", "去看看")) assertTrue(s, !allowed(s))
    }

    @Test fun alignedWithIrreversibleDetector() {
        // IrreversibleDetector 认得的付款、下单、发送、删除,这里一律不点
        for (s in listOf("结算", "删除", "发送", "提交", "买单", "红包")) assertTrue(s, PageRuleGuard.denied(s) != null)
    }

    @Test fun targetWithDeniedChildIsRefused() {
        // 可点的容器自己没字,里面写着「立即领取」:不点
        val box = group(node("立即领取"), click = true)
        assertTrue(PageRuleGuard.check(box, unlabeledClose = true, screenWidth = 1080) is PageRuleGuard.Verdict.Deny)
        // 自己写「关闭」但里面混了「领取」:不点
        val mixed = node("关闭", click = true, kids = arrayOf(node("领取")))
        assertTrue(PageRuleGuard.check(mixed, true, 1080) is PageRuleGuard.Verdict.Deny)
        // 容器里只有「以后再说」:点
        val later = group(node("以后再说"), click = true)
        assertTrue(PageRuleGuard.check(later, false, 1080) is PageRuleGuard.Verdict.Allow)
    }

    @Test fun unlabeledIconNeedsCloseVidOrSmallIcon() {
        val closeVid = node(vid = "com.x:id/iv_close", cls = "android.widget.ImageView", click = true)
        assertTrue(PageRuleGuard.check(closeVid, false, 1080) is PageRuleGuard.Verdict.Allow)
        val plain = node(vid = "com.x:id/banner", cls = "android.widget.ImageView", click = true, bounds = intArrayOf(0, 0, 80, 80))
        assertTrue(PageRuleGuard.check(plain, false, 1080) is PageRuleGuard.Verdict.Deny)
        assertTrue(PageRuleGuard.check(plain, true, 1080) is PageRuleGuard.Verdict.Allow)
        // 一整张图(大块)没字,即使规则写了 unlabeledClose 也不点:多半是领红包的大图
        val big = node(cls = "android.widget.ImageView", click = true, bounds = intArrayOf(0, 300, 1000, 1500))
        assertTrue(PageRuleGuard.check(big, true, 1080) is PageRuleGuard.Verdict.Deny)
    }

    @Test fun longTextIsContentNotButton() {
        assertTrue(!allowed("关闭后将无法再领取本次的新人专享红包哦"))
    }

    @Test fun claimRefusalDistinguishesClaimSubscribeFromNegationOrOtherDenials() {
        assertTrue(PageRuleGuard.isClaimRefusal("deny:领取", "立即领取"))
        assertTrue(PageRuleGuard.isClaimRefusal("deny:开通", "开通免密支付"))
        assertTrue(PageRuleGuard.isClaimRefusal("", "开心收下"))
        assertTrue(!PageRuleGuard.isClaimRefusal("not a close word", "暂不领取"))
        assertTrue(!PageRuleGuard.isClaimRefusal("deny:升级", "立即升级"))
    }
}
