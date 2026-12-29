package ai.xianhuang.agent.core.privacy

import ai.xianhuang.agent.core.privacy.Pii.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PiiTest {
    private fun cats(text: String, only: Set<Category> = Pii.ALL) = Pii.find(text, only).map { it.category }
    private fun values(text: String, c: Category) = Pii.find(text, setOf(c)).map { it.value(text) }
    private fun has(text: String, c: Category) = Pii.find(text, setOf(c)).isNotEmpty()

    // ---------- 手机号 ----------

    @Test fun phone() {
        assertEquals(listOf("13800138000"), values("我手机号 13800138000,", Category.PHONE_CN))
        assertEquals(listOf("+86 138-0013-8000"), values("call +86 138-0013-8000", Category.PHONE_CN))
        assertEquals(listOf("138 0013 8000"), values("号码 138 0013 8000", Category.PHONE_CN))
        assertTrue(has("１３８００１３８０００", Category.PHONE_CN)) // 全角
    }

    @Test fun phoneInsideLongerNumberNotHit() {
        assertFalse(has("订单号 2138001380001", Category.PHONE_CN))
        assertFalse(has("13800138000123", Category.PHONE_CN))
        assertFalse(has("时间戳 1763362049123", Category.PHONE_CN))
        assertFalse(has("12800138000", Category.PHONE_CN)) // 12 开头不是手机号
    }

    // ---------- 身份证 ----------

    @Test fun idCardChecksum() {
        assertEquals(listOf("11010519491231002X"), values("身份证 11010519491231002X 。", Category.ID_CN))
        assertTrue(has("证件号440308199001011239", Category.ID_CN))
        assertTrue(has("身份证１１０１０５１９４９１２３１００２ｘ", Category.ID_CN)) // 全角、小写 x
    }

    @Test fun idCardInvalidNotHit() {
        assertFalse(has("单号 440308199001011234", Category.ID_CN)) // 校验位不对
        assertFalse(has("单号 110105194913310021", Category.ID_CN)) // 13 月
        assertFalse(has("910105194912310026", Category.ID_CN)) // 地区码首位 9 不存在
        assertFalse(has("110105209912310021", Category.ID_CN)) // 出生在未来
        assertFalse(has("911010519491231002X", Category.ID_CN)) // 19 位数字里的一段
    }

    @Test fun oldIdCardOnlyWhenAsked() {
        val t = "老身份证 110105491231002"
        assertTrue(Pii.find(t, setOf(Category.ID_CN), id15 = true).isNotEmpty())
        assertFalse(has(t, Category.ID_CN)) // 默认不认 15 位
        assertFalse(Pii.validId15("110105491331002")) // 13 月
    }

    // ---------- 银行卡 ----------

    @Test fun bankCardLuhn() {
        assertEquals(listOf("4111111111111111"), values("卡号 4111111111111111", Category.BANK_CARD))
        assertEquals(listOf("6222020200112233446"), values("卡号6222020200112233446", Category.BANK_CARD)) // 19 位
        assertEquals(listOf("4111 1111 1111 1111"), values("卡号 4111 1111 1111 1111 谢谢", Category.BANK_CARD))
        assertEquals(listOf("4111-1111-1111-1111"), values("4111-1111-1111-1111", Category.BANK_CARD))
        assertTrue(has("卡号４１１１１１１１１１１１１１１１", Category.BANK_CARD))
    }

    @Test fun bankCardFalsePositives() {
        assertFalse(has("订单号 4111111111111112", Category.BANK_CARD)) // 不过 Luhn
        assertFalse(has("41111111111111110", Category.BANK_CARD)) // 多一位整串不过 Luhn,也不截其中一段
        assertFalse(has("ts=1763362049124", Category.BANK_CARD)) // 毫秒时间戳
        assertFalse(has("0000000000000000", Category.BANK_CARD))
        // 碰巧过 Luhn 但 1 开头:时间戳、订单号,不当卡号
        assertTrue(Pii.luhn("1000000000000008"))
        assertFalse(has("单号 1000000000000008", Category.BANK_CARD))
    }

    // ---------- 邮箱、Key、Bearer、JWT ----------

    @Test fun email() {
        assertEquals(listOf("me.x+1@example.co"), values("写信到 me.x+1@example.co。", Category.EMAIL))
        assertFalse(has("@张三 你好", Category.EMAIL))
    }

    @Test fun apiKeys() {
        val keys = listOf(
            "sk-" + "a1B2c3D4e5F6g7H8i9J0k1L2",
            "AIza" + "SyA1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6",
            "AQ." + "Ab8RN6Lq_x-Zt3VwP0kJ9sYcH2mE4uFgD7aB",
            "ghp_" + "abcdefghijklmnopqrstuvwxyz0123456789",
            "AKIA" + "IOSFODNN7EXAMPLE",
        )
        for (k in keys) assertEquals(k, listOf(k), values("key: $k end", Category.API_KEY))
        assertFalse(has("sky-blue task-1234 AQ.short XAQ.Ab8RN6Lq_x-Zt3VwP0kJ9sY", Category.API_KEY))
    }

    @Test fun bearerMasksOnlyToken() {
        assertEquals("Authorization: Bearer ▢ done", Pii.mask("Authorization: Bearer abc.DEF-123_xyz done"))
        assertFalse(has("Bearer", Category.BEARER))
    }

    @Test fun jwt() {
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U"
        assertEquals(listOf(jwt), values("id_token=$jwt", Category.JWT))
    }

    // ---------- IP ----------

    @Test fun ipv4() {
        assertEquals(listOf("192.168.1.20"), values("连 192.168.1.20:5555", Category.IPV4))
        assertTrue(has("10.0.0.7", Category.IPV4))
        assertFalse(has("256.1.1.1", Category.IPV4))
        assertFalse(has("1.2.3.4.5", Category.IPV4))
        assertFalse(has("v1.2.3.4", Category.IPV4))
        assertFalse(has("版本 1.2.3.4", Category.IPV4))
        assertFalse(has("Android 10.0.0.1 更新", Category.IPV4))
        assertFalse(has("3.14", Category.IPV4))
    }

    // ---------- 车牌 ----------

    @Test fun plates() {
        assertEquals(listOf("京A12345"), values("车牌京A12345停在楼下", Category.PLATE_CN))
        assertTrue(has("粤B·AB123", Category.PLATE_CN))
        assertTrue(has("粤BD12345", Category.PLATE_CN)) // 新能源小型车
        assertTrue(has("沪A12345F", Category.PLATE_CN)) // 新能源大型车
        assertTrue(has("粤B1234学", Category.PLATE_CN))
        assertFalse(has("京A1234", Category.PLATE_CN)) // 少一位
        assertFalse(has("京AABCDE", Category.PLATE_CN)) // 没有数字
        assertFalse(has("京I12345", Category.PLATE_CN)) // 发牌机关代号没有 I
        assertFalse(has("京A123456", Category.PLATE_CN))
    }

    // ---------- 一次性码、CVV、密码 ----------

    @Test fun otpNeedsContext() {
        assertEquals(listOf("482913"), values("【某银行】验证码 482913,5 分钟内有效", Category.OTP))
        assertEquals(listOf("4 8 2 9"), values("your code: 4 8 2 9", Category.OTP))
        assertFalse(has("售价 ¥2026,库存 1288 件", Category.OTP)) // 没有码的词
        assertFalse(has("短信:2026 年 10 月账单 ¥1288,共 3000 元", Category.OTP)) // 年份、金额、带单位
        assertTrue(has("短信验证码７７１２", Category.OTP))
    }

    @Test fun cvv() {
        assertEquals(listOf("123"), values("信用卡 CVV: 123", Category.CVV))
        assertEquals(listOf("4567"), values("安全码是4567", Category.CVV))
        assertFalse(has("CVV 12", Category.CVV))
        assertFalse(has("cvv12345", Category.CVV))
    }

    @Test fun password() {
        assertEquals(listOf("hunter2"), values("my password is hunter2", Category.PASSWORD))
        assertEquals(listOf("123456"), values("支付密码是123456", Category.PASSWORD))
        assertEquals(listOf("123456"), values("123456是我的密码", Category.PASSWORD))
        assertFalse(has("用户忘了密码时会找客服", Category.PASSWORD))
        assertFalse(has("pin this note to the top", Category.PASSWORD))
    }

    // ---------- 税号豁免 ----------

    @Test fun taxIdExempt() {
        assertNull(Pii.hit("用户的发票税号是420100123456782"))
        assertNull(Pii.hit("统一社会信用代码：91420100MA4K12345X"))
        assertEquals(Category.BANK_CARD, Pii.hit("420100123456782"))
        assertFalse(has("税号 11010519491231002X", Category.ID_CN))
    }

    // ---------- hit / mask / 服务端 ----------

    @Test fun hitOrderAndDefaults() {
        assertEquals(Category.API_KEY, Pii.hit("key 是 sk-" + "a1B2c3D4e5F6g7H8i9J0k1L2" + " 卡号 4111111111111111"))
        assertEquals(Category.ID_CN, Pii.hit("我的身份证 11010519491231002X"))
        assertEquals(Category.PASSWORD, Pii.hit("验证码 1 2 3 4")) // 去空白再查
        assertNull(Pii.hit("我手机号 13800138000")) // 手机号不在默认类别
        assertEquals(Category.PHONE_CN, Pii.hit("我手机号 13800138000", Pii.ALL))
    }

    @Test fun maskKeepsSurroundings() {
        val t = "手机 13800138000,邮箱 a@b.cn,卡 4111 1111 1111 1111,ip 10.0.0.7"
        assertEquals("手机 ▢,邮箱 ▢,卡 ▢,ip ▢", Pii.mask(t))
        assertEquals("手机 ***,邮箱 a@b.cn,卡 4111 1111 1111 1111,ip 10.0.0.7", Pii.mask(t, "***", setOf(Category.PHONE_CN)))
        // 全角:区间对应原文
        assertEquals("号码▢。", Pii.mask("号码１３８００１３８０００。"))
    }

    @Test fun ordinaryTextUntouched() {
        for (s in listOf(
            "订单号 202611170647291234 已发货", "2026-11-17 14:30 到北京南站", "G1234 次列车", "价格 ¥1288.00",
            "打开设置,搜索 sky-blue 主题 task-1234 Bearer", "版本 6.3.12 更新", "第 3 单元 1201 室",
        )) assertEquals(s, s, Pii.mask(s))
    }

    /** 服务端拒收的形状 App 一定也拒(App 可以更严)。 */
    @Test fun serverRulesAreSupersetOfServer() {
        val server = listOf(
            Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)"),
            Regex("(?<![0-9A-Za-z])\\d{17}[\\dXx](?![0-9A-Za-z])"),
            Regex("(?<!\\d)(?:\\d[ -]?){15,18}\\d(?!\\d)"),
            Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"),
        )
        val samples = listOf(
            "13800138000", "x19912345678y", "440308199001011234", "11010519491231002X", "1234 5678 9012 3456",
            "1234-5678-9012-3456-789", "a@b.cn", "+8613800138000", "138 0013 8000", "无敏感", "订单 123456789",
        )
        for (s in samples) {
            if (server.any { it.containsMatchIn(s) }) assertTrue(s, Pii.serverRejects(s))
        }
        assertTrue(Pii.serverRejects("+8613800138000")) // 服务端不认,App 更严
        assertFalse(Pii.serverRejects("订单 123456789"))
    }

    /** 界面展示层打码(0.7.0.1 g2-B2):留前 3 后 4,别的字不动。 */
    @Test fun maskPhonesKeepsHeadAndTail() {
        assertEquals("号码 185****5028 已填好", Pii.maskPhones("号码 18512345028 已填好"))
        assertEquals("打 185****5028", Pii.maskPhones("打 +86 185 1234 5028"))
        assertEquals("订单 123456789", Pii.maskPhones("订单 123456789"))
        assertFalse("18512345028" in Pii.maskPhones("A:18512345028，B:13800138000"))
    }
}
