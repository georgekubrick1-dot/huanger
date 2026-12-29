package ai.xianhuang.agent.account

import ai.xianhuang.agent.ui.biz.BizPage
import ai.xianhuang.agent.ui.biz.BizTab

/** Only page kinds cross the analytics boundary; never serialize navigation parameters. */
internal enum class BizTelemetryPage(val wire: String) {
    Discover("discover"), Plan("plan"), Friends("friends"), Me("me"), Shop("shop"), Spot("spot"), Spots("spots"),
    Curation("curation"), Curations("curations"), Route("route"), RoutePublish("route_publish"),
    RouteApplications("route_applications"), RouteMembers("route_members"), User("user"), Follows("follows"),
    Conversation("conversation"), Inbox("inbox"), EditProfile("edit_profile"), Favorites("favorites"),
    Membership("membership"), Badge("badge"), BadgeWear("badge_wear"), Contributions("contributions"),
    Tips("tips"), Tip("tip"), TipCompose("tip_compose"), TipRecords("tip_records"), Persona("persona"),
    MyRoutes("my_routes"), UserRoutes("user_routes"), Campaign("campaign"), CampaignGuide("campaign_guide"), CampaignRules("campaign_rules");

    companion object {
        fun of(page: BizPage?): BizTelemetryPage? = when (page) {
            is BizPage.Tab -> when (page.tab) {
                BizTab.Discover -> Discover
                BizTab.Plan -> Plan
                BizTab.Friends -> Friends
                BizTab.Me -> Me
                BizTab.Huanger -> null
            }
            is BizPage.Shop -> Shop
            is BizPage.Spot -> Spot
            is BizPage.Spots -> Spots
            is BizPage.Curation -> Curation
            is BizPage.Curations -> Curations
            is BizPage.Route -> Route
            is BizPage.RoutePublish -> RoutePublish
            is BizPage.RouteApplications -> RouteApplications
            is BizPage.RouteMembers -> RouteMembers
            is BizPage.User -> User
            is BizPage.Follows -> Follows
            is BizPage.Conversation -> Conversation
            BizPage.Inbox -> Inbox
            BizPage.EditProfile -> EditProfile
            BizPage.Favorites -> Favorites
            BizPage.Membership -> Membership
            is BizPage.Badge -> Badge
            BizPage.BadgeWear -> BadgeWear
            is BizPage.Contributions -> Contributions
            BizPage.Tips -> Tips
            is BizPage.Tip -> Tip
            is BizPage.TipCompose -> TipCompose
            is BizPage.Rn -> when (page.component) {
                "XhPersona" -> Persona
                "XhMyRoutes" -> MyRoutes
                "XhUserRoutes" -> UserRoutes
                "XhTipRecords" -> TipRecords
                "XhCampaign" -> Campaign
                "XhCampaignGuide" -> CampaignGuide
                "XhCampaignRules" -> CampaignRules
                else -> null
            }
            is BizPage.DirectWith, BizPage.Schedules, is BizPage.Release, null -> null
        }
    }
}
