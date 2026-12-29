package ai.xianhuang.agent.ui.biz

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** 免费找搭子(需求 28)的人工入口:发布校验、报名管理、成员、详情页按钮和更多菜单。 */
@OptIn(ExperimentalCoroutinesApi::class)
class RouteManageTest {
    private val now = LocalDateTime.of(2026, 11, 7, 10, 0)
    private val stops = listOf(RouteNodeItem("没坐标的站"), RouteNodeItem("江汉路", lat = 30.58, lng = 114.29))
    private val route = RouteItem("r1", "周末闲晃", cityName = "武汉", date = "2026-11-08", nodes = stops)

    @Test fun defaultsPickFirstStopWithCoordsAndTimes() {
        val d = PublishRules.defaults(route, now)
        assertEquals("4", d.maxParticipants)
        assertEquals(1, d.stopIndex)
        assertEquals("2026-11-08 09:00", d.meetingAt)
        assertEquals("2026-11-08 07:00", d.deadline)
        assertTrue(d.requiresApproval)
    }

    @Test fun buildFromStop() {
        val f = PublishRules.build(route, PublishRules.defaults(route, now), null, now).getOrThrow()
        assertEquals(4, f.maxParticipants)
        assertEquals("江汉路", f.meetingName)
        assertEquals(30.58, f.meetingLat, 0.0)
        assertEquals("2026-11-08T09:00:00+08:00", f.meetingAt)
        assertEquals("2026-11-08T07:00:00+08:00", f.applyDeadlineAt)
        assertNull(f.requirements)
    }

    @Test fun buildFromTypedPlaceNeedsCoords() {
        val i = PublishRules.defaults(route, now).copy(stopIndex = null, meetingName = " 汉口站 ")
        val miss = PublishRules.build(route, i, null, now)
        assertEquals("没找到「汉口站」的位置，换个更具体的名字试试", miss.exceptionOrNull()?.message)
        val ok = PublishRules.build(route, i, GeoPoint(30.6, 114.2), now).getOrThrow()
        assertEquals("汉口站", ok.meetingName)
        assertEquals(114.2, ok.meetingLng, 0.0)
    }

    @Test fun buildRejectsBadInput() {
        val d = PublishRules.defaults(route, now)
        fun err(i: PublishInput) = PublishRules.build(route, i, null, now).exceptionOrNull()?.message
        assertEquals("人数要填数字", err(d.copy(maxParticipants = "x")))
        assertEquals("人数要在 2–6 人之间（含你自己）", err(d.copy(maxParticipants = "1")))
        assertEquals("人数要在 2–6 人之间（含你自己）", err(d.copy(maxParticipants = "7")))
        // 老路线存过更大的上限,默认值压到 6
        assertEquals("6", PublishRules.defaults(route.copy(maxParticipants = 20), now).maxParticipants)
        assertEquals("集合时间格式是 2026-11-08 09:00", err(d.copy(meetingAt = "明天")))
        assertEquals("集合时间要晚于现在", err(d.copy(meetingAt = "2026-11-07 09:00", deadline = "2026-11-07 08:00")))
        assertEquals("报名截止不能晚于集合时间", err(d.copy(deadline = "2026-11-08 10:00")))
        assertEquals("报名截止要晚于现在", err(d.copy(deadline = "2026-11-07 09:00")))
        assertEquals("报名要求最多 200 个字", err(d.copy(requirements = "字".repeat(201))))
        assertEquals("请选一个站点或填写集合地点", err(d.copy(stopIndex = null, meetingName = " ")))
        // 选了没坐标的站点,当成没选
        assertEquals("请选一个站点或填写集合地点", err(d.copy(stopIndex = 0)))
    }

