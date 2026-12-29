import type { ComponentType } from 'react';
import { MePage } from './me/MePage';
import { EditProfilePage } from './me/EditProfilePage';
import { FavoritesPage } from './me/FavoritesPage';
import { MyRoutesPage } from './me/MyRoutesPage';
import { PersonaPage } from './me/PersonaPage';
import { MembershipPage } from './membership/MembershipPage';
import { BadgePage } from './membership/BadgePage';
import { BadgeWearPage } from './membership/BadgeWearPage';
import { ContributionsPage } from './membership/ContributionsPage';
import { TipDetailPage, TipRecordsPage, TipsPage } from './membership/TipsPage';
import { TipComposePage } from './membership/TipComposePage';
import { GalleryPage } from './gallery/GalleryPage';
import { PlanPage } from './plan/PlanPage';
import { FriendsPage, InboxPage } from './friends/FriendsPage';
import { UserPage } from './people/UserPage';
import { FollowsPage } from './people/FollowsPage';
import { UserRoutesPage } from './people/UserRoutesPage';
import { DiscoverPage } from './discover/DiscoverPage';
import { ShopDetailPage } from './details/ShopDetailPage';
import {
  CurationPage,
  CurationsPage,
  SpotDetailPage,
  SpotsPage,
} from './details/PlacePages';
import { RouteDetailPage } from './route/RouteDetailPage';
import { RoutePublishPage } from './routeManage/RoutePublishPage';
import {
  RouteApplicationsPage,
  RouteMembersPage,
} from './routeManage/RouteManagePages';
import { CampaignPage } from './campaign/CampaignPage';
import { CampaignGuidePage } from './campaign/CampaignGuidePage';
import { CampaignRulesPage } from './campaign/CampaignRulesPage';

/**
 * RN 业务页登记处:名字 → 组件。名字就是原生侧 RnPage(name, props) 用的 moduleName,
 * 新增一页在这里加一行(见 docs/dev/rn.md「怎么新增页面」)。名字一经发布不改。
 */
export const pages: Record<string, ComponentType<any>> = {
  /** 我的 Tab(T5)。 */
  XhMe: MePage,
  /**
   * 我的、会员、情报站的详情页(T5),原生 `RnMePages` 按 BizPage 换过来:编辑资料、收藏、会员中心、勋章 {code}、
   * 管理佩戴、贡献记录 {track}、情报站、投稿 {id}、写投稿 {kind, resubmissionOfId}。
   */
  XhEditProfile: EditProfilePage,
  XhFavorites: FavoritesPage,
  XhMyRoutes: MyRoutesPage,
  /** 创建AI形象(「我的」顶栏进来,纯 RN,`nav.openRn('XhPersona')`)。 */
  XhPersona: PersonaPage,
  XhMembership: MembershipPage,
  XhBadge: BadgePage,
  XhBadgeWear: BadgeWearPage,
  XhContributions: ContributionsPage,
  XhTips: TipsPage,
  XhTipRecords: TipRecordsPage,
  XhTip: TipDetailPage,
  XhTipCompose: TipComposePage,
  /** 发现 Tab(T4)。 */
  XhDiscover: DiscoverPage,
  /** 晃友 Tab(T6);消息盒子单独打开(通知点进来)。 */
  XhFriends: FriendsPage,
  XhInbox: InboxPage,
  /** 用户主页 props {accountId};关注 / 粉丝 / 晃友列表 props {accountId, kind}(T6)。 */
  XhUser: UserPage,
  XhFollows: FollowsPage,
  /** 个人主页路线「查看更多」props {accountId, title}(纯 RN,`rn|XhUserRoutes|…`)。 */
  XhUserRoutes: UserRoutesPage,
  /** 安排 Tab(T7):props {view: 'Timeline' | 'Repeating', seq}。 */
  XhPlan: PlanPage,
  /** 组件画廊(开发者选项里进,深浅色截图验收)。 */
  XhGallery: GalleryPage,
  /**
   * 业务详情页(T8),原生 `RnDetailPages` 按 BizPage 换过来:店铺 {id}、景区 / 酒店 {type, id}、景区与酒店列表 {type}、
   * 精选榜单 {city}、榜单店铺 {listId, title}、路线详情 {id}、发布 {id}、报名管理 {id}、成员 {id}。
   */
  XhShopDetail: ShopDetailPage,
  XhSpotDetail: SpotDetailPage,
  XhSpots: SpotsPage,
  XhCurations: CurationsPage,
  XhCuration: CurationPage,
  XhRouteDetail: RouteDetailPage,
  XhRoutePublish: RoutePublishPage,
  XhRouteApplications: RouteApplicationsPage,
  XhRouteMembers: RouteMembersPage,
  /** AI Phone Use 大赛活动页(侧栏大赛入口进来,`BizPage.Rn("XhCampaign")`):四张榜、报名浮层。 */
  XhCampaign: CampaignPage,
  /** 大赛保姆攻略(报过名后活动页底部「保姆攻略」点进来,`nav.openRn('XhCampaignGuide')`)。 */
  XhCampaignGuide: CampaignGuidePage,
  /** 大赛详细规则(活动页「详细规则」、报名浮层「赛事公告」点进来,`nav.openRn('XhCampaignRules')`):参赛公告全文。 */
  XhCampaignRules: CampaignRulesPage,
};
