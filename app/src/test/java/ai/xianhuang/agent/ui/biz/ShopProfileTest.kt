package ai.xianhuang.agent.ui.biz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShopProfileTest {
    @Test fun dropsDuplicatesAndCitations() {
        val raw = """
            # 华莱士·全鸡汉堡（吉庆街店）
            > 一句话：咔滋脆鸡肉堡是核心爆款 [f:咔滋脆鸡肉堡][e:1]

            ## 基本信息
            - 地址：长盛大厦
            - 人均：¥21

            ## 招牌与必点
            - 咔滋脆鸡肉堡 — 核心招牌[e:2]
        """.trimIndent()
        assertEquals("## 招牌与必点\n- 咔滋脆鸡肉堡 — 核心招牌", ShopProfile.clean(raw))
    }

    @Test fun onlyDuplicatesIsNull() {
        assertNull(ShopProfile.clean("# 店名\n> 一句话\n## 基本信息\n- 地址：x"))
        assertNull(ShopProfile.clean(null))
    }

    @Test fun plainTextKept() {
        assertEquals("老字号，排队多", ShopProfile.clean("老字号，排队多"))
    }
}
