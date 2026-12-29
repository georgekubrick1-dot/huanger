package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.lushu.CardAuthor
import ai.xianhuang.agent.core.lushu.CardWire
import ai.xianhuang.agent.core.lushu.LushuCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LushuAuthorLineTest {
    private val pioneer = { who: String -> "开路人 $who" }
    private fun line(c: LushuCard) = LushuCardCopy.authorLine(c, "闲晃官方", pioneer)

    /** 人设号昵称和普通用户一样打码:四个字以上露头尾。 */
    @Test fun officialWithNickShowsMaskedPersonaNick() {
        val c = LushuCard(shareId = "a", origin = CardWire.ORIGIN_OFFICIAL, author = CardAuthor(nick = "小满下班去哪吃", official = true, level = 4))
        assertEquals("开路人 小**吃", line(c))
    }

    @Test fun officialWithoutNickFallsBackToXianhuangOfficial() {
        assertEquals("闲晃官方", line(LushuCard(shareId = "b", origin = CardWire.ORIGIN_OFFICIAL)))
        assertEquals("闲晃官方", line(LushuCard(shareId = "c", author = CardAuthor(nick = "  ", official = true))))
    }

    @Test fun officialNotAchievedShowsBareNick() {
        val c = LushuCard(shareId = "d", outcome = CardWire.FAILED, author = CardAuthor(nick = "老陈淘数码", official = true))
        assertEquals("老**码", line(c))
    }

    /** 0.7.3.4 起不写等级(人设号没有等级,统一不写)。 */
    @Test fun userCardHasNoLevel() {
        val c = LushuCard(shareId = "e", author = CardAuthor(nick = "测**", level = 4))
        assertEquals("开路人 测**", line(c))
    }

    /** 后端给了没打码的昵称时客户端自己打码。 */
    @Test fun userCardMasksRawNick() {
        val c = LushuCard(shareId = "e2", author = CardAuthor(nick = " 测试用户 ", level = 2))
        assertEquals("开路人 测**户", line(c))
        assertEquals("匿名晃友", line(LushuCard(shareId = "e3", author = CardAuthor(nick = "匿名晃友"))).removePrefix("开路人 "))
    }

    @Test fun maskNickKeepsFirstCodePoint() {
        assertEquals("小**吃", LushuCardCopy.maskNick("小满下班去哪吃"))
        assertEquals("测**", LushuCardCopy.maskNick("测**"))
        assertEquals("A**e", LushuCardCopy.maskNick("  Alice "))
        assertEquals("\uD83D\uDE00*心", LushuCardCopy.maskNick("\uD83D\uDE00开心"))
        assertEquals("小*", LushuCardCopy.maskNick("小满"))
        assertEquals("小*", LushuCardCopy.maskNick("小"))
        assertEquals("张*三", LushuCardCopy.maskNick("张小三"))
        assertEquals("开*\uD83D\uDE00", LushuCardCopy.maskNick("开心\uD83D\uDE00"))
        assertEquals("闲晃官方", LushuCardCopy.maskNick("闲晃官方"))
        assertEquals("匿名晃友", LushuCardCopy.maskNick("匿名晃友"))
        assertNull(LushuCardCopy.maskNick("  "))
        assertNull(LushuCardCopy.maskNick(null))
    }

    /** 人设号(official + 有人设昵称)不打「官方」标签;真官方(昵称空或是后端兜底的「闲晃官方」)才打;普通用户不打。 */
    @Test fun officialTagOnlyForRealOfficial() {
        val persona = LushuCard(shareId = "p", origin = CardWire.ORIGIN_OFFICIAL, author = CardAuthor(nick = "小满下班去哪吃", official = true))
        assertFalse(LushuCardCopy.officialTag(persona))
        assertEquals("小满下班去哪吃", LushuCardCopy.personaNick(persona))
        assertTrue(LushuCardCopy.officialTag(LushuCard(shareId = "o1", origin = CardWire.ORIGIN_OFFICIAL)))
        assertTrue(LushuCardCopy.officialTag(LushuCard(shareId = "o2", author = CardAuthor(nick = "闲晃官方", official = true))))
        assertTrue(LushuCardCopy.officialTag(LushuCard(shareId = "o3", author = CardAuthor(nick = " ", official = true))))
        assertFalse(LushuCardCopy.officialTag(LushuCard(shareId = "u", author = CardAuthor(nick = "测**", level = 2))))
        assertNull(LushuCardCopy.personaNick(LushuCard(shareId = "u2", author = CardAuthor(nick = "测**"))))
    }

    /** 老后端给真官方的署名就是「闲晃官方」:照旧写「闲晃官方」,不套「开路人」。 */
    @Test fun serverOfficialNickIsNotPersona() {
        val c = LushuCard(shareId = "f", author = CardAuthor(nick = "闲晃官方", official = true))
        assertEquals("闲晃官方", line(c))
    }
}
