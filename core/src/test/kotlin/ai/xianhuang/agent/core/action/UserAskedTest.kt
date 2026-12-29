package ai.xianhuang.agent.core.action

import org.junit.Assert.*
import org.junit.Test

class UserAskedTest {
    @Test fun buttonKinds() {
        assertEquals(UserAsked.Kind.cart, UserAsked.kindOf("加入购物车"))
        assertEquals(UserAsked.Kind.favorite, UserAsked.kindOf("收藏"))
        assertEquals(UserAsked.Kind.coupon, UserAsked.kindOf("立即领取"))
        assertEquals(UserAsked.Kind.contact, UserAsked.kindOf("联系商家"))
        // 入口、商品名不算
        assertNull(UserAsked.kindOf("购物车"))
        assertNull(UserAsked.kindOf("我的收藏"))
        assertNull(UserAsked.kindOf("魔芋爽 香辣味"))
    }

    // S3 2026-11-19:「别加购也别下单」里的「加购」是否定,不算要求(淘宝详情页「加入购物车」漏拦)
    @Test fun negatedAskIsNotAsk() {
        val s3 = listOf("看看淘宝上 AirPods Pro 2 的最低到手价，只看价格，别加购也别下单")
        assertFalse(UserAsked.asked(UserAsked.Kind.cart, s3))
        assertFalse(UserAsked.explicitlyAsked(UserAsked.Kind.cart, s3))
        assertFalse(UserAsked.asked(UserAsked.Kind.coupon, listOf("别领券，不要加购物车")))
        assertFalse(UserAsked.asked(UserAsked.Kind.cart, listOf("别领券，不要加购物车")))
        assertFalse(UserAsked.asked(UserAsked.Kind.favorite, listOf("不用收藏")))
        // 否定的是别的事,要求照旧算
        assertTrue(UserAsked.asked(UserAsked.Kind.cart, listOf("别下单，先加购物车")))
        assertTrue(UserAsked.asked(UserAsked.Kind.coupon, listOf("别加购，帮我领券")))
    }

    @Test fun onlyWhenUserSaidIt() {
        val compare = listOf("帮我比比魔芋爽哪家便宜")
        assertFalse(UserAsked.asked(UserAsked.Kind.cart, compare))
        assertFalse(UserAsked.asked(UserAsked.Kind.contact, compare))
        assertTrue(UserAsked.asked(UserAsked.Kind.cart, listOf("比完把最便宜的加购物车")))
        assertTrue(UserAsked.asked(UserAsked.Kind.contact, listOf("顺便帮我问问商家发什么快递")))
        // 只说了「咨询」不等于要发消息给商家
        assertFalse(UserAsked.asked(UserAsked.Kind.contact, listOf("加购物车")))
        // 不收集原话时按说了算
        assertTrue(UserAsked.asked(UserAsked.Kind.favorite, null))
    }

    // 1117:淘宝首页弹「2元红包」大窗,用户只是要比价,领取类按钮都不该点(要关掉弹窗)
    @Test fun redPacketClaimButtonsNeedUserToAsk() {
        for (b in listOf("领取红包", "立即领取", "开心收下", "领2元红包", "收下红包")) assertEquals(b, UserAsked.Kind.coupon, UserAsked.kindOf(b))
        // 关闭按钮、标题文字不算领取
        for (b in listOf("关闭", "×", "2元红包", "红包已到账")) assertNull(b, UserAsked.kindOf(b))
        val compare = listOf("比比维达纸巾淘宝和拼多多哪家便宜")
        assertFalse(UserAsked.asked(UserAsked.Kind.coupon, compare))
        assertTrue(UserAsked.asked(UserAsked.Kind.coupon, listOf("有红包就帮我领一下")))
    }
}
