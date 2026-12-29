/**
 * 业务页要的全部接口,照 Compose 的 `BizPages`(app/.../ui/biz/BizModels.kt)和它的实现 `BizApiPages`(BizApiPages.kt),
 * 路径与参数照 core 的 `BizApi`(core/.../biz/BizApi.kt)。返回页面模型(./models.ts),失败抛 BizError。
 *
 * 这一层没有的(要原生能力,桥上还没有,页面子任务需要时先扩桥,见 docs/dev/rn.md):
 *  - 上传图片(头像、投稿图片):要二进制直传 OSS;
 *  - 定位(「离我最近」、投稿位置);
 *  - 私聊的实时消息(ChatRepository / JuggleIM)和对话里的工具卡片。
 */
import {
  api,
  lim,
  newIdempotencyKey,
  seg,
  withQuery,
  DEFAULT_LIMIT,
} from './client';
import type { SendOptions } from './client';
import { BizError, asBizError, badResponse, errorOf } from './errors';
import { levelLabel, normalizeLevelText } from '../biz/levelLabel';
import { host } from '../bridge/host';
import type { Page } from './paging';
import { PLACE_SORTS, tipKindOf, tipWire } from './models';
import type {
  MapLine,
  MapLineMode,
  PersonaInfo,
  PersonaItem,
  PersonaMode,
  PersonaStatus,
  ApplicationItem,
  ConversationItem,
  CurationItem,
  DealItem,
  FavoriteItem,
  FavoriteType,
  FollowKind,
  CheckinKind,
  CheckinSpot,
  City,
  GeoPoint,
  InboxEntry,
  MemberItem,
  MembershipInfo,
  MessageItem,
  PlaceSort,
  PublishForm,
  RegionNode,
  ReportReason,
  RouteInfo,
  RouteItem,
  RouteSort,
  RouteMapInfo,
  RouteOrderItem,
  RouteSplitInfo,
  SettlementItem,
  SplitStatus,
  ShopInfo,
  ShopItem,
  ShopMenu,
  SpotInfo,
  SpotItem,
  SpotType,
  TipDetails,
  TipItem,
  TipPlace,
  TipVideoSession,
  TipVideoState,
  TipKind,
  TipOptionsInfo,
  TipSubmission,
  TrackInfo,
  TripItem,
  UnitItem,
  UserInfo,
  UserRegion,
  UserItem,
} from './models';
import { inboxTarget } from '../nav/pages';
import type * as W from './wire';

export const ME = 'me';

// ---------- 转换(同 BizApiPages.Adapter 里的私有函数) ----------

/** 后端子段的 vehicle(或整段的 mode)→ 地图线型,同小程序 routePolylineStyle 的 legendKey。 */
const LINE_MODE: Record<string, MapLineMode> = {
  walk: 'walking',
  bus: 'transit',
  transit: 'transit',
  railway: 'subway',
  subway: 'subway',
  ride: 'bicycling',
  drive: 'driving',
};

const lngLats = (p: number[][] | undefined): Array<[number, number]> =>
  (p ?? [])
    .filter(
      x => x.length >= 2 && Number.isFinite(x[0]) && Number.isFinite(x[1]),
    )
    .map(x => [x[0]!, x[1]!]);

/**
 * `/map` 的 legs 拆成地图上一段段线:新后端每段带 sections(公交拆步行接驳 / 公交 / 地铁),
 * 旧后端只有整条 path 时当成一段公交线,至少画得出来。不足两个点的段不要。
 */
export function mapLines(m: W.WireRouteMap): MapLine[] {
  const out: MapLine[] = [];
  for (const leg of m.legs ?? []) {
    const parts = leg.sections?.length
      ? leg.sections
      : [{ vehicle: leg.mode, line: null, path: leg.path }];
    for (const x of parts) {
      const path = lngLats(x.path);
      if (path.length >= 2) {
        out.push({
          mode: LINE_MODE[x.vehicle ?? ''] ?? 'transit',
          line: x.line ?? null,
          path,
        });
      }
    }
  }
  if (out.length === 0) {
    const path = lngLats(m.path ?? undefined);
    if (path.length >= 2) {
      out.push({ mode: 'transit', line: null, path });
    }
  }
  return out;
}

const str = (v: string | null | undefined): string | null =>
  v == null ? null : v;
const blankToNull = (v: string | null | undefined): string | null =>
  v == null || v.trim() === '' ? null : v;
const num = (v: number | null | undefined): number | null =>
  typeof v === 'number' && Number.isFinite(v) ? v : null;

function page<A, B>(w: W.WirePage<A>, map: (a: A) => B): Page<B> {
  return { items: (w.items ?? []).map(map), nextCursor: w.nextCursor ?? null };
}

export function shopOf(s: W.WireShopSummary): ShopItem {
  return {
    id: s.id ?? '',
    name: s.name ?? '',
    category: str(s.category),
    district: str(s.district),
    businessArea: str(s.businessArea),
    address: str(s.address),
    distanceM: num(s.distanceM),
    avgPrice: num(s.avgPrice),
    rating: num(s.rating),
    oneLiner: str(s.oneLiner),
    coverUrl: str(s.coverUrl),
    features: s.matchedFeatures ?? [],
    dealSummary: str(s.dealSummary),
    note: str(s.note),
  };
}

const wireSpot = (t: SpotType): W.WireSpotType =>
  t === 'Hotel' ? 'hotel' : 'scenic';
const spotTypeOf = (t: W.WireSpotType | null | undefined): SpotType | null =>
  t === 'hotel' ? 'Hotel' : t === 'scenic' ? 'Scenic' : null;

function spotOf(s: W.WireSpotSummary, fallback: SpotType): SpotItem {
  return {
    // 每项都带 type(scenic / hotel),以它为准
    type: spotTypeOf(s.type) ?? fallback,
    id: s.id ?? '',
    name: s.name ?? '',
    category: str(s.category ?? s.kind),
    level: str(s.level ?? s.brand),
    district: str(s.district ?? s.businessArea),
    address: str(s.address),
    rating: num(s.rating),
    distanceM: num(s.distanceM),
    coverUrl: str(s.coverUrl),
    isFree: s.isFree ?? null,
  };
}

function dealOf(d: W.WireDeal): DealItem {
  return {
    id: d.id ?? '',
    title: d.title ?? '',
    sellPrice: num(d.sellPrice),
    originalPrice: num(d.originalPrice),
    validity: str(d.validity),
    imageUrl: str(d.imageUrl),
    webUrl: str(d.webUrl),
    appUrl: str(d.appUrl),
  };
}

function geoOf(l: W.WireLatLng | null | undefined): GeoPoint | null {
  const lat = num(l?.lat);
  const lng = num(l?.lng);
  return lat != null && lng != null ? { lat, lng } : null;
}

/** 详情页列的点位种类与先后:先打卡,再看点,再拍照;入口、设施等不列。 */
const CHECKIN_ORDER: Readonly<Record<CheckinKind, number>> = {
  checkin: 0,
  sight: 1,
  photo: 2,
};

