package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.record.EngineStats
import ai.xianhuang.agent.core.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 规则命中上报的条目(0.7.2.2):只有包名、版本号、编号、原因码和次数。
 * 运行事件里跟着编号的按钮字、原因后面的细节、路线编号一个字都不能进请求体。
 */
class RuleHitsTest {
    private val mt = "com.sankuai.meituan"
    private val jd = "com.jingdong.app.mall"

    private fun clear(detail: String) = RunEvent.State(1, EngineStats.CLEAR, detail)
    private fun flowEnd(detail: String) = RunEvent.State(2, EngineStats.FLOW_END, detail)
    private fun replay(route: String, step: Int, total: Int, matched: Boolean) = RunEvent.Replay(3, route, step, total, matched, "点了「去支付」")

    private val flows = mapOf("mt.shop.search" to mt, "jd.shop.search" to jd)
    private val rules = mapOf("mt.splash.skip" to mt, "jd.coupon.close" to jd, "g.splash.skip" to "")
    private val routes = mapOf("route-1" to mt, "route-2" to jd)
    private val versions = mapOf(mt to 1200300403L)

    private fun hits(events: List<RunEvent>, cancelled: Boolean = false) =
        RuleHit.of(events, flows::get, rules::get, routes::get, versions::get, cancelled)

    @Test fun aggregatesByPackageKindIdAndReason() {
        val out = hits(listOf(
            clear("mt.splash.skip 跳过"), clear("mt.splash.skip 跳过广告"), clear("jd.coupon.close 关闭"),
            flowEnd("mt.shop.search steps=3 reason=stop:results are on screen now: answer from the cards"),
            flowEnd("mt.shop.search steps=1 reason=page_unknown:com.sankuai.meituan/.SomeActivity"),
            flowEnd("mt.shop.search steps=2 reason=stop:done"),
            flowEnd("jd.shop.search steps=0 reason=guard:forbidden"),
        ))
        assertEquals(listOf(
            RuleHit(mt, 1200300403L, "rule", "mt.splash.skip", "hit", 2),
            RuleHit(mt, 1200300403L, "flow", "mt.shop.search", "stop", 2),
            RuleHit(jd, 0, "rule", "jd.coupon.close", "hit", 1), // 读不到版本报 0
            RuleHit(mt, 1200300403L, "flow", "mt.shop.search", "page_unknown", 1),
            RuleHit(jd, 0, "flow", "jd.shop.search", "guard", 1),
        ), out)
    }

    @Test fun nothingFromTheScreenOrTheTaskGetsIntoTheBody() {
        val out = hits(listOf(
            clear("mt.splash.skip 立即领取88元红包"),
            flowEnd("mt.shop.search steps=2 reason=action_failed:点了「去支付」没反应,用户输入 13800001234"),
            replay("route-1", 1, 3, true), replay("route-1", 2, 3, false),
            RunEvent.State(4, "task_goal", "帮我在美团点一份黄焖鸡"),
        ))
        val body = RuleHit.body("vivo", out).toString()
        for (leak in listOf("领取", "红包", "去支付", "13800001234", "黄焖鸡", "route-1", "点了", "steps", "SomeActivity"))
            assertFalse("请求体里不该有「$leak」: $body", body.contains(leak))
        assertEquals(
            """{"v":1,"brand":"vivo","items":[""" +
                """{"package":"$mt","versionCode":1200300403,"kind":"rule","id":"mt.splash.skip","reason":"hit","count":1},""" +
                """{"package":"$mt","versionCode":1200300403,"kind":"flow","id":"mt.shop.search","reason":"action_failed","count":1},""" +
                """{"package":"$mt","versionCode":1200300403,"kind":"replay","id":"replay","reason":"step_2","count":1}]}""",
            body,
        )
        // 条目和请求体的键就这几个
        assertEquals(setOf("package", "versionCode", "kind", "id", "reason", "count"), out.first().toJson().keys)
        assertEquals(setOf("v", "brand", "items"), RuleHit.body("vivo", out).keys)
    }

    @Test fun unknownReasonsBecomeOtherAndOddIdsAreDropped() {
        val out = hits(listOf(
            flowEnd("mt.shop.search steps=1 reason=brand_new_reason:whatever"),
            flowEnd("mt.shop.search steps=1 no reason at all"),
            flowEnd("not.in.rules steps=1 reason=stop:x"),           // 查不到包:不报
            flowEnd("立即领取 steps=1 reason=stop:x"),                 // 编号不像编号:不报
            clear("g.splash.skip 跳过"),                              // 全局规则没有包名:不报
            clear("unknown.rule 关闭"),
            clear(""),
        ))
        assertEquals(listOf(RuleHit(mt, 1200300403L, "flow", "mt.shop.search", "other", 2)), out)
        assertTrue(RuleHit.FLOW_REASONS.containsAll(listOf("stop", "need_slot", "cancelled", "timeout", "guard")))
    }

    @Test fun replayReportsWhereItBrokeOncePerRoute() {
        // 走完
        assertEquals(listOf(RuleHit(mt, 1200300403L, "replay", "replay", "done", 1)),
            hits(listOf(replay("route-1", 1, 2, true), replay("route-1", 2, 2, true))))
        // 第 2 步对不上
        assertEquals("step_2", hits(listOf(replay("route-1", 1, 4, true), replay("route-1", 2, 4, false))).single().reason)
        // 第一步就对不上
        assertEquals("step_1", hits(listOf(replay("route-1", 1, 4, false))).single().reason)
        // 没走完也没有对不上的记录(任务失败或被别的打断):算断在下一步
        assertEquals("step_3", hits(listOf(replay("route-1", 1, 4, true), replay("route-1", 2, 4, true))).single().reason)
        // 同样的情形但任务是用户停的:不报
        assertTrue(hits(listOf(replay("route-1", 1, 4, true), replay("route-1", 2, 4, true)), cancelled = true).isEmpty())
        // 用户停之前已经对不上了:照报
        assertEquals("step_2", hits(listOf(replay("route-1", 1, 4, true), replay("route-1", 2, 4, false)), cancelled = true).single().reason)
        // 很靠后的步数封顶在 30
        assertEquals("step_30", hits(listOf(replay("route-1", 45, 60, false))).single().reason)
        // 两条路线各算一次;查不到主 App 的路线不报
        val two = hits(listOf(replay("route-1", 1, 1, true), replay("route-2", 1, 2, false), replay("route-x", 1, 2, false)))
        assertEquals(listOf(mt to "done", jd to "step_1"), two.map { it.packageName to it.reason })
    }

    @Test fun emptyRunHasNothingToReportAndTheListIsCapped() {
        assertTrue(hits(emptyList()).isEmpty())
        assertTrue(hits(listOf(RunEvent.State(1, "task_started", "x"))).isEmpty())
        val many = (1..80).map { i -> "mt.flow.n$i" }
        val out = RuleHit.of(many.map { flowEnd("$it steps=1 reason=stop:x") } + flowEnd("${many[70]} steps=1 reason=stop:x"),
            { mt }, { null }, { null }, { 5L })
        assertEquals(RuleHit.MAX_ITEMS, out.size)
        assertEquals("次数多的排前面,不会被截掉", many[70], out.first().id)
        // 同一个键的次数封顶 1000
        val flood = RuleHit.of(List(1200) { clear("mt.splash.skip x") }, { null }, rules::get, { null }, versions::get)
        assertEquals(1000, flood.single().count)
    }
}
