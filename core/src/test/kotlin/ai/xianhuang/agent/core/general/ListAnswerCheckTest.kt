package ai.xianhuang.agent.core.general

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0727 gap7:s4-mt-1(漏了读到的更高分店)、s4-dy-2(说列表没价格)交出前的核对。读屏行照 13R / vivo 运行记录的样子写。 */
class ListAnswerCheckTest {
    private val task = "中午想吃黄焖鸡米饭，美团外卖上附近哪几家评分高？给我挑三家，起送价和配送费各多少"
    private val reads = listOf(
        "当前 App:com.sankuai.meituan\n综合 \n" +
            "沙县小吃（奥莱西街店） 接受预订 09:30后配送 月售 90 起送 ¥20 免配送费 1.1km 4.9 分 点评收录\n" +
            "戴戴铁板焦饭 接受预订 月售 98 起送 ¥20 免配送费 2.2km 4.8 分\n" +
            "沙县小吃 接受预订 08:30后配送 月售 600+ 起送 ¥20 配送约 ¥0.3 3.2km 4.3 分 点评收录8…",
        "黄焖鸡米饭（烤肉饭） 接受预订 10:00后配送 月售 100+ 起送 ¥15 配送约 ¥1.4 4.6km 4.8 分…\n" +
            "鲍厨娘火锅鸡·鲍汁黄焖鸡（奥莱店） 起送 ¥20 配送约 ¥1 1.1km 4.6 分",
    )

    @Test fun cardsAreParsedFromListLines() {
        val c = ListAnswerCheck.cards(reads)
        assertEquals(5, c.size)
        assertEquals(ListAnswerCheck.Card("沙县小吃（奥莱西街店）", 4.9), c[0])
    }

    @Test fun answerThatSkipsTheTopShopIsFlagged() {
        // 13R r21a3:选了 4.8、4.8、4.6,漏了 4.9 的沙县
        val answer = "1. 黄焖鸡米饭（烤肉饭）4.8 分 2. 戴戴铁板焦饭 4.8 分 3. 鲍厨娘火锅鸡 4.6 分"
        val m = ListAnswerCheck.missedHigher(task, answer, reads)
        assertEquals(listOf("沙县小吃（奥莱西街店）"), m.map { it.name })
    }

    @Test fun completeTopThreePasses() {
        val answer = "沙县小吃（奥莱西街店）4.9 分；戴戴铁板焦饭 4.8 分；黄焖鸡米饭（烤肉饭）4.8 分"
        assertTrue(ListAnswerCheck.missedHigher(task, answer, reads).isEmpty())
    }

    @Test fun onlyRatingTasks() {
        assertTrue(ListAnswerCheck.missedHigher("美团外卖上附近哪几家黄焖鸡便宜", "戴戴铁板焦饭 4.8 分", reads).isEmpty())
    }

    @Test fun priceSaidMissingIsFlagged() {
        val t = "抖音上附近有什么自助餐团购，挑三个，哪家店、多少钱"
        val s = ListAnswerCheck.priceClaimedMissing(t, "1. 龍歌 ¥35.9。2. 金琦隆 ¥48.9。3. 老贺家：列表上没有显示价格。")
        assertNotNull(s)
        assertTrue(s, s!!.contains("老贺家"))
        assertNull(ListAnswerCheck.priceClaimedMissing(t, "1. 龍歌 ¥35.9 2. 金琦隆 ¥48.9 3. 老贺家 ¥51.9"))
        // 单个东西问价、说没看到价格:不是列表题,不查
        assertNull(ListAnswerCheck.priceClaimedMissing("看价格", "没看到价格"))
    }

    // S23 g7.2 r40a2 的读屏样子:发车时刻、历时、车次号各占一行;到达时刻后面不跟历时
    private val trainScreen = listOf("trainlistitem_rootview\n07:38\n5时24分\nimage\n汉口\n¥\n起\nG2368\n371\n13:02\n上海虹桥\n" +
        "trainlistitem_rootview\n07:55\n3时36分\nimage\n起\n武汉\n上海虹桥\n11:31\n¥\nG458\n354\n" +
        "trainlistitem_rootview\n08:27\n5时55分\n武汉\nG2817\n418\n14:22\n",
        "trainlistitem_rootview\n10:45\n5时2分\n武汉\nG1730\n354\n15:47\n" +
        "trainlistitem_rootview\n12:18\n5时10分\n汉口\nG1234\n360\n17:28\n")

    @Test fun trainsParsedWithDepartureNotArrival() {
        val t = ListAnswerCheck.trains(trainScreen)
        assertEquals(listOf("07:38 G2368", "07:55 G458", "08:27 G2817", "10:45 G1730", "12:18 G1234"), t.map { "${it.depart} ${it.code}" })
    }

    @Test fun answerStartingMidListMissesEarliestTrains() {
        val task = "携程上看看明天上午武汉到上海的高铁有哪几班，二等座多少钱"
        val answer = "08:27 G2817 ¥418；10:45 G1730 ¥354"
        assertEquals(listOf("G2368", "G458"), ListAnswerCheck.missedTrains(task, answer, trainScreen).map { it.code })
        // 提醒带上列表价(S23 g7.4 r40a1 漏价)
        assertEquals(listOf("371", "354"), ListAnswerCheck.missedTrains(task, answer, trainScreen).map { it.price })
        // 从最早一班列起:不退回;下午的 G1234 不在上午,也不算漏
        assertTrue(ListAnswerCheck.missedTrains(task, "G2368 07:38、G458 07:55、G2817 08:27、G1730 10:45", trainScreen).isEmpty())
        // 不是列车次的题:不查
        assertTrue(ListAnswerCheck.missedTrains("G2817 几点到上海", "14:22 到 G2817", trainScreen).isEmpty())
    }

    @Test fun morningAnswerListingAfternoonTrainsIsFlagged() {
        // 0729 r2c ctrip-2 / 0728 r1:「上午」的回答把 12:18 的车次也列了进去;上午 = 发车 < 12:00
        val task = "携程上看看明天上午武汉到上海的高铁有哪几班，二等座多少钱"
        val all = "G2368 07:38、G458 07:55、G2817 08:27、G1730 10:45"
        assertEquals(listOf("G1234"), ListAnswerCheck.outsideWindow(task, "$all、G1234 12:18", trainScreen).map { it.code })
        assertTrue(ListAnswerCheck.outsideWindow(task, all, trainScreen).isEmpty())
        // 12:00 整点发车不算上午;11:59 算
        val edge = listOf("trainlistitem_rootview\n11:59\n5时1分\nG11\n300\n" + "trainlistitem_rootview\n12:00\n5时1分\nG12\n300\n")
        assertEquals(listOf("G12"), ListAnswerCheck.outsideWindow(task, "G11 11:59、G12 12:00", edge).map { it.code })
        // 下午的题:上午的车次是多列;没问时段的题不查
        assertEquals(listOf("G2368", "G458", "G2817", "G1730"), ListAnswerCheck.outsideWindow("明天下午武汉到上海的高铁有哪几班", "$all、G1234", trainScreen).map { it.code })
        assertTrue(ListAnswerCheck.outsideWindow("明天武汉到上海的高铁有哪几班", "$all、G1234", trainScreen).isEmpty())
        // 车次号前缀相同(G12 / G1234)不误认
        assertTrue(ListAnswerCheck.outsideWindow(task, "G11 11:59", edge + listOf("trainlistitem_rootview\n13:00\n5时1分\nG119\n300\n")).isEmpty())
    }
}
