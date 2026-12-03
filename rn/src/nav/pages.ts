/**
 * 业务页的地址:和 Compose 的 `BizPage.encode`(app/.../ui/biz/BizNav.kt)一一对应的那一行字。
 * 交给 `nav.open(...)` 后由宿主决定画 Compose 页还是(开关打开、已迁移时)RN 页,页面不用管目标是哪种实现。
 * 编码规则以 Kotlin 为准,两边要一起改;认不出的行宿主会忽略(并打日志)。
 */
import type { FollowKind, SpotType, TipKind } from '../api/models';

export type BizTab = 'Discover' | 'Plan' | 'Huanger' | 'Friends' | 'Me';

/** 页面地址(BizPage 的编码)。 */
export const bizPage = {
  tab: (t: BizTab) => `tab|${t}`,
  shop: (id: string) => `shop|${id}`,
  spot: (type: SpotType, id: string) => `spot|${type}|${id}`,
  spots: (type: SpotType) => `spots|${type}`,
  curation: (listId: string, title?: string | null) =>
    `curation|${listId}|${title ?? ''}`,
  curations: (city?: string | null) => `curations|${city ?? ''}`,
  route: (id: string) => `route|${id}`,
  routePublish: (id: string) => `rpublish|${id}`,
  routeApplications: (id: string) => `rapps|${id}`,
  routeMembers: (id: string) => `rmembers|${id}`,
  user: (accountId: string) => `user|${accountId}`,
  follows: (accountId: string, kind: FollowKind) =>
    `follows|${accountId}|${kind}`,
  conversation: (id: string) => `conv|${id}`,
  directWith: (peerAccountId: string) => `direct|${peerAccountId}`,
  inbox: () => 'inbox',
  /** 安排页「重复的」(旧名 schedules,宿主换成安排页)。 */
  schedules: () => 'schedules',
  editProfile: () => 'edit',
  favorites: () => 'favorites',
  /** 粉丝旁「路线」入口：本人全部路线，含草稿和私人路线。 */
  myRoutes: () => 'rn|XhMyRoutes|{}',
  membership: () => 'membership',
  badge: (code: string) => `badge|${code}`,
  badgeWear: () => 'wear',
  contributions: (track?: string | null) => `units|${track ?? ''}`,
  tips: () => 'tips',
  /** 我的报料记录:纯 RN 页,走通用 `rn|组件|属性`(BizPage.Rn),Compose 那边没有对应页。 */
  tipRecords: () => 'rn|XhTipRecords|{}',
  /** 个人主页路线区「查看更多」:某人发布的全部公开路线,纯 RN 页(BizPage.Rn)。 */
  userRoutes: (accountId: string, title: string) =>
    `rn|XhUserRoutes|${JSON.stringify({ accountId, title })}`,
  tip: (id: string) => `tip|${id}`,
  tipCompose: (kind: TipKind, resubmissionOfId?: string | null) =>
    `tipnew|${kind}|${resubmissionOfId ?? ''}`,
  /** 「闲晃有新版本」:宿主拉起版本更新浮层,不是一张页面(BizPage.Release,0.6.17)。 */
  release: (versionName: string) => `release|${versionName}`,
} as const;

/** 精选榜单接口城市必填;发现页没选城市时用它(同 BizPage.DEFAULT_CITY)。 */
export const DEFAULT_CITY = 'wuhan';

/**
 * 消息盒子条目点开去哪(同 core `BizDestination.ofInbox` + App `BizApiPages.page`);不跳转为 null。
 */
export function inboxTarget(
  targetType: string | null | undefined,
  targetId: string | null | undefined,
): string | null {
  const t = targetType?.toUpperCase();
  const id = targetId ?? null;
  switch (t) {
    case 'ROUTE':
    case 'ROUTE_APPLICATION':
      return id ? bizPage.route(id) : null;
    case 'IM_CONVERSATION':
    case 'CONVERSATION':
      return id ? bizPage.conversation(id) : null;
    case 'SHOP':
      return id ? bizPage.shop(id) : null;
    case 'SCENIC':
      return id ? bizPage.spot('Scenic', id) : null;
    case 'HOTEL':
      return id ? bizPage.spot('Hotel', id) : null;
    case 'USER':
    case 'ACCOUNT':
      return id ? bizPage.user(id) : null;
    case 'TIP':
      return id ? bizPage.tip(id) : null;
    case 'MEMBERSHIP':
      return bizPage.membership();
    case 'APP_RELEASE':
      return id && id.trim() !== '' ? bizPage.release(id) : null;
    default:
      return null;
  }
}

/** 收藏项点开去哪(同 `BizDestination.ofFavorite`)。 */
export function favoriteTarget(type: string, id: string): string {
  switch (type) {
    case 'SCENIC':
      return bizPage.spot('Scenic', id);
    case 'HOTEL':
      return bizPage.spot('Hotel', id);
    case 'ROUTE':
      return bizPage.route(id);
    default:
      return bizPage.shop(id);
  }
}
