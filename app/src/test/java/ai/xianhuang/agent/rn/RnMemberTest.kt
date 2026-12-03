package ai.xianhuang.agent.rn

import ai.xianhuang.agent.ui.biz.BizNavigator
import ai.xianhuang.agent.ui.biz.BizPage
import ai.xianhuang.agent.ui.biz.BizRnNavigator
import ai.xianhuang.agent.ui.biz.BizTab
import ai.xianhuang.agent.ui.biz.TipKind
import ai.xianhuang.agent.core.biz.MediaPurpose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** T5「我的」与会员的 RN 接线:详情页映射、上传只认自己缓存里的图、推荐行动转给宿主。 */
class RnMemberTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun membershipStaysMountedWhileInStack() {
        val me = BizPage.Tab(BizTab.Me)
        assertEquals(true, RnMePages.keepMembership(listOf(me, BizPage.Membership)))
        assertEquals(true, RnMePages.keepMembership(listOf(me, BizPage.Membership, BizPage.Badge("DINING_RADAR"))))
        assertEquals(false, RnMePages.keepMembership(listOf(me, BizPage.Membership, BizPage.BadgeWear)))
        assertEquals(false, RnMePages.keepMembership(listOf(me, BizPage.Membership, BizPage.Contributions("POINTS"))))
        assertEquals(false, RnMePages.keepMembership(listOf(me, BizPage.Membership, BizPage.Badge("DINING_RADAR"), BizPage.Tips)))
        assertEquals(false, RnMePages.keepMembership(listOf(me, BizPage.Badge("DINING_RADAR"))))
        assertEquals(false, RnMePages.keepMembership(listOf(me)))
    }

    @Test fun mePagesMapToRnNamesAndProps() {
        assertEquals(RnMePages.Target("XhEditProfile"), RnMePages.of(BizPage.EditProfile))
        assertEquals(RnMePages.Target("XhFavorites"), RnMePages.of(BizPage.Favorites))
        assertEquals(RnMePages.Target("XhMembership"), RnMePages.of(BizPage.Membership))
        assertEquals(RnMePages.Target("XhBadge", mapOf("code" to "DINING_RADAR")), RnMePages.of(BizPage.Badge("DINING_RADAR")))
        assertEquals(RnMePages.Target("XhBadgeWear"), RnMePages.of(BizPage.BadgeWear))
        assertEquals(RnMePages.Target("XhContributions", mapOf("track" to null)), RnMePages.of(BizPage.Contributions()))
        assertEquals(RnMePages.Target("XhTips"), RnMePages.of(BizPage.Tips))
        assertEquals(RnMePages.Target("XhTip", mapOf("id" to "t1")), RnMePages.of(BizPage.Tip("t1")))
        assertEquals(
            RnMePages.Target("XhTipCompose", mapOf("kind" to "Photo", "resubmissionOfId" to "t1")),
            RnMePages.of(BizPage.TipCompose(TipKind.Photo, "t1")),
        )
        assertNull(RnMePages.of(BizPage.Inbox))
        assertNull(RnMePages.of(BizPage.User("a1")))
    }

    @Test fun uploadOnlyAcceptsOwnPicksAndTwoPurposes() {
        val root = tmp.newFolder("rn-picks")
        val good = File(root, "0f8fad5b-d9cb-469f-a165-70867728950e.jpg").apply { writeText("x") }
        assertEquals(good.canonicalPath, RnMember.fileOf(root, "file://${good.absolutePath}")?.canonicalPath)
        assertNull(RnMember.fileOf(root, good.absolutePath))
        assertNull(RnMember.fileOf(root, "file://${root.absolutePath}/../secret/0f8fad5b-d9cb-469f-a165-70867728950e.jpg"))
        assertNull(RnMember.fileOf(root, "file://${root.absolutePath}/notes.txt"))
        assertNull(RnMember.fileOf(root, "content://media/1"))
        assertEquals(MediaPurpose.AVATAR, RnMember.purpose("AVATAR"))
        assertEquals(MediaPurpose.PROFILE_COVER, RnMember.purpose("PROFILE_COVER"))
        assertEquals(MediaPurpose.SHOP_TIP_IMAGE, RnMember.purpose("SHOP_TIP_IMAGE"))
        assertNull(RnMember.purpose("IM_IMAGE"))
        assertEquals("""{"mediaId":"m1"}""", RnMember.okBody("m1"))
        assertEquals("""{"error":{"code":"RATE_LIMITED","message":"慢点"}}""", RnMember.errorBody("RATE_LIMITED", "慢点"))
    }

    @Test fun memberActionGoesToHost() {
        val nav = BizNavigator(listOf(BizPage.Tab(BizTab.Me), BizPage.Membership))
        val got = mutableListOf<String>()
        val rn = BizRnNavigator(nav, {}, {}, {}, {}, onConversationAt = { _, _ -> }, onMemberAction = { got += it })
        rn.memberAction("ShareRoutebook")
        assertEquals(listOf("ShareRoutebook"), got)
    }
}
