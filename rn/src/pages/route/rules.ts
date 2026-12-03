/**
 * 路线详情页的纯规则,逐条照 Compose:`RouteDetailScreen.kt` 里的 notice / coverOf / overviewTags / durationFromNodes /
 * mapSize / stopTags / requirementItems,和 `BizStates.kt` 里 `RouteDetailState` 的按钮判断(isOwnDraft、primaryAction、
 * canSeeMembers、canCancel、canReport、canDelete)。不依赖 React,单测直接跑(rn/__tests__/routeRules.test.ts)。
 */
import { MAP_MAX, MAP_MIN } from '../../api/bizApi';
import { isDraftRoute } from '../../api/models';
import type { RouteInfo, RouteItem } from '../../api/models';
import * as copy from '../../biz/copy';
import { legKms, routeKm } from '../discover/miniModels';

/** 路线地图卡的宽高比(后端默认 690×360)。 */
export const MAP_RATIO = 690 / 360;

/** 底部主按钮(同 Compose `RouteAction`)。 */
export type RouteAction =
  | 'Apply'
  | 'Withdraw'
  | 'SignIn'
  | 'Publish'
  | 'Manage'
  | 'Leave';

export const ROUTE_ACTION_LABEL: Record<RouteAction, string> = {
  Apply: '报名参加',
  Withdraw: '撤回报名',
  SignIn: '登录后报名',
  Publish: copy.PUBLISH_TO_XIANHUANG,
  Manage: '报名管理',
  Leave: '退出路线',
};

const nonBlank = (s: string | null | undefined): s is string =>
  s != null && s.trim() !== '';

/** 本人的草稿(DRAFT / SAVED,自己发起的)。 */
export function isOwnDraft(
  info: RouteInfo,
  myAccountId: string | null | undefined,
): boolean {
  const r = info.route;
  if (!isDraftRoute(r)) {
    return false;
  }
  const v = info.viewer;
  if (!v) {
    return false;
  }
  return (
    v.role === 'OWNER' ||
    (r.ownerId != null && r.ownerId === myAccountId) ||
    v.actions.includes('publish')
  );
}

/** 底部主按钮该是什么;没有可做的为 null。 */
export function primaryAction(
  info: RouteInfo,
  myAccountId: string | null | undefined,
): RouteAction | null {
  if (isOwnDraft(info, myAccountId)) {
    return 'Publish';
  }
  const v = info.viewer;
  if (!v) {
    return 'SignIn';
  }
  const a = v.actions;
  if (a.includes('apply')) {
    return 'Apply';
  }
  if (a.includes('withdraw') && v.applicationId != null) {
    return 'Withdraw';
  }
  if (a.includes('manage_applications')) {
    return 'Manage';
  }
  if (a.includes('leave')) {
    return 'Leave';
  }
  return null;
}

/** 能不能看成员名单:发起人(已发布)和成员。 */
export function canSeeMembers(info: RouteInfo): boolean {
  const a = info.viewer?.actions;
  return (
    a != null &&
    (a.includes('manage_applications') ||
      a.includes('leave') ||
      a.includes('cancel'))
  );
}

/** 发起人能不能取消招募。 */
export function canCancel(info: RouteInfo): boolean {
  return info.viewer?.actions.includes('cancel') === true;
}

/** 别人的已发布路线可以举报(登录了才行)。 */
export function canReport(
  info: RouteInfo,
  myAccountId: string | null | undefined,
): boolean {
  return (
    info.viewer != null &&
    !isDraftRoute(info.route) &&
    info.viewer.role !== 'OWNER' &&
    (info.route.ownerId == null || info.route.ownerId !== myAccountId)
  );
}

/** 草稿能不能删:本人草稿且后端给了 delete。 */
export function canDelete(
  info: RouteInfo,
  myAccountId: string | null | undefined,
): boolean {
  return (
    isOwnDraft(info, myAccountId) &&
    info.viewer?.actions.includes('delete') === true
  );
}

/** 底部按钮上方的状态行(设计稿「路线详情｜城市漫游」);只说真实状态,路人看路线时不提示。不需要时为 null。 */
export function notice(info: RouteInfo, draft: boolean): string | null {
  if (draft) {
    return '这是还没发布的草稿，只有你自己看得到';
  }
  if (info.viewer?.applicationStatus === 'PENDING') {
    return '你已申请参加，等待发起人同意';
  }
  return null;
}

/** 时间线上每站的角色:第一站起点、最后一站终点、中间途经;只有一站时是起点。 */
export function stopRole(
  index: number,
  total: number,
): '起点' | '途经' | '终点' {
  if (index === 0) {
    return '起点';
  }
  return index === total - 1 ? '终点' : '途经';
}

