package ai.xianhuang.agent.core.agenda

import ai.xianhuang.agent.core.proactive.NoticeRecord
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeScheduleExtractorTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    // 2026-11-18 周三 10:00 CST
    private val baseMs = LocalDate.of(2026, 11, 18).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()

    @Test fun extractsDingTalkAndFeishuMeetingsWithTimeAndPlace() {
        val notices = listOf(
            NoticeRecord(
                key = "n1",
                packageName = "com.alibaba.android.rimet",
                postedAtMs = baseMs,
                title = "产品研发群",
                text = "@全体成员 明天下午3点半在星云会议室开0.7.1需求评审会议，大家准时参加。",
                sender = "林薇",
                conversationTitle = "产品研发群",
            ),
            NoticeRecord(
                key = "n2",
                packageName = "com.ss.android.lark",
                postedAtMs = baseMs + 1000,
                title = "技术周报",
                text = "各位，本周五18:00前提交周报截止。",
                sender = "陈工",
            ),
        )

        val proposals = NoticeScheduleExtractor.extract(notices, emptySet(), zone)
        assertEquals(2, proposals.size)

        val p1 = proposals[0]
        assertEquals(ProposalChannel.DingTalk, p1.channel)
        assertEquals("产品研发群 · 林薇", p1.groupOrSender)
        assertEquals("星云会议室", p1.place)
        assertEquals(AgendaKind.Appointment, p1.kind)
        val expectedStart1 = LocalDate.of(2026, 11, 19).atTime(15, 30).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedStart1, p1.startAtMs)

        val p2 = proposals[1]
        assertEquals(ProposalChannel.Feishu, p2.channel)
        assertEquals(AgendaKind.Todo, p2.kind)
        val expectedStart2 = LocalDate.of(2026, 11, 20).atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedStart2, p2.startAtMs)
    }

    @Test fun filtersOutOtpAdsRedPacketsAndHonorsHandledDedupKeys() {
        val notices = listOf(
            NoticeRecord(
                key = "otp1",
                packageName = "com.android.mms",
                postedAtMs = baseMs,
                title = "106900",
                text = "您的登录验证码是 382910，5分钟内有效，请勿泄露。",
            ),
            NoticeRecord(
                key = "ad1",
                packageName = "com.tencent.mm",
                postedAtMs = baseMs + 500,
                title = "微信红包",
                text = "[微信红包] 今晚8点直播间大促优惠券到期提醒",
            ),
            NoticeRecord(
                key = "valid1",
                packageName = "com.tencent.wework",
                postedAtMs = baseMs + 2000,
                title = "架构组",
                text = "下周一上午10点同步发版排期",
            ),
        )

        val firstPass = NoticeScheduleExtractor.extract(notices, emptySet(), zone)
        assertEquals(1, firstPass.size)
        assertEquals(ProposalChannel.WeWork, firstPass.single().channel)

        // 已处理 dedupKey 后不再重复产出
        val secondPass = NoticeScheduleExtractor.extract(notices, setOf(firstPass.single().dedupKey), zone)
        assertTrue(secondPass.isEmpty())
    }
}