/** 详情接口的 spots[] → 打卡点:只留 checkin / photo / sight,按名称去重,先按种类再按接口顺序排。 */
export function checkinsOf(spots: W.WireSpotDetail['spots']): CheckinSpot[] {
  const seen = new Set<string>();
  const out: { c: CheckinSpot; sort: number }[] = [];
  (spots ?? []).forEach((p, sort) => {
    const name = p.name?.trim();
    const kind = p.kind?.trim() as CheckinKind | undefined;
    if (
      !name ||
      !kind ||
      !Object.prototype.hasOwnProperty.call(CHECKIN_ORDER, kind) ||
      seen.has(name)
    ) {
      return;
    }
    seen.add(name);
    out.push({
      c: {
        name,
        kind,
        location: geoOf(p.location),
        tip: blankToNull(p.tip?.trim()),
      },
      sort,
    });
  });
  return out
    .sort(
      (a, b) =>
        CHECKIN_ORDER[a.c.kind] - CHECKIN_ORDER[b.c.kind] || a.sort - b.sort,
    )
    .map(x => x.c);
}

export function routeOf(r: W.WireRouteView): RouteItem {
  const nodes = [...(r.nodes ?? [])].sort(
    (a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0),
  );
  return {
    id: r.id ?? '',
    title: r.title ?? '',
    cityName: blankToNull(r.cityName),
    date: str(r.date),
    description: str(r.description),
    status: blankToNull(r.status),
    recruitmentStatus: blankToNull(r.recruitmentStatus),
    meetingName: str(r.meeting?.name),
    maxParticipants: num(r.maxParticipants),
    plannedPartySize: num(r.plannedPartySize),
    memberCount: r.memberCount ?? 0,
    applyDeadlineAt: str(r.applyDeadlineAt),
    requiresApproval: r.requiresApproval ?? false,
    coverUrl: str(r.coverUrl),
    nodes: nodes.map(n => ({
      title: n.title ?? '',
      type: blankToNull(n.type),
      startAt: str(n.startAt),
      durationMin: num(n.durationMin),
      note: str(n.note),
      transportMode: str(n.transportMode),
      transportMin: num(n.transportMin),
      coverUrl: str(n.coverUrl),
      lat: num(n.lat),
      lng: num(n.lng),
      sortOrder: n.sortOrder ?? 0,
      placeId: blankToNull(n.placeId),
      address: blankToNull(n.address),
      hoursSource: blankToNull(n.hoursSource),
      prepaid: n.prepaid === true,
      deal:
        n.deal?.title == null || n.deal.title === ''
          ? null
          : {
              title: n.deal.title,
              price: num(n.deal.price),
              originalPrice: num(n.deal.originalPrice),
              webUrl: blankToNull(n.deal.pageTarget?.params?.webUrl),
              appUrl: blankToNull(n.deal.pageTarget?.params?.appUrl),
              paid: n.deal.paid === true,
            },
    })),
    ownerId: blankToNull(r.ownerId),
    departureAt: str(r.departureAt),
    estimatedEndAt: str(r.estimatedEndAt),
    requirements: str(r.requirements),
    publishedAt: str(r.publishedAt),
    meetingNote: blankToNull(r.meetingNote),
    costMode: r.costMode === 'ORGANIZER_PAYS' ? 'ORGANIZER_PAYS' : 'SELF_PAY',
    pricePerPersonCents: num(r.pricePerPersonCents),
    splitStatus: splitStatusOf(r.splitStatus),
    formedAt: str(r.formedAt),
    displayPrice: priceOf(r.displayPrice),
    hostName: blankToNull(r.host?.displayName),
    hostAvatarUrl: blankToNull(r.host?.avatarUrl),
    hostLevel: num(r.host?.level),
    tags: (r.routeTags ?? []).filter(t => t.trim() !== ''),
    distanceKm: num(r.transportDistanceKm),
    memberAvatarUrls: (r.memberAvatarUrls ?? []).filter(u => u !== ''),
  };
}

function priceOf(
  p: W.WireRouteView['displayPrice'],
): RouteItem['displayPrice'] {
  const min = num(p?.minAmountCents);
  const max = num(p?.maxAmountCents);
  return min === null && max === null
    ? null
    : { min: min ?? max ?? 0, max: max ?? min ?? 0 };
}

function splitStatusOf(s: string | null | undefined): SplitStatus | null {
  return s === 'COLLECTING' || s === 'FORMED' || s === 'FAILED' ? s : null;
}

function orderOf(o: W.WireRouteOrder): RouteOrderItem {
  return {
    orderNo: o.orderNo ?? '',
    nodeSortOrder: num(o.nodeSortOrder),
    dealName: o.dealName ?? '',
    quantity: o.quantity ?? 1,
    paidCents: o.paidCents ?? 0,
    status: o.status ?? 'PAID',
  };
}

function settlementOf(s: W.WireRouteSettlement): SettlementItem {
  return {
    accountId: s.accountId ?? '',
    displayName: s.displayName ?? '',
    amountCents: s.amountCents ?? 0,
    status: s.status ?? 'PENDING',
    claimedAt: str(s.claimedAt),
    confirmedAt: str(s.confirmedAt),
  };
}

const relationOf = (r: W.WireRelation | undefined) => ({
  following: r?.following ?? false,
  followedBy: r?.followedBy ?? false,
});

export function userCardOf(u: W.WireUserCard): UserItem {
  return {
    accountId: u.accountId ?? '',
    displayName: u.displayName ?? '',
    avatarUrl: str(u.avatarUrl),
    signature: str(u.signature),
    level: num(u.level),
    relation: relationOf(u.relation),
  };
}

export function regionOf(
  r: W.WireRegion | null | undefined,
): UserRegion | null {
  if (!r?.type) {
    return null;
  }
  const code = r.district?.code ?? r.city?.code ?? r.province?.code ?? null;
  return {
    type: r.type,
    code,
    cityName: r.city?.name ?? r.province?.name ?? null,
    countryName: str(r.countryName),
    text: r.text ?? (r.type === 'OVERSEAS' ? r.countryName || '海外' : ''),
  };
}

const regionNodeOf = (n: W.WireRegionNode): RegionNode => ({
  code: n[0],
  name: n[1],
  children: (n[2] ?? []).map(regionNodeOf),
});

export function userOf(u: W.WireUserProfile): UserInfo {
  return {
    accountId: u.accountId ?? '',
    displayName: u.displayName ?? '',
    avatarUrl: str(u.avatarUrl),
    coverUrl: str(u.coverUrl),
    signature: str(u.signature),
    tags: u.tags ?? [],
    gender: u.gender === 'MALE' || u.gender === 'FEMALE' ? u.gender : null,
    genderTagHidden: u.genderTagHidden === true,
    birthDecade: str(u.birthDecade),
    region: regionOf(u.region),
    level: num(u.level),
    featuredBadges: (u.featuredBadges ?? [])
      .filter(x => !!x.code)
      .map(x => ({ code: x.code ?? '', level: num(x.level) })),
    counts: {
      following: u.counts?.following ?? 0,
      followers: u.counts?.followers ?? 0,
      friends: u.counts?.friends ?? 0,
    },
    relation: relationOf(u.relation),
  };
}