/** 「行程安排」右边:「全程距离：5.2km（5小时30分）」;距离、时长都没有为 null。 */
export function itineraryFacts(
  km: number | null,
  durationMin: number | null,
): string | null {
  const dist = km != null && km >= 0 ? routeKm(km) : null;
  const time =
    durationMin != null && durationMin > 0
      ? [
          Math.floor(durationMin / 60)
            ? `${Math.floor(durationMin / 60)}小时`
            : '',
          durationMin % 60 ? `${durationMin % 60}分` : '',
        ].join('')
      : null;
  if (dist == null && time == null) {
    return null;
  }
  if (dist == null) {
    return `全程约${time}`;
  }
  return `全程距离：${dist}${time ? `（${time}）` : ''}`;
}

/** 封面:路线封面,没有就用第一个有图的节点,再没有为 null(画品牌渐变)。 */
export function coverOf(r: RouteItem): string | null {
  return (
    r.coverUrl ?? r.nodes.find(n => nonBlank(n.coverUrl))?.coverUrl ?? null
  );
}

/**
 * 卡片封面的候选顺序:路线封面在前,失败或为空再用 [coverOf] 的地点兜底(第一个有图的地点);都没有为空数组(画品牌渐变)。
 * 交给 `useCoverChain` 逐个试。
 */
export function coverCandidates(r: RouteItem): string[] {
  const out: string[] = [];
  const own = nonBlank(r.coverUrl) ? r.coverUrl : null;
  const place = coverOf({ ...r, coverUrl: null });
  for (const u of [own, place]) {
    if (u != null && !out.includes(u)) {
      out.push(u);
    }
  }
  return out;
}

/** 概览卡上的标签:城市、日期(没有写未定日期)、状态,去重后最多 3 个。 */
export function overviewTags(r: RouteItem): string[] {
  // 同小程序 RouteDetailOverview:有路线标签就用路线标签,没有再用城市 / 日期 / 状态
  if (r.tags.length) {
    return r.tags.slice(0, 3);
  }
  const list = [
    nonBlank(r.cityName) ? r.cityName : null,
    nonBlank(r.date) ? r.date : copy.NO_DATE,
    copy.routeStatus(r.status, r.recruitmentStatus),
  ].filter((x): x is string => x != null);
  return [...new Set(list)].slice(0, 3);
}

/** 只认带时间的 ISO 时刻(同 Instant.parse);读不出为 null。 */
function instant(iso: string | null | undefined): number | null {
  if (!iso || !/T/.test(iso)) {
    return null;
  }
  const t = Date.parse(iso);
  return Number.isNaN(t) ? null : t;
}

/** 后端还没给汇总时按节点的开始时间和停留粗算(首节点开始到末节点结束)。 */
export function durationFromNodes(r: RouteItem): number | null {
  const first = instant(r.nodes[0]?.startAt);
  if (first == null) {
    return null;
  }
  const lastNode = r.nodes[r.nodes.length - 1]!;
  const last = instant(lastNode.startAt);
  if (last == null) {
    return null;
  }
  const min = Math.trunc((last - first) / 60000) + (lastNode.durationMin ?? 0);
  return min > 0 ? min : null;
}

/** 有坐标的节点数。 */
export function pointCount(r: RouteItem): number {
  return r.nodes.filter(n => n.lat != null && n.lng != null).length;
}

/** 卡片的像素宽高 → 请求尺寸:后端只收 200–1024,超出按比例缩到长边 1024。 */
export function mapSize(
  widthPx: number,
  heightPx: number,
  max: number = MAP_MAX,
  min: number = MAP_MIN,
): [number, number] {
  if (widthPx <= 0 || heightPx <= 0) {
    return [690, 360];
  }
  const scale = Math.min(1, max / Math.max(widthPx, heightPx));
  const clamp = (v: number) => Math.min(max, Math.max(min, Math.round(v)));
  return [clamp(widthPx * scale), clamp(heightPx * scale)];
}

/** 节点类型的两个小标签(同小程序 routeStopTags)。 */
export function stopTags(type: string | null | undefined): [string, string] {
  switch (type?.toUpperCase()) {
    case 'SHOP':
      return ['门店', '美食'];
    case 'SCENIC':
      return ['景点', '游览'];
    case 'HOTEL':
      return ['酒店', '住宿'];
    case 'TRANSFER':
      return ['交通', '换乘'];
    case 'CUSTOM':
      return ['地点', '自选'];
    default:
      return ['路线', '推荐'];
  }
}