    @Test fun publishGeocodesTypedPlaceAndKeepsKeyOnRetry() = runTest(UnconfinedTestDispatcher()) {
        var fail = true
        val fake = FakePages().apply {
            routeFn = { RouteInfo(RouteItem(it, "t", cityName = "武汉", date = "2099-01-02"), RouteViewer(listOf("publish"), role = "OWNER")) }
            geocodeFn = { _, _ -> GeoPoint(30.0, 114.0) }
            publishFn = { _, _, _ -> if (fail) throw BizError(0, "NETWORK", "") }
        }
        val st = RoutePublishState(fake, backgroundScope, "r1")
        st.load(); advanceUntilIdle()
        st.edit { it.copy(meetingName = "汉口站") }
        st.publish(); advanceUntilIdle()
        assertFalse(st.published.value)
        fail = false
        st.publish(); advanceUntilIdle()
        assertTrue(st.published.value)
        assertEquals("已发布，开始招募", st.notice.value)
        assertTrue("geocode:汉口站:武汉" in fake.calls)
        val keys = fake.calls.filter { it.startsWith("publish:") }
        assertEquals(2, keys.size)
        assertEquals("同一份内容重试用同一个幂等键", keys[0], keys[1])
    }

    @Test fun applicationsTabsAndDecisions() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply {
            applicationsFn = { status, _ -> Page(listOf(ApplicationItem("a1", "u1", "小明", status = status ?: ""), ApplicationItem("a2", "u2", "小红")), null) }
        }
        val st = RouteApplicationsState(fake, backgroundScope, "r1")
        st.list.value.loadMore(); advanceUntilIdle()
        assertEquals(listOf("a1", "a2"), st.list.value.state.value.items.map { it.id })
        st.approve(st.list.value.state.value.items[0]); advanceUntilIdle()
        assertEquals("已通过「小明」", st.notice.value)
        assertEquals(listOf("a2"), st.list.value.state.value.items.map { it.id })
        st.reject(st.list.value.state.value.items[0], "  "); advanceUntilIdle()
        assertTrue("reject:a2:null" in fake.calls)
        assertTrue(st.list.value.state.value.items.isEmpty())
        st.select(ApplicationTab.Approved); advanceUntilIdle()
        assertTrue("apps:r1:APPROVED:null" in fake.calls)
    }

    @Test fun membersOwnerCanRemove() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply { membersFn = { listOf(MemberItem("me-id", "我", "OWNER"), MemberItem("u2", "小红")) } }
        val st = RouteMembersState(fake, backgroundScope, "r1")
        st.load(); advanceUntilIdle()
        val list = (st.members.value as Loadable.Ready).value
        assertTrue(st.iAmOwner(list))
        assertFalse(RouteMembersState(FakePages("u2"), backgroundScope, "r1").iAmOwner(list))
        st.remove(list[1]); advanceUntilIdle()
        assertTrue("removeMember:r1:u2" in fake.calls)
        assertEquals(listOf("me-id"), (st.members.value as Loadable.Ready).value.map { it.accountId })
    }

    @Test fun detailButtonsForOwnerAndMember() = runTest(UnconfinedTestDispatcher()) {
        val st = RouteDetailState(FakePages(), backgroundScope, "r1")
        val pub = RouteItem("r1", "t", status = "PUBLISHED", ownerId = "me-id")
        val owner = RouteInfo(pub, RouteViewer(listOf("manage_applications", "cancel"), role = "OWNER"))
        assertEquals(RouteAction.Manage, st.primaryAction(owner))
        assertTrue(st.canSeeMembers(owner)); assertTrue(st.canCancel(owner)); assertFalse(st.canReport(owner))
        val member = RouteInfo(pub.copy(ownerId = "x"), RouteViewer(listOf("leave"), role = "MEMBER"))
        assertEquals(RouteAction.Leave, st.primaryAction(member))
        assertTrue(st.canSeeMembers(member)); assertFalse(st.canCancel(member)); assertTrue(st.canReport(member))
        val stranger = RouteInfo(pub.copy(ownerId = "x"), RouteViewer(listOf("apply")))
        assertFalse(st.canSeeMembers(stranger)); assertTrue(st.canReport(stranger))
        assertFalse(st.canReport(RouteInfo(pub.copy(ownerId = "x"), null)))
    }

    @Test fun cancelLeaveReportCallBackend() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = RouteDetailState(fake, backgroundScope, "r1")
        st.cancel(" "); advanceUntilIdle()
        st.leave(); advanceUntilIdle()
        st.report(ReportReason.FRAUD, " 骗钱 "); advanceUntilIdle()
        assertTrue("cancel:r1:null" in fake.calls)
        assertTrue("leave:r1" in fake.calls)
        assertTrue("report:ROUTE:r1:FRAUD:骗钱" in fake.calls)
        assertEquals("举报已提交，我们会尽快处理", st.notice.value)
    }
}
