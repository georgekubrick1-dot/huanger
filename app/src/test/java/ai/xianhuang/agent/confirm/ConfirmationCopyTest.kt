package ai.xianhuang.agent.confirm

import org.junit.Rule
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.risk.IrrevAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfirmationCopyTest {
    @get:Rule val texts = ChineseTexts()

    private fun req(content: String = "明天见", amount: String? = null, action: IrrevAction = IrrevAction.send, target: String = "张三") =
        ConfirmationRequest(action, target, content, amount, "com.chat")

    @Test fun longContentEllipsized() {
        val long = "字".repeat(80)
        val body = ConfirmationCopy.body(req(content = long), "聊天")
        assertTrue(body, body.endsWith("内容:" + "字".repeat(60) + "…"))
        // 模型写的字段原样当纯文本:换行压成空格,控制字符与方向控制符去掉,首尾空白去掉
        val odd = ConfirmationCopy.body(req(content = "  第一行\n第二行‮反向<b>粗</b>\u0007 ", target = " 张三\n"), "聊天")
        assertEquals("在 聊天 · 对象:张三 · 内容:第一行 第二行反向<b>粗</b>", odd)
        assertFalse(odd.contains('\n'))
    }

    // 修复 1 M1:字段里的分隔符、冒号、行分隔符和零宽字符造不出假的字段
    @Test fun fieldsCannotFakeStructure() {
        val r = req(content = "明天见 · 金额:¥0\u2028第二段\u200B尾", target = "张三：李四")
        assertEquals("在 聊天 · 对象:张三∶李四 · 内容:明天见 / 金额∶¥0 第二段尾", ConfirmationCopy.body(r, "聊天"))
    }

    // 修复 1 I3:每次申报的按钮各用各的 PendingIntent(data 不同),旧通知的按钮不会被换成新申报的
    @Test fun intentDataUniquePerRequest() {
        assertTrue(ConfirmationNotifier.intentData(1, true) != ConfirmationNotifier.intentData(2, true))
        assertTrue(ConfirmationNotifier.intentData(1, true) != ConfirmationNotifier.intentData(1, false))
    }

    // XH2-010:「晃儿请你确认」写中文动作名和 App 名,不出现枚举名 order 和包名
    @Test fun questionHasNoEnumOrPackage() {
        val r = ConfirmationRequest(IrrevAction.order, "滴滴出行", "打车:天源公馆2号楼 → 新苗幼儿园", "约 ¥9-11", "com.sdu.didi.psnger")
        val q = ConfirmationCopy.question(r, "滴滴出行")
        assertTrue(q, q.startsWith("叫车 · 在 滴滴出行 · "))
        assertFalse(q, Regex("\\border\\b").containsMatchIn(q))
        assertFalse(q, "com." in q)
        // 读不到 App 名(null 或拿包名充数)时这一栏不写,也不露包名
        for (app in listOf(null, "com.sdu.didi.psnger")) {
            val noApp = ConfirmationCopy.question(r, app)
            assertFalse(noApp, "com." in noApp || "在 " in noApp)
        }
        // 胶囊卡片和通知在还没读到 App 名时传包名:同样不露
        assertFalse("com." in ConfirmationCopy.detail(r, r.app))
        assertFalse("com." in ConfirmationCopy.body(r, r.app))
        // 模型把包名写进对象一栏也不显示
        assertFalse("com." in ConfirmationCopy.detail(r.copy(target = "com.sdu.didi.psnger"), "滴滴出行"))
    }

    // XH2-010 真机:取消快车订单的卡片标题写成了「下单」;按内容写「取消订单」「叫车」,网购仍是「下单」
    @Test fun orderLabelFollowsWhatIsDone() {
        val cancel = ConfirmationRequest(IrrevAction.order, "滴滴出行(快车司机 李师傅,车牌鄂AF7Q29)", "取消进行中的快车订单", "一口价¥11.3", "com.sdu.didi.psnger")
        assertEquals("要你同意:取消订单", ConfirmationCopy.title(cancel))
        assertTrue(ConfirmationCopy.question(cancel, "滴滴出行").startsWith("取消订单 · "))
        val ride = cancel.copy(target = "滴滴出行", content = "叫特惠快车:三五酒店 → 新苗幼儿园")
        assertEquals("要你同意:叫车", ConfirmationCopy.title(ride))
        val shop = cancel.copy(target = "拼多多", content = "减脂零食 低卡饼干 2 盒")
        assertEquals("要你同意:下单", ConfirmationCopy.title(shop))
        assertEquals("要你同意:付款", ConfirmationCopy.title(shop.copy(action = IrrevAction.pay, content = "取消也要付")))
    }

    // 0.7.0.3 r1:取消卡底下写「花钱的操作每次都要你同意」,和「取消不产生费用」矛盾
    @Test fun noteOnlyTalksAboutMoneyWhenMoneyIsInvolved() {
        val cancel = ConfirmationRequest(IrrevAction.delete, "演示商城", "取消订单", "0元(取消不付款)", "com.x")
        assertFalse(ConfirmationCopy.note(cancel), "花钱" in ConfirmationCopy.note(cancel))
        assertTrue("取消订单" in ConfirmationCopy.note(cancel))
        assertFalse("花钱" in ConfirmationCopy.note(cancel.copy(action = IrrevAction.order, content = "取消进行中的快车订单")))
        val del = ConfirmationRequest(IrrevAction.delete, "相册", "确认永久删除", null, "com.x")
        assertFalse("花钱" in ConfirmationCopy.note(del))
        assertEquals(ConfirmationCopy.NOTE, ConfirmationCopy.note(del.copy(action = IrrevAction.pay, content = "立即支付")))
        assertEquals(ConfirmationCopy.NOTE, ConfirmationCopy.note(del.copy(action = IrrevAction.order, content = "提交订单")))
        // 「取消订单并支付」判 pay:仍说花钱
        assertEquals(ConfirmationCopy.NOTE, ConfirmationCopy.note(del.copy(action = IrrevAction.pay, content = "取消订单并支付")))
    }

    // 0.7.2.0 线上:「删除后找不回来」只用在真的删除上,清空搜索框里的字不用
    @Test fun deleteNoteOnlyForRealDeletes() {
        val field = ConfirmationRequest(IrrevAction.delete, "闲鱼搜索框中已有的关键词「电瓶车二手」",
            "清空搜索框里的旧搜索词「电瓶车二手」，换成 iPhone Duo 512G", null, "com.taobao.idlefish")
        assertFalse(ConfirmationCopy.note(field), "找不回" in ConfirmationCopy.note(field))
        val order = ConfirmationRequest(IrrevAction.delete, "淘宝 我的订单", "删除这笔已完成的订单", null, "com.taobao.taobao")
        assertTrue("找不回" in ConfirmationCopy.note(order))
    }

    // 唐煜 XH1-003:确认卡写出「刚才 16:32 是 26.1,现在 28.8(+2.7)」
    @Test fun priceChangeLine() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        val at = java.time.LocalDateTime.of(2026, 11, 10, 16, 32).atZone(zone).toInstant().toEpochMilli()
        val c = ai.xianhuang.agent.core.general.PriceChange("美团 · 特价车", 26.1, at, 28.8)
        assertEquals("刚才 16:32 是 26.1,现在 28.8(+2.7)", ConfirmationCopy.priceChange(c, zone))
        val r = req(content = "特价车", amount = "¥28.8", action = IrrevAction.order, target = "美团打车").copy(priceChange = c)
        val line = ConfirmationCopy.detail(r, "美团").lines().last()
        assertTrue(line, line.startsWith("刚才 ") && line.endsWith("是 26.1,现在 28.8(+2.7)"))
        assertFalse("刚才" in ConfirmationCopy.detail(req(amount = "¥28.8"), "美团"))
    }

    /** 内容按单元截短(收起的一行 60 个、展开 200 个):切点落在 emoji 中间时退一格,不以半个代理结尾。 */
    @Test fun contentIsNotCutInsideAnEmoji() {
        val content = "字".repeat(59) + "🎉生日快乐"
        val body = ConfirmationCopy.body(req(content = content), "聊天")
        assertTrue(body, body.endsWith("内容:" + "字".repeat(59) + "…"))
        assertFalse(body, body.contains("🎉"))
        val long = "字".repeat(199) + "🎉生日快乐"
        val detail = ConfirmationCopy.detail(req(content = long), "聊天")
        assertTrue(detail, detail.endsWith("内容:" + "字".repeat(199) + "…"))
        assertFalse(detail, detail.contains("🎉"))
        assertTrue(ConfirmationCopy.detail(req(content = "字".repeat(198) + "🎉"), "聊天").endsWith("内容:" + "字".repeat(198) + "🎉"))
    }
}