/** 参与要求的格子:只放后端给了的(人数、审核方式、报名截止、名额);草稿还没定这些,不放。 */
export function requirementItems(r: RouteItem, draft: boolean): string[] {
  if (draft) {
    return [];
  }
  const published = r.status === 'PUBLISHED';
  const deadline = copy.dateTime(r.applyDeadlineAt);
  return [
    r.maxParticipants != null ? `${r.maxParticipants}人同行` : null,
    published ? (r.requiresApproval ? '需发起人审核' : '报名即加入') : null,
    deadline != null ? `${deadline} 截止` : null,
    published ? copy.seats(r) : null,
  ].filter((x): x is string => x != null);
}

/** 后端 viewer.actions 里有没有这一项(没登录为 false)。 */
export function can(info: RouteInfo, action: string): boolean {
  return info.viewer?.actions.includes(action) === true;
}

/** 「私信发起人」:后端给了 message_owner(报名中 / 成员),且有发起人 id。 */
export function canMessageOwner(info: RouteInfo): boolean {
  return can(info, 'message_owner') && info.route.ownerId != null;
}

/** 集合说明这一块要不要显示:有内容(只发给发起人与成员),或能改(发起人,还没写)。 */
export function showMeetingNote(info: RouteInfo): boolean {
  return nonBlank(info.route.meetingNote) || can(info, 'edit_meeting_note');
}

/** 是不是代买拼单路线。 */
export function isSplit(r: RouteItem): boolean {
  return r.costMode === 'ORGANIZER_PAYS';
}

/** 拼单卡上的几行:金额、进度、状态。各自付为空。 */
export function splitLines(r: RouteItem): string[] {
  if (!isSplit(r)) {
    return [];
  }
  return [
    copy.splitPrice(r),
    copy.splitProgress(r),
    copy.splitStatus(r.splitStatus),
  ].filter((x): x is string => x != null);
}

/** 时间线上这一站的付款说明:代买路线里代买的站「发起人代买」,没勾的「到店各自付」;各自付的路线不写。 */
export function stopPayNote(
  r: RouteItem,
  n: { prepaid: boolean },
): string | null {
  if (!isSplit(r)) {
    return null;
  }
  return n.prepaid ? '发起人代买' : copy.PAY_AT_SHOP;
}

/** 自定义地点(库外的店):显示地址,不能点进店铺页。库内的店铺 / 景点 / 酒店可点。 */
export function stopTarget(n: {
  type: string | null;
  placeId: string | null;
}): string | null {
  if (n.placeId == null || n.type?.toUpperCase() === 'CUSTOM') {
    return null;
  }
  switch (n.type?.toUpperCase()) {
    case 'SHOP':
      return `shop|${n.placeId}`;
    case 'SCENIC':
      return `spot|Scenic|${n.placeId}`;
    case 'HOTEL':
      return `spot|Hotel|${n.placeId}`;
    default:
      return null;
  }
}

/**
 * 点一个站点(地图点位或行程列表)时进哪个页面,同小程序路线详情 `showNode`:库内景点、酒店进详情页;
 * 店铺和自定义地点不跳页,返回 null,由详情页在当前页弹站点详情卡。
 */
export function stopPage(n: {
  type: string | null;
  placeId: string | null;
}): string | null {
  const t = stopTarget(n);
  return t != null && !t.startsWith('shop|') ? t : null;
}

/** 报名按钮:有价格时同小程序写「¥88 报名」,免费或没价格写「报名参加」。 */
export function applyLabel(r: RouteItem): string {
  const p = r.displayPrice;
  if (!p || p.max <= 0) {
    return ROUTE_ACTION_LABEL.Apply;
  }
  const money = (c: number) => (c / 100).toFixed(c % 100 ? 2 : 0);
  return `¥${money(p.min)}${p.min === p.max ? '' : `–${money(p.max)}`} 报名`;
}

/** 地图卡下面的一行(同功能网址「路线地图」):共几站、总距离、最长一段;没坐标的部分不写。 */
export function mapFacts(r: RouteItem): string[] {
  const legs = legKms(r.nodes);
  const total =
    r.distanceKm ?? (legs.length ? legs.reduce((a, b) => a + b, 0) : null);
  const longest = legs.length ? Math.max(...legs) : null;
  return [
    r.nodes.length ? `共${r.nodes.length}站` : null,
    total != null ? `全程约${routeKm(total)}` : null,
    longest != null && legs.length > 1 ? `最长一段约${routeKm(longest)}` : null,
  ].filter((x): x is string => x != null);
}