function conversationOf(c: W.WireImConversation): ConversationItem {
  const title = c.title?.trim() ? c.title : c.peer?.displayName || '私聊';
  return {
    id: c.id ?? '',
    title,
    peerAccountId: str(c.peer?.accountId),
    avatarUrl: str(c.peer?.avatarUrl),
    preview: str(c.lastMessage?.text),
    lastAt: str(c.lastMessageAt),
    unread: c.unreadCount ?? 0,
    canSend: c.canSend ?? true,
  };
}

function messageOf(m: W.WireImMessage): MessageItem {
  return {
    id: str(m.id),
    clientMessageId: str(m.clientMessageId),
    senderAccountId: str(m.senderAccountId),
    sequence: m.sequence ?? 0,
    text: m.text ?? '',
    imageUrl: str(m.image?.url),
    imageMediaId: str(m.image?.mediaId),
    sentAt: str(m.sentAt),
    juggleMessageId: str(m.juggleMessageId),
  };
}

/** 后端的会员数据转成页面用的(同 BizApiPages.membershipInfo)。 */
export function membershipOf(m: W.WireMembership): MembershipInfo {
  const t = m.total ?? {};
  const total: TrackInfo = {
    code: 'TOTAL',
    name: '总等级',
    points: t.points ?? 0,
    level: t.level ?? 0,
    display: normalizeLevelText(t.display ?? levelLabel(t.level ?? 0)),
    nextGap: num(t.nextGap),
    active: true,
    thresholds: t.thresholds ?? [],
    maxLevelAt: str(t.maxLevelAt),
  };
  return {
    total,
    tracks: (m.tracks ?? []).map(x => ({
      code: x.code ?? '',
      name: trackName(x.code ?? '', x.name ?? ''),
      points: x.points ?? 0,
      level: x.level ?? 0,
      display: normalizeLevelText(x.display ?? levelLabel(x.level ?? 0)),
      nextGap: num(x.nextGap),
      active: x.active ?? false,
      thresholds: x.thresholds ?? [],
      maxLevelAt: str(x.maxLevelAt),
    })),
    certifications: (m.certifications ?? []).map(c => ({
      code: c.code ?? '',
      name: c.name ?? '',
    })),
    featured: m.featuredBadges ?? [],
    featuredManual: m.featuredMode === 'MANUAL',
    ruleVersion: num(m.ruleVersion),
  };
}

export function tipDetailsOf(
  o: Record<string, unknown> | undefined,
): TipDetails {
  const s = (k: string) =>
    typeof o?.[k] === 'string' ? (o[k] as string) : null;
  const i = (k: string) =>
    typeof o?.[k] === 'number' && Number.isInteger(o[k])
      ? (o[k] as number)
      : null;
  const codes = Array.isArray(o?.reasonCodes)
    ? (o!.reasonCodes as unknown[]).filter(
        (x): x is string => typeof x === 'string',
      )
    : [];
  return {
    reasonCodes: codes,
    perPersonCents: i('perPersonCents'),
    recommendedDishes: s('recommendedDishes'),
    categoryCode: s('categoryCode'),
    ticketCents: i('ticketCents'),
    bestTime: s('bestTime'),
  };
}

/** 提交时只发这一类用得到的字段(同 TipForms.detailsJson)。 */
export function tipDetailsJson(
  kind: TipKind,
  d: TipDetails,
): Record<string, unknown> {
  switch (kind) {
    case 'Dining': {
      const o: Record<string, unknown> = { reasonCodes: d.reasonCodes };
      if (d.perPersonCents != null) {
        o.perPersonCents = d.perPersonCents;
      }
      const dishes = d.recommendedDishes?.trim();
      if (dishes) {
        o.recommendedDishes = dishes;
      }
      return o;
    }
    case 'Fun': {
      const o: Record<string, unknown> = {};
      if (d.categoryCode != null) {
        o.categoryCode = d.categoryCode;
      }
      if (d.ticketCents != null) {
        o.ticketCents = d.ticketCents;
      }
      return o;
    }
    case 'Photo': {
      const t = d.bestTime?.trim();
      return t ? { bestTime: t } : {};
    }
  }
}

const TIP_VIDEO_STATES: TipVideoState[] = [
  'UPLOADING',
  'PROCESSING',
  'READY',
  'FAILED',
  'REMOVED',
];

function tipVideoOf(v: W.WireTipVideo): TipVideoSession {
  if (!v.videoId) {
    throw badResponse();
  }
  return {
    videoId: v.videoId,
    state: TIP_VIDEO_STATES.find(s => s === v.state) ?? 'FAILED',
    partSizeBytes: v.partSizeBytes ?? 0,
    totalParts: v.totalParts ?? 0,
    uploadedParts: v.uploadedParts ?? [],
    durationMs: num(v.durationMs),
    failReason: str(v.failReason),
    coverUrl: str(v.coverUrl),
    playUrl: str(v.playUrl),
  };
}

function tipOf(t: W.WireTip): TipItem {
  return {
    id: t.id ?? '',
    kind: tipKindOf(t.type),
    name: str(t.name),
    address: str(t.address),
    body: t.body ?? '',
    status: t.status ?? '',
    createdAt: blankToNull(t.createdAt),
    reviewNote: str(t.reviewNote),
    reviewedAt: str(t.reviewedAt),
    canResubmit: t.canResubmit ?? false,
    resubmissionId: str(t.resubmissionId),
    resubmissionOfId: str(t.resubmissionOfId),
    images: (t.images ?? []).map(i => ({
      mediaId: i.mediaId ?? '',
      url: str(i.url),
    })),
    videos: (t.videos ?? []).flatMap(v =>
      v.videoId
        ? [
            {
              videoId: v.videoId,
              slot: str(v.slot),
              durationMs: num(v.durationMs),
              coverUrl: str(v.coverUrl),
              playUrl: str(v.playUrl),
            },
          ]
        : [],
    ),
    details: tipDetailsOf(t.details),
    cityCode: blankToNull(t.cityCode),
    spot: {
      lat: t.location?.lat ?? 0,
      lng: t.location?.lng ?? 0,
      address: str(t.address),
    },
  };
}

const sortWire = (s: PlaceSort) =>
  PLACE_SORTS.find(x => x.value === s)?.wire ?? 'recommend';

/** 路线图片接口收的像素范围。 */
export const MAP_MIN = 200;
export const MAP_MAX = 1024;

/** AI 形象一次生成;状态认不出时按失败处理。 */
export function personaOf(p: W.WirePersona): PersonaItem {
  const status: PersonaStatus =
    p.status === 'QUEUED' ||
    p.status === 'PROCESSING' ||
    p.status === 'READY' ||
    p.status === 'FAILED'
      ? p.status
      : 'FAILED';
  return {
    id: p.id ?? '',
    mode: p.mode === 'FACE' ? 'FACE' : 'RANDOM',
    status,
    avatarMediaId: blankToNull(p.avatarMediaId),
    imageUrl: blankToNull(p.imageUrl),
    createdAt: str(p.createdAt),
    completedAt: str(p.completedAt),
  };
}

