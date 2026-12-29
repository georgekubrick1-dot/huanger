/**
 * huanger 的路线、店铺数据 → 小程序卡片(`ui/miniCards`)要的字段。路线照搭子广场 `pages/route-square` 用的
 * `components/home-route-card/model.ts`(`homeRouteCardModel`)和 `utils/route-distance`;店铺照店铺页 `pages/shops`
 * 用的 `components/treasure-shop-card` → `shop-summary-card/model.ts`;
 * 后端没有的字段(路线价格、标签、发起人昵称头像)按小程序自己的兜底文字画,不编造。
 */
import { price, recruitment, shanghai } from '../../biz/copy';
import type { RouteItem, RouteNodeItem, ShopItem, SpotItem } from '../../api';
import type { MiniRoute } from '../../ui/miniCards';
import { decorativeSocial } from '../../ui/TreasureShopCard';
import type { TreasureShop } from '../../ui/TreasureShopCard';

const pad2 = (n: number) => String(n).padStart(2, '0');

/** 小程序 `formatRouteDistance`:不到 1 公里写米,否则一位小数公里;没有为「距离待确认」。 */
export function routeKm(km: number | null): string {
  if (km == null || !Number.isFinite(km) || km < 0) {
    return '距离待确认';
  }
  return km < 1 ? `${Math.round(km * 1000)}m` : `${Math.round(km * 10) / 10}km`;
}

/** 相邻两个带坐标站点之间的直线距离(公里),按顺序;少于两个带坐标的站点为空。 */
export function legKms(nodes: readonly RouteNodeItem[]): number[] {
  const pts = nodes.filter(
    n => n.lat != null && n.lng != null,
  ) as (RouteNodeItem & { lat: number; lng: number })[];
  const rad = (d: number) => (d * Math.PI) / 180;
  const out: number[] = [];
  for (let i = 1; i < pts.length; i++) {
    const a = pts[i - 1]!;
    const b = pts[i]!;
    const dLat = rad(b.lat - a.lat);
    const dLng = rad(b.lng - a.lng);
    const h =
      Math.sin(dLat / 2) ** 2 +
      Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(dLng / 2) ** 2;
    out.push(2 * 6371 * Math.asin(Math.min(1, Math.sqrt(h))));
  }
  return out;
}

/** 相邻站点直线距离之和(公里);少于两个带坐标的站点为 null。 */
export function nodesKm(nodes: readonly RouteNodeItem[]): number | null {
  const legs = legKms(nodes);
  return legs.length ? legs.reduce((a, b) => a + b, 0) : null;
}

/** 小程序 `routeDuration`:出发到预计结束的小时数(一位小数);缺一个为「时长待定」。 */
export function routeHours(
  r: Pick<RouteItem, 'departureAt' | 'estimatedEndAt'>,
): string {
  const s = r.departureAt ? Date.parse(r.departureAt) : NaN;
  const e = r.estimatedEndAt ? Date.parse(r.estimatedEndAt) : NaN;
  if (Number.isNaN(s) || Number.isNaN(e) || e <= s) {
    return '时长待定';
  }
  const h = Math.round(((e - s) / 3600000) * 10) / 10;
  return `${h}小时`;
}

/**
 * 成团状态:有人数上限时照小程序(差 1 人「还差 1 人成行」、差更多「招募中」、满了「已成团，等待出发」);
 * huanger 的路线可以不限人数,这时用招募状态(招募中 / 已满员 / 已截止)。
 */
export function groupLabel(r: RouteItem): string {
  if (r.maxParticipants == null || r.maxParticipants <= 0) {
    return recruitment(r.recruitmentStatus) ?? '招募中';
  }
  const left = r.maxParticipants - Math.min(r.maxParticipants, r.memberCount);
  return left === 1
    ? '还差 1 人成行'
    : left > 1
    ? '招募中'
    : '已成团，等待出发';
}

/** 第一个有图的地点(同 route/rules.coverOf 的地点兜底;这里不 import rules,避免两个模块互相引用)。 */
function placeCover(r: RouteItem): string | null {
  return (
    r.nodes.find(n => n.coverUrl != null && n.coverUrl.trim() !== '')
      ?.coverUrl ?? null
  );
}