// ---------- 接口 ----------

type Paged = { cursor?: string | null; limit?: number };

export const bizApi = {
  // 账号
  me: () => api.get<W.WireProfile>('/account/me'),
  /** 只发给了的字段;tags 给空数组即清空。返回改完后的主页资料。 */
  async updateProfile(p: {
    displayName?: string;
    signature?: string;
    tags?: string[];
    genderTagHidden?: boolean;
    avatarMediaId?: string;
    /** PROFILE_COVER 的 mediaId;null 换回默认封面。 */
    coverMediaId?: string | null;
    gender?: 'MALE' | 'FEMALE' | null;
    /** YYYY-MM-DD;null 清空。 */
    birthday?: string | null;
    region?:
      | { type: 'MAINLAND'; code: string }
      | { type: 'OVERSEAS'; countryName?: string | null }
      | null;
  }): Promise<UserInfo> {
    await api.send('PATCH', '/account/me', p);
    return bizApi.myProfile();
  },
  /** 编辑资料用:主页资料 + 只给本人的完整生日。 */
  async myProfile(): Promise<UserInfo> {
    // 完整生日只在 /account/me;取不到不挡页面,退回只显示年代
    const [u, me] = await Promise.all([
      bizApi.user(ME),
      bizApi.me().catch(() => null),
    ]);
    return { ...u, birthday: str(me?.birthday) };
  },
  /** 已开放的城市(GET /v1/cities),顺序照接口;没有 code 或名字的丢掉。 */
  cities: (): Promise<City[]> =>
    api.get<{ items?: W.WireCity[] }>('/v1/cities').then(d =>
      (d.items ?? []).flatMap((c): City[] => {
        if (!c.code || !c.name) {
          return [];
        }
        const lat = num(c.latitude);
        const lng = num(c.longitude);
        return [
          lat != null && lng != null
            ? { code: c.code, name: c.name, center: { lat, lng } }
            : { code: c.code, name: c.name },
        ];
      }),
    ),
  /** 地区选择器的省市区树(GET /v1/regions)。 */
  regions: (): Promise<RegionNode[]> =>
    api
      .get<{ tree?: W.WireRegionNode[] }>('/v1/regions')
      .then(d => (d.tree ?? []).map(regionNodeOf)),

  /** AI 形象:最近一次生成、今天剩余次数、服务是否可用。 */
  personaState: (): Promise<PersonaInfo> =>
    api.get<W.WirePersonaState>('/account/persona').then(w => ({
      latest: w.latest ? personaOf(w.latest) : null,
      remainingToday: Math.max(0, w.remainingToday ?? 0),
      available: w.available === true,
    })),
  /** 发起生成(202,后台几十秒);FACE 带自拍 mediaId(用途 PERSONA_FACE)。同一次点击重试用同一个幂等键。 */
  startPersona: (
    mode: PersonaMode,
    faceMediaId: string | null,
    idempotencyKey: string,
  ): Promise<PersonaItem> =>
    api
      .send<W.WirePersona>(
        'POST',
        '/account/persona',
        mode === 'FACE' && faceMediaId ? { mode, faceMediaId } : { mode },
        { idempotencyKey },
      )
      .then(personaOf),

  // 地点
  shops: (
    p: {
      city?: string | null;
      query?: string | null;
      sort?: PlaceSort;
      at?: GeoPoint | null;
    } & Paged,
  ): Promise<Page<ShopItem>> =>
    api
      .get<W.WirePage<W.WireShopSummary>>(
        p.query?.trim() && (p.sort == null || p.sort === 'Recommend')
          ? '/v1/places/shops/search'
          : '/v1/places/shops',
        p.query?.trim() && (p.sort == null || p.sort === 'Recommend')
          ? {
              city: p.city ?? 'wuhan',
              query: p.query.trim(),
              cursor: p.cursor,
              limit: lim(p.limit),
            }
          : {
              city: p.city,
              query: p.query?.trim() || null,
              sort: sortWire(p.sort ?? 'Recommend'),
              lat: p.at?.lat,
              lng: p.at?.lng,
              cursor: p.cursor,
              limit: lim(p.limit),
            },
      )
      .then(w => page(w, shopOf)),
  async shop(id: string): Promise<ShopInfo> {
    const d = await api.get<W.WireShopDetail>(`/v1/places/shops/${seg(id)}`);
    return {
      location:
        typeof d.location?.lat === 'number' &&
        typeof d.location.lng === 'number'
          ? { lat: d.location.lat, lng: d.location.lng }
          : null,
      shop: { ...shopOf(d), features: d.features ?? [] },
      openingHours: str(d.openingHours),
      tel: str(d.tel),
      photos: d.photos ?? [],
      profile: str(d.profile),
      brand: str(d.brand),
      curationLists: (d.curationLists ?? []).map(c => ({
        id: c.id ?? '',
        title: c.title ?? '',
      })),
      videoCount: d.videoCount ?? 0,
    };
  },
  /** 商家菜单(商家在后台录入的分类与在售菜品);不是商家店时为空。 */
  async shopMenu(id: string): Promise<ShopMenu> {
    const w = await api.get<W.WireShopMenu>(`/v1/places/shops/${seg(id)}/menu`);
    return {
      categories: (w.categories ?? [])
        .filter(c => !!c.id && !!c.name)
        .map(c => ({ id: c.id!, name: c.name! })),
      items: (w.items ?? [])
        .filter(i => !!i.id && !!i.name)
        .map(i => ({
          id: i.id!,
          categoryId: str(i.categoryId),
          name: i.name!,
          description: blankToNull(i.description),
          priceCents: num(i.priceCents),
          originalPriceCents: num(i.originalPriceCents),
          imageUrl: blankToNull(i.imageUrl),
          tags: i.tags ?? [],
          recommended: i.recommended === true,
          soldOut: i.soldOut === true,
        })),
    };
  },
  shopBranches: (id: string, p: Paged = {}): Promise<Page<ShopItem>> =>
    api
      .get<W.WirePage<W.WireShopSummary>>(
        `/v1/places/shops/${seg(id)}/branches`,
        { cursor: p.cursor, limit: lim(p.limit) },
      )
      .then(w => page(w, shopOf)),
  /** 团购另带 total(过滤前在售总数)、note。 */
  shopDeals: (id: string, p: Paged = {}): Promise<Page<DealItem>> =>
    api
      .get<W.WireDealPage>(`/v1/places/shops/${seg(id)}/deals`, {
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w => ({
        ...page(w, dealOf),
        total: num(w.total),
        note: str(w.note),
      })),
  /** 景区 / 酒店的门票团购(同店铺团购的格式,另带 total、note)。 */
  spotDeals: (
    type: SpotType,
    id: string,
    p: Paged = {},
  ): Promise<Page<DealItem>> =>
    api
      .get<W.WireDealPage>(
        `/v1/places/spots/${wireSpot(type)}/${seg(id)}/deals`,
        { cursor: p.cursor, limit: lim(p.limit) },
      )
      .then(w => ({
        ...page(w, dealOf),
        total: num(w.total),
        note: str(w.note),
      })),
  /** 景区 / 酒店列表;sort 不给是推荐,「离我最近」要带 at(发现页「宝藏机位」用景区)。 */
  spots: (
    type: SpotType,
    p: {
      city?: string | null;
      query?: string | null;
      sort?: PlaceSort;
      at?: GeoPoint | null;
    } & Paged = {},
  ): Promise<Page<SpotItem>> =>
    api
      .get<W.WirePage<W.WireSpotSummary>>('/v1/places/spots', {
        type: wireSpot(type),
        city: p.city,
        query: p.query?.trim() || null,
        sort: sortWire(p.sort ?? 'Recommend'),
        lat: p.at?.lat,
        lng: p.at?.lng,
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w => page(w, s => spotOf(s, type))),
  async spot(type: SpotType, id: string): Promise<SpotInfo> {
    // 编号与类型不符 404
    const d = await api.get<W.WireSpotDetail>(
      `/v1/places/spots/${wireSpot(type)}/${seg(id)}`,
    );
    return {
      spot: { ...spotOf(d, type), distanceM: null },
      location: geoOf(d.location),
      checkins: checkinsOf(d.spots),
      tel: str(d.tel),
      openingHours: str(d.openingHours),
      ticketNote: str(d.ticketNote),
      reservation: str(d.reservation),
      intro: str(d.intro ?? d.profile),
      tags: d.tags ?? [],
      photos: d.photos ?? [],
    };
  },
  /** 城市当前生效的精选榜单;city 后端必填。 */
  curations: (city: string, p: Paged = {}): Promise<Page<CurationItem>> =>
    api
      .get<W.WirePage<W.WireCuration>>('/v1/places/curations', {
        city,
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w =>
        page(w, c => ({
          id: c.id ?? '',
          title: c.title ?? '',
          cityCode: str(c.cityCode),
          shopCount: c.shopCount ?? 0,
          startsAt: str(c.startsAt),
          endsAt: str(c.endsAt),
        })),
      ),
  curationShops: (listId: string, p: Paged = {}): Promise<Page<ShopItem>> =>
    api
      .get<W.WirePage<W.WireShopSummary>>(
        `/v1/places/curations/${seg(listId)}/shops`,
        { cursor: p.cursor, limit: lim(p.limit) },
      )
      .then(w => page(w, shopOf)),

  // 路线
  /** 本人创建的全部路线，含草稿、私人路线；与他人主页公开搜索分开。 */
  myRoutes: (p: Paged = {}): Promise<Page<RouteItem>> =>
    api
      .get<W.WirePage<W.WireRouteView>>('/v1/routes/mine', {
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w => page(w, routeOf)),
  async myRouteCount(): Promise<number> {
    let total = 0;
    let cursor: string | null = null;
    const seen = new Set<string>();
    do {
      const result = await bizApi.myRoutes({ cursor, limit: 50 });
      total += result.items.length;
      cursor = result.nextCursor;
      if (cursor && seen.has(cursor)) {
        throw new Error('路线分页异常，请稍后重试');
      }
      if (cursor) {
        seen.add(cursor);
      }
    } while (cursor);
    return total;
  },
  /** sort:推荐 / 最新发布 / 即将出发 / 人气最高;ownerId:某人发布的公开路线(他人主页)。 */
  routes: (
    p: {
      city?: string | null;
      query?: string | null;
      sort?: RouteSort | null;
      ownerId?: string | null;
    } & Paged = {},
  ): Promise<Page<RouteItem>> =>
    api
      .get<W.WireRouteSearch>('/v1/routes', {
        city: p.city,
        query: p.query?.trim() || null,
        // 线上 /v1/routes 的 sort 取值是 recommend|latest|departure|popular,App 内部叫 recommended
        sort: p.sort === 'recommended' ? 'recommend' : p.sort,
        ownerId: p.ownerId,
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w => ({
        ...page(w, h => routeOf(h.route ?? {})),
        total: num(w.total),
      })),
  async route(id: string): Promise<RouteInfo> {
    const d = await api.get<W.WireRouteDetail>(`/v1/routes/${seg(id)}`);
    return {
      route: routeOf(d.route ?? {}),
      viewer: d.viewer
        ? {
            actions: d.viewer.actions ?? [],
            applicationId: str(d.viewer.myApplication?.id),
            applicationStatus: str(d.viewer.myApplication?.status),
            role: str(d.viewer.myRole),
            leaveWarning: blankToNull(d.viewer.leaveWarning),
          }
        : null,
      summary: d.summary
        ? {
            durationMin: num(d.summary.durationMin),
            distanceKm: num(d.summary.distanceKm),
            nodeCount: d.summary.nodeCount ?? 0,
          }
        : null,
      planning: d.planning
        ? {
            userWords: blankToNull(d.planning.userWords),
            wishes: blankToNull(d.planning.wishes),
            partySize: num(d.planning.partySize),
            timeWindow: blankToNull(d.planning.timeWindow),
            budgetYuan: num(d.planning.budgetYuan),
            defaults: (d.planning.defaults ?? []).filter(x => x.trim() !== ''),
          }
        : null,
    };
  },
  async routeMap(id: string): Promise<RouteMapInfo> {
    const m = await api.get<W.WireRouteMap>(`/v1/routes/${seg(id)}/map`);
    return {
      points: (m.points ?? [])
        .map(p => ({
          sortOrder: p.sortOrder ?? 0,
          title: p.title ?? '',
          lat: p.lat ?? 0,
          lng: p.lng ?? 0,
        }))
        .sort((a, b) => a.sortOrder - b.sortOrder),
      path:
        m.path
          ?.filter(p => p.length >= 2)
          .map(p => [p[0]!, p[1]!] as [number, number]) ?? null,
      pathSource: str(m.pathSource),
      lines: mapLines(m),
    };
  },
  /**
   * 后端用高德静态图生成的路线图,[w]×[h] 像素(先夹到 200–1024,同 core `BizApi.routes.mapImage`)。
   * 返回给 Image 用的 data URI;高德不可用 503、没有坐标 404 都抛 BizError,解不出图是 BAD_RESPONSE。
   */
  async routeMapImage(id: string, w: number, h: number): Promise<string> {
    const clamp = (v: number) =>
      Math.min(MAP_MAX, Math.max(MAP_MIN, Math.round(v)));
    const path = withQuery(`/v1/routes/${seg(id)}/map/image`, {
      w: clamp(w),
      h: clamp(h),
    });
    let res;
    try {
      res = await host.requestImage(path);
    } catch (e) {
      throw new BizError(0, 'BAD_REQUEST', asBizError(e).message);
    }
    if (res.status < 200 || res.status > 299) {
      throw errorOf(res.status, res.body);
    }
    if (!res.body.startsWith('data:image/')) {
      throw badResponse();
    }
    return res.body;
  },
  /** 删草稿(只有草稿和已保存的能删;已发布的 409)。 */
  deleteRoute: (id: string) => api.call('DELETE', `/v1/routes/${seg(id)}`),
  /** 复制一条看得到的路线为自己的草稿(viewer.actions 有 copy);返回新草稿 id。 */
  copyRoute: (id: string, idempotencyKey: string = newIdempotencyKey()) =>
    api
      .send<W.WireRouteView>(
        'POST',
        `/v1/routes/${seg(id)}/copy`,
        {},
        { idempotencyKey },
      )
      .then(r => r.id ?? ''),
  /** 报名;幂等键每次点击生成一次,网络重试用同一个。 */
  applyRoute: (
    id: string,
    message?: string | null,
    idempotencyKey: string = newIdempotencyKey(),
  ) =>
    api.call(
      'POST',
      `/v1/routes/${seg(id)}/applications`,
      message?.trim() ? { message } : {},
      { idempotencyKey },
    ),
  withdrawApplication: (applicationId: string) =>
    api.call('POST', `/v1/routes/applications/${seg(applicationId)}/withdraw`),
  leaveRoute: (id: string) => api.call('POST', `/v1/routes/${seg(id)}/leave`),
  cancelRoute: (id: string, reason?: string | null) =>
    api.call(
      'POST',
      `/v1/routes/${seg(id)}/cancel`,
      reason?.trim() ? { reason: reason.trim() } : {},
    ),
  publishRoute: (id: string, f: PublishForm, idempotencyKey: string) =>
    api.call(
      'POST',
      `/v1/routes/${seg(id)}/publish`,
      {
        maxParticipants: f.maxParticipants,
        meetingPlace: {
          name: f.meetingName,
          location: { lat: f.meetingLat, lng: f.meetingLng },
        },
        meetingAt: f.meetingAt,
        applyDeadlineAt: f.applyDeadlineAt,
        ...(f.requirements?.trim()
          ? { requirements: f.requirements.trim() }
          : {}),
        requiresApproval: f.requiresApproval ?? true,
        ...(f.meetingNote?.trim() ? { meetingNote: f.meetingNote.trim() } : {}),
        ...(f.costMode === 'ORGANIZER_PAYS'
          ? {
              costMode: 'ORGANIZER_PAYS',
              prepaidStops: f.prepaidStops ?? [],
              ...(f.pricePerPersonCents != null
                ? { pricePerPersonCents: f.pricePerPersonCents }
                : {}),
            }
          : {}),
      },
      { idempotencyKey },
    ),
  /** 发起人改集合说明(需求 28,已发布 / 进行中)。 */
  setMeetingNote: (id: string, meetingNote: string) =>
    api.call('PUT', `/v1/routes/${seg(id)}/meeting-note`, {
      meetingNote: meetingNote.trim(),
    }),
  /** 代买路线已记的订单(发起人、有效成员)。 */
  routeOrders: (
    id: string,
  ): Promise<{ items: RouteOrderItem[]; totalPaidCents: number }> =>
    api.get<W.WireRouteOrders>(`/v1/routes/${seg(id)}/orders`).then(o => ({
      items: (o.items ?? []).map(orderOf),
      totalPaidCents: o.totalPaidCents ?? 0,
    })),
  /** 拼单情况:订单、每人金额、转账状态(成员只看到自己那一行)。 */
  routeSplit: (id: string): Promise<RouteSplitInfo> =>
    api.get<W.WireRouteSplit>(`/v1/routes/${seg(id)}/split`).then(s => ({
      costMode: s.costMode === 'ORGANIZER_PAYS' ? 'ORGANIZER_PAYS' : 'SELF_PAY',
      splitStatus: splitStatusOf(s.splitStatus),
      maxParticipants: num(s.maxParticipants),
      memberCount: s.memberCount ?? 0,
      pricePerPersonCents: num(s.pricePerPersonCents),
      totalPaidCents: s.totalPaidCents ?? 0,
      orders: (s.orders ?? []).map(orderOf),
      settlements: (s.settlements ?? []).map(settlementOf),
    })),
  /** 发起人改每人金额(分)。 */
  setRoutePrice: (id: string, pricePerPersonCents: number) =>
    api.call('PUT', `/v1/routes/${seg(id)}/price`, { pricePerPersonCents }),
  /** 成员:我已转账。 */
  claimTransfer: (id: string) =>
    api.call('POST', `/v1/routes/${seg(id)}/settlement/claim`),
  /** 发起人:已收到某人的转账。 */
  confirmTransfer: (id: string, accountId: string) =>
    api.call(
      'POST',
      `/v1/routes/${seg(id)}/settlement/${seg(accountId)}/confirm`,
    ),
  applications: (
    routeId: string,
    p: { status?: string | null } & Paged = {},
  ): Promise<Page<ApplicationItem>> =>
    api
      .get<W.WirePage<W.WireRouteApplication>>(
        `/v1/routes/${seg(routeId)}/applications`,
        { status: p.status, cursor: p.cursor, limit: lim(p.limit) },
      )
      .then(w =>
        page(w, a => ({
          id: a.id ?? '',
          applicantId: a.applicantId ?? '',
          applicantName: a.applicantName ?? '',
          applicantAvatarUrl: str(a.applicantAvatarUrl),
          message: str(a.message),
          status: a.status ?? '',
          rejectReason: str(a.rejectReason),
          createdAt: str(a.createdAt),
        })),
      ),
  approveApplication: (applicationId: string) =>
    api.call('POST', `/v1/routes/applications/${seg(applicationId)}/approve`),
  rejectApplication: (applicationId: string, reason?: string | null) =>
    api.call(
      'POST',
      `/v1/routes/applications/${seg(applicationId)}/reject`,
      reason?.trim() ? { reason: reason.trim() } : {},
    ),
  members: (routeId: string): Promise<MemberItem[]> =>
    api
      .get<W.WireRouteMember[]>(`/v1/routes/${seg(routeId)}/members`)
      .then(list =>
        (Array.isArray(list) ? list : []).map(m => ({
          accountId: m.accountId ?? '',
          displayName: m.displayName ?? '',
          avatarUrl: str(m.avatarUrl),
          role: m.role || 'MEMBER',
          joinedAt: str(m.joinedAt),
        })),
      ),
  removeMember: (routeId: string, accountId: string) =>
    api.call('DELETE', `/v1/routes/${seg(routeId)}/members/${seg(accountId)}`),
  /** 我的行程(含本人草稿),按出发时间分页。 */
  trips: (p: Paged = {}): Promise<Page<TripItem>> =>
    api
      .get<W.WirePage<W.WireTrip>>('/v1/routes/trips', {
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w =>
        page(w, t => {
          const route = routeOf(t.route ?? {});
          return {
            route,
            role: t.myRole ?? '',
            applicationStatus: str(t.applicationStatus),
            draft:
              (t.draft ?? false) ||
              route.status === 'DRAFT' ||
              route.status === 'SAVED',
          };
        }),
      ),
  /** 地名转坐标(经业务工具 biz_geocode,高德);找不到为 null。 */
  async geocode(
    address: string,
    city?: string | null,
  ): Promise<GeoPoint | null> {
    const body: Record<string, string> = {
      address: address.trim().slice(0, 100),
    };
    if (city?.trim()) {
      body.city = city.slice(0, 20);
    }
    const res = await api.send<{
      data?: {
        items?: Array<{ location?: { lat?: number; lng?: number } | null }>;
      };
    }>('POST', '/v1/tools/biz_geocode', body, {
      headers: { 'X-Invoke-Mode': 'chat' },
    });
    const loc = res.data?.items?.[0]?.location;
    return loc && loc.lat != null && loc.lng != null
      ? { lat: loc.lat, lng: loc.lng }
      : null;
  },
  /** 举报;targetType 是 ROUTE / USER / IM_MESSAGE。 */
  report: (
    targetType: string,
    targetId: string,
    reason: ReportReason,
    description?: string | null,
  ) =>
    api.call('POST', '/reports', {
      targetType,
      targetId,
      reason,
      ...(description?.trim()
        ? { description: description.trim().slice(0, 500) }
        : {}),
    }),

  // 人
  user: (accountId: string): Promise<UserInfo> =>
    api
      .get<W.WireUserProfile>(`/v1/social/users/${seg(accountId)}`)
      .then(userOf),
  follow: (accountId: string) =>
    api.call('POST', `/v1/social/follows/${seg(accountId)}`),
  unfollow: (accountId: string) =>
    api.call('DELETE', `/v1/social/follows/${seg(accountId)}`),
  follows: (
    kind: FollowKind,
    accountId: string,
    p: Paged = {},
  ): Promise<Page<UserItem>> => {
    const path =
      kind === 'Following'
        ? 'following'
        : kind === 'Followers'
        ? 'followers'
        : 'friends';
    return api
      .get<W.WirePage<W.WireUserCard>>(
        `/v1/social/users/${seg(accountId)}/${path}`,
        { cursor: p.cursor, limit: lim(p.limit) },
      )
      .then(w => page(w, userCardOf));
  },
  /** 找晃友。 */
  users: (p: { query?: string | null } & Paged = {}): Promise<Page<UserItem>> =>
    api
      .get<W.WirePage<W.WireUserCard>>('/v1/social/users', {
        query: p.query?.trim() || null,
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w => page(w, userCardOf)),

  // 收藏
  favorites: (
    type: FavoriteType | null,
    p: Paged = {},
  ): Promise<Page<FavoriteItem>> =>
    api
      .get<W.WirePage<W.WireFavorite>>('/v1/favorites', {
        targetType: type,
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w =>
        page(w, f => ({
          type: f.targetType ?? 'SHOP',
          targetId: f.targetId ?? '',
          title: str(f.title),
          coverUrl: str(f.coverUrl),
          createdAt: str(f.createdAt),
        })),
      ),
  async favoriteStatus(type: FavoriteType, id: string): Promise<boolean> {
    const m = await api.get<Record<string, boolean>>('/v1/favorites/status', {
      targets: `${type}:${id}`,
    });
    return m?.[`${type}:${id}`] === true;
  },
  /** 一次查一批收藏状态(后端最多 50 个);返回已收藏的 `类型:id`。 */
  async favoriteStatuses(
    targets: readonly { type: FavoriteType; id: string }[],
  ): Promise<Set<string>> {
    const keys = targets.slice(0, 50).map(t => `${t.type}:${t.id}`);
    if (keys.length === 0) {
      return new Set();
    }
    const m = await api.get<Record<string, boolean>>('/v1/favorites/status', {
      targets: keys.join(','),
    });
    return new Set(keys.filter(k => m?.[k] === true));
  },
  setFavorite: (
    type: FavoriteType,
    id: string,
    on: boolean,
    title?: string | null,
    coverUrl?: string | null,
  ) =>
    on
      ? api.call('PUT', '/v1/favorites', {
          targetType: type,
          targetId: id,
          ...(title != null ? { title } : {}),
          ...(coverUrl != null ? { coverUrl } : {}),
        })
      : api.call('DELETE', `/v1/favorites/${type}/${seg(id)}`),

  // 私聊(列表与开会话;私聊页本身仍是 Compose,实时消息在原生侧)
  conversations: (p: Paged = {}): Promise<Page<ConversationItem>> =>
    api
      .get<W.WirePage<W.WireImConversation>>('/v1/im/conversations', {
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w => page(w, conversationOf)),
  conversation: (id: string): Promise<ConversationItem> =>
    api
      .get<W.WireImConversation>(`/v1/im/conversations/${seg(id)}`)
      .then(conversationOf),
  openDirect: (
    peerAccountId: string,
    idempotencyKey: string = newIdempotencyKey(),
  ): Promise<ConversationItem> =>
    api
      .send<W.WireImConversation>(
        'POST',
        '/v1/im/conversations/direct',
        { peerAccountId },
        { idempotencyKey },
      )
      .then(conversationOf),
  messages: (
    conversationId: string,
    p: Paged = {},
  ): Promise<Page<MessageItem>> =>
    api
      .get<W.WirePage<W.WireImMessage>>(
        `/v1/im/conversations/${seg(conversationId)}/messages`,
        { cursor: p.cursor, limit: lim(p.limit) },
      )
      .then(w => page(w, messageOf)),
  /**
   * 把某人的个人名片发进一个私聊(ADR 0037);[accountId] 是名片上的人,可以是自己。
   * 后端按 clientMessageId 幂等:同一次分享重试要带同一个。
   */
  sendContactCard: (
    conversationId: string,
    accountId: string,
    clientMessageId: string,
  ): Promise<MessageItem> =>
    api
      .send<W.WireImMessage>(
        'POST',
        `/v1/im/conversations/${seg(conversationId)}/messages`,
        { clientMessageId, type: 'contact_card', accountId },
      )
      .then(messageOf),
  unreadCount: () =>
    api.get<{ total?: number }>('/v1/im/unread-count').then(t => t.total ?? 0),

  // 消息盒子
  inbox: (p: Paged = {}): Promise<Page<InboxEntry>> =>
    api
      .get<W.WirePage<W.WireInboxItem>>('/v1/inbox', {
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w =>
        page(w, i => ({
          id: i.id ?? '',
          title: i.title ?? '',
          summary: blankToNull(i.summary),
          occurredAt: blankToNull(i.occurredAt),
          read: i.read ?? false,
          target: inboxTarget(i.targetType, i.targetId),
        })),
      ),
  markInboxRead: (id: string) => api.call('POST', `/v1/inbox/${seg(id)}/read`),

  // 会员
  membership: (): Promise<MembershipInfo> =>
    api.get<W.WireMembership>('/v1/membership/me').then(membershipOf),
  membershipUnits: (
    track: string | null,
    p: Paged = {},
  ): Promise<Page<UnitItem>> =>
    api
      .get<W.WirePage<W.WireMembershipUnit>>('/v1/membership/me/units', {
        track,
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w =>
        page(w, u => ({
          id: u.id ?? '',
          trackCode: u.trackCode ?? '',
          points: u.points ?? 0,
          valid: u.status !== 'INVALID',
          reason: u.reason ?? '',
          createdAt: blankToNull(u.createdAt),
        })),
      ),
  /** 佩戴:codes 为 null 回到默认(按等级自动选),空数组是都不戴。最多 3 个。 */
  setFeaturedBadges: (codes: string[] | null): Promise<MembershipInfo> =>
    api
      .send<W.WireMembership>(
        'PUT',
        '/v1/membership/me/featured-badges',
        codes == null ? { mode: 'DEFAULT' } : { mode: 'MANUAL', codes },
      )
      .then(membershipOf),

  // 情报站
  async tipOptions(): Promise<TipOptionsInfo> {
    const o = await api.get<W.WireTipOptions>('/v1/tips/options');
    return {
      rules: (o.types ?? []).flatMap(t => {
        const kind = tipKindOf(t.type);
        if (!kind) {
          return [];
        }
        return [
          {
            kind,
            title: t.title?.trim() ? t.title : TIP_SLOGAN[kind],
            nameRequired: t.nameRequired ?? false,
            bodyMin: t.body?.min ?? 0,
            bodyMax: t.body?.max ?? 0,
            imagesMin: t.images?.min ?? 0,
            imagesMax: t.images?.max ?? 0,
          },
        ];
      }),
      reasons: (o.diningReasons ?? []).map(r => ({
        code: r.code ?? '',
        name: r.name ?? '',
      })),
      maxReasons: o.maxDiningReasons ?? 5,
      categories: (o.venueCategories ?? []).map(r => ({
        code: r.code ?? '',
        name: r.name ?? '',
      })),
      videoSlots: (o.diningVideoSlots ?? []).map(r => ({
        code: r.code ?? '',
        name: r.name ?? '',
      })),
      video: {
        maxBytes: o.video?.maxBytes ?? 500 * 1024 * 1024,
        maxDurationMs: o.video?.maxDurationMs ?? 10 * 60_000,
        maxPerTip: o.video?.maxPerTip ?? 18,
        mimeTypes: o.video?.mimeTypes ?? [],
      },
    };
  },
  /** 搜索选地点(干饭雷达只搜当前位置 3 公里内的餐饮,必须带位置)。 */
  tipPlaces: (
    kind: TipKind,
    cityCode: string,
    keyword: string,
    at: { lat: number; lng: number } | null,
    pageNo = 1,
  ): Promise<{ items: TipPlace[]; hasMore: boolean }> =>
    api
      .get<{ items?: W.WireTipPlace[]; hasMore?: boolean }>('/v1/tips/places', {
        type: tipWire(kind),
        cityCode,
        keyword: keyword.trim(),
        lat: at?.lat,
        lng: at?.lng,
        page: pageNo,
      })
      .then(w => ({
        items: (w.items ?? []).flatMap(p =>
          p.mapPoiId && p.name && p.selectionToken && p.location
            ? [
                {
                  mapPoiId: p.mapPoiId,
                  name: p.name,
                  address: str(p.address),
                  lat: p.location.lat ?? 0,
                  lng: p.location.lng ?? 0,
                  category: str(p.category),
                  distanceM: num(p.distanceM),
                  selectionToken: p.selectionToken,
                },
              ]
            : [],
        ),
        hasMore: w.hasMore ?? false,
      })),
  createTipVideo: (b: {
    requestKey: string;
    fileName: string;
    mimeType: string;
    sizeBytes: number;
  }): Promise<TipVideoSession> =>
    api.send<W.WireTipVideo>('POST', '/v1/tips/videos', b).then(tipVideoOf),
  tipVideo: (id: string): Promise<TipVideoSession> =>
    api.get<W.WireTipVideo>(`/v1/tips/videos/${seg(id)}`).then(tipVideoOf),
  signTipVideoParts: (
    id: string,
    partNumbers: number[],
  ): Promise<Array<{ partNumber: number; url: string }>> =>
    api
      .send<{ parts?: Array<{ partNumber?: number; url?: string }> }>(
        'POST',
        `/v1/tips/videos/${seg(id)}/parts`,
        { partNumbers },
      )
      .then(w =>
        (w.parts ?? []).flatMap(p =>
          p.partNumber && p.url
            ? [{ partNumber: p.partNumber, url: p.url }]
            : [],
        ),
      ),
  completeTipVideo: (id: string): Promise<TipVideoSession> =>
    api
      .send<W.WireTipVideo>('POST', `/v1/tips/videos/${seg(id)}/complete`)
      .then(tipVideoOf),
  removeTipVideo: (id: string): Promise<void> =>
    api.send<unknown>('DELETE', `/v1/tips/videos/${seg(id)}`).then(() => {}),
  myTips: (kind: TipKind | null, p: Paged = {}): Promise<Page<TipItem>> =>
    api
      .get<W.WirePage<W.WireTip>>('/v1/tips/mine', {
        type: kind ? tipWire(kind) : null,
        cursor: p.cursor,
        limit: lim(p.limit),
      })
      .then(w => page(w, tipOf)),
  tip: (id: string): Promise<TipItem> =>
    api.get<W.WireTip>(`/v1/tips/${seg(id)}`).then(tipOf),
  /** 提交;幂等键每次点「提交」生成一次,网络重试用同一个。图片先经原生上传拿到 mediaId(桥上还没有,见文件头)。 */
  submitTip: (s: TipSubmission, idempotencyKey: string): Promise<TipItem> =>
    api
      .send<W.WireTip>(
        'POST',
        '/v1/tips',
        {
          type: tipWire(s.kind),
          cityCode: s.cityCode,
          ...(s.name?.trim() ? { name: s.name.trim() } : {}),
          ...(s.spot.address?.trim() ? { address: s.spot.address.trim() } : {}),
          location: { lat: s.spot.lat, lng: s.spot.lng },
          body: s.body.trim(),
          imageMediaIds: s.imageMediaIds,
          details: tipDetailsJson(s.kind, s.details),
          ...(s.poiSelectionToken
            ? { poiSelectionToken: s.poiSelectionToken }
            : {}),
          ...(s.videos?.length
            ? {
                videos: s.videos.map(v =>
                  v.slot
                    ? { videoId: v.videoId, slot: v.slot }
                    : { videoId: v.videoId },
                ),
              }
            : {}),
          ...(s.resubmissionOfId
            ? { resubmissionOfId: s.resubmissionOfId }
            : {}),
        },
        { idempotencyKey } as SendOptions,
      )
      .then(tipOf),
};

const TIP_SLOGAN: Record<TipKind, string> = {
  Dining: '推荐宝藏店铺',
  Fun: '推荐好玩去处',
  Photo: '分享我的机位',
};

export type BizApi = typeof bizApi;
export { DEFAULT_LIMIT };

/**
 * 成长线在 App 里叫什么(0.6.17):后端活跃天数线叫「闲晃 X 天」,App 显示成「闲晃天数」,天数仍在等级、进度原来的位置。
 * 后端已改成别的名字时照用后端的。同 Kotlin `TrackNames.display`。
 */
export function trackName(code: string, name: string): string {
  return code === 'ACTIVE_DAYS' &&
    (name.trim() === '' || /^闲晃\s*[xX×]\s*天$/.test(name.trim()))
    ? '闲晃天数'
    : name;
}