export function miniRoute(r: RouteItem): MiniRoute {
  const t = shanghai(r.departureAt);
  const size =
    r.maxParticipants != null && r.maxParticipants > 0 ? r.maxParticipants : 0;
  const members = Math.max(0, r.memberCount);
  return {
    id: r.id,
    title: r.title || '未命名路线',
    coverUrl: r.coverUrl,
    placeCoverUrl: placeCover(r),
    city: r.cityName || r.meetingName || r.nodes[0]?.title || '路线地点待定',
    tags: r.tags.slice(0, 3),
    groupLabel: groupLabel(r),
    memberCount: size ? Math.min(size, members) : members,
    groupSize: size,
    memberSlots: Math.min(3, members),
    memberAvatarUrls: r.memberAvatarUrls,
    vacancy: size === 0 || members < size,
    departureDate: t ? `${t.month}月${t.day}日` : '时间待定',
    departureTime: t ? `${pad2(t.hour)}:${pad2(t.minute)}` : '',
    distanceLabel: routeKm(r.distanceKm ?? nodesKm(r.nodes)),
    durationLabel: routeHours(r),
    authorName: r.hostName || '路线发起人',
    authorAvatarUrl: r.hostAvatarUrl,
    // 没有价格时整块不显示(用户拍板,不写「价格待确认」)
    priceLabel: routePriceLabel(r.displayPrice),
  };
}

/** 照小程序 routeDisplayPriceLabel:¥x/人、区间 ¥a–b/人、上限为 0 写「免费」;没价格 null。 */
export function routePriceLabel(p: RouteItem['displayPrice']): string | null {
  if (!p || p.min < 0 || p.max < p.min) {
    return null;
  }
  if (p.max === 0) {
    return '免费';
  }
  const money = (c: number) => (c / 100).toFixed(c % 100 ? 2 : 0);
  return `¥${money(p.min)}${p.min === p.max ? '' : `–${money(p.max)}`}/人`;
}

/**
 * 店铺卡字段,照小程序店铺页 `treasure-shop-card` → `shopSummaryCardModel(item, 'standard')`:
 * 标签 = 分类 + 特点(去重,最多 3 个);位置行 = 地址,没有用区,再没有「地址待更新」;人均拆成 ¥ / 人;
 * 推荐官 / 体验官是装饰人数(`decorativeSocial`)。
 * (原来位置行用的是「类别 · 商圈 · 距离」,和小程序不同。)
 */
export function miniShop(s: ShopItem): TreasureShop {
  const tags: string[] = [];
  for (const t of [s.category, ...s.features]) {
    const v = t?.trim();
    if (v && !tags.includes(v)) {
      tags.push(v);
    }
  }
  return {
    id: s.id,
    title: s.name,
    coverUrl: s.coverUrl,
    tags: tags.slice(0, 3),
    address: s.address?.trim() || s.district?.trim() || '地址待更新',
    priceAmount: price(s.avgPrice),
    // 推荐官 / 体验官:装饰人数(仿小程序),接口没有真实数据
    ...decorativeSocial(s.id),
  };
}

/**
 * 地点服务的景区类别是英文枚举(scenic_search category),卡片上换成中文;没列出的英文值(other 等)不显示。
 * 取自 zhouxinyu 的打卡点分支(2860c2453)。
 */
const SCENIC_CATEGORY: Readonly<Record<string, string>> = {
  park: '公园',
  nature: '自然风光',
  museum: '博物馆',
  temple: '寺庙',
  building: '建筑',
  landmark: '地标',
  street: '街区',
  theme_park: '主题乐园',
};

export function scenicCategory(c: string | null): string | null {
  const v = c?.trim();
  if (!v) {
    return null;
  }
  return SCENIC_CATEGORY[v] ?? (/^[a-z_]+$/.test(v) ? null : v);
}

/**
 * 宝藏机位卡字段(先用服务器的景区数据),外观同宝藏店铺卡:标签 = 景区等级 + 中文类别 + 免费(去重,最多 3 个);
 * 位置行 = 地址,没有用区,再没有「地址待更新」;景区没有人均,不画价格行;
 * 推荐官 / 体验官的装饰人数不给机位编,没有真实数据这一行不画。
 */
export function miniSpot(s: SpotItem): TreasureShop {
  const tags: string[] = [];
  for (const t of [
    s.level,
    scenicCategory(s.category),
    s.isFree ? '免费' : null,
  ]) {
    const v = t?.trim();
    if (v && !tags.includes(v)) {
      tags.push(v);
    }
  }
  return {
    id: s.id,
    title: s.name,
    coverUrl: s.coverUrl,
    tags: tags.slice(0, 3),
    address: s.address?.trim() || s.district?.trim() || '地址待更新',
    priceAmount: null,
    recommenders: null,
    experiencers: null,
  };
}
