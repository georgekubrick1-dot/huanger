/**
 * 后端业务接口的原始形状(线上 JSON),照 core 的 `BizModels.kt`(core/.../biz/BizModels.kt)。
 * 字段都可能缺(后端并行开发,多给的忽略、少给的不报错),所以这里一律可选;页面不直接用这些类型,
 * 用 ./models.ts 的页面模型(由 ./bizApi.ts 转过去,同 Compose 的 `BizApiPages`)。
 */

export type WirePage<T> = { items?: T[]; nextCursor?: string | null };

export type WireRelation = { following?: boolean; followedBy?: boolean };

export type WireProfile = {
  id?: string;
  displayName?: string;
  bio?: string | null;
  avatarMediaId?: string | null;
  avatarUrl?: string | null;
  phoneMask?: string | null;
  signature?: string | null;
  tags?: string[];
  gender?: string | null;
  birthday?: string | null;
  region?: WireRegion | null;
  level?: number | null;
  roles?: string[];
};

export type WireRegion = {
  type?: 'MAINLAND' | 'OVERSEAS';
  province?: { code?: string; name?: string } | null;
  city?: { code?: string; name?: string } | null;
  district?: { code?: string; name?: string } | null;
  countryName?: string | null;
  text?: string;
};

/** GET /v1/cities 的一项:已开放的城市(另有 adcode、counts,App 不用)。 */
export type WireCity = {
  code?: string;
  name?: string;
  latitude?: number | null;
  longitude?: number | null;
};

/** GET /v1/regions 的压缩树节点:[编号, 显示名, 下级]。 */
export type WireRegionNode = [string, string, WireRegionNode[]];

export type WireUserProfile = {
  accountId?: string;
  displayName?: string;
  avatarUrl?: string | null;
  coverUrl?: string | null;
  signature?: string | null;
  tags?: string[];
  gender?: string | null;
  genderTagHidden?: boolean;
  birthDecade?: string | null;
  region?: WireRegion | null;
  level?: number | null;
  /** 已佩戴勋章,与 POST /v1/membership/displays 同源。 */
  featuredBadges?: Array<{ code?: string; level?: number | null }>;
  counts?: { following?: number; followers?: number; friends?: number };
  relation?: WireRelation;
};

export type WireUserCard = {
  accountId?: string;
  displayName?: string;
  avatarUrl?: string | null;
  signature?: string | null;
  level?: number | null;
  relation?: WireRelation;
};

export type WireFavoriteType = 'SHOP' | 'SCENIC' | 'HOTEL' | 'ROUTE';

export type WireFavorite = {
  targetType?: WireFavoriteType;
  targetId?: string;
  title?: string | null;
  coverUrl?: string | null;
  createdAt?: string | null;
};

export type WireLatLng = { lat?: number; lng?: number };

export type WireShopSummary = {
  id?: string;
  name?: string;
  location?: WireLatLng | null;
  address?: string | null;
  district?: string | null;
  businessArea?: string | null;
  category?: string | null;
  distanceM?: number | null;
  avgPrice?: number | null;
  rating?: number | null;
  oneLiner?: string | null;
  coverUrl?: string | null;
  matchedFeatures?: string[];
  dealSummary?: string | null;
  hasProfile?: boolean;
  note?: string | null;
};

export type WireShopDetail = WireShopSummary & {
  openingHours?: string | null;
  tel?: string | null;
  photos?: string[];
  profile?: string | null;
  features?: string[];
  brand?: string | null;
  curationLists?: Array<{ id?: string; title?: string }>;
  videoCount?: number;
};

/** GET /v1/places/shops/:id/menu:商家菜单(价格单位分);不是商家店为空。 */
export type WireShopMenu = {
  categories?: Array<{ id?: string; name?: string }>;
  items?: Array<{
    id?: string;
    categoryId?: string | null;
    name?: string;
    description?: string | null;
    priceCents?: number | null;
    originalPriceCents?: number | null;
    imageUrl?: string | null;
    tags?: string[];
    recommended?: boolean;
    soldOut?: boolean;
  }>;
};

export type WireDeal = {
  id?: string;
  title?: string;
  kind?: string | null;
  sellPrice?: number | null;
  originalPrice?: number | null;
  perPerson?: number | null;
  partyMin?: number | null;
  partyMax?: number | null;
  validity?: string | null;
  timeRules?: string[];
  useLimit?: string | null;
  imageUrl?: string | null;
  webUrl?: string | null;
  appUrl?: string | null;
  scope?: string | null;
};

export type WireDealPage = WirePage<WireDeal> & {
  total?: number | null;
  note?: string | null;
};

export type WireSpotType = 'scenic' | 'hotel';

export type WireSpotSummary = {
  type?: WireSpotType | null;
  id?: string;
  name?: string;
  kind?: string | null;
  category?: string | null;
  level?: string | null;
  brand?: string | null;
  district?: string | null;
  businessArea?: string | null;
  address?: string | null;
  location?: WireLatLng | null;
  distanceM?: number | null;
  rating?: number | null;
  isFree?: boolean | null;
  visitMinutes?: number | null;
  openOnDate?: boolean | null;
  coverUrl?: string | null;
};

export type WireSpotDetail = WireSpotSummary & {
  tel?: string | null;
  openingHours?: string | null;
  ticketNote?: string | null;
  reservation?: string | null;
  intro?: string | null;
  profile?: string | null;
  tags?: string[];
  photos?: string[];
  spots?: Array<{
    name?: string;
    kind?: string | null;
    location?: WireLatLng | null;
    tip?: string | null;
  }>;
};

export type WireCuration = {
  id?: string;
  title?: string;
  cityCode?: string | null;
  shopCount?: number | null;
  startsAt?: string | null;
  endsAt?: string | null;
};

export type WireRouteNode = {
  sortOrder?: number;
  type?: string;
  placeId?: string | null;
  title?: string;
  lat?: number | null;
  lng?: number | null;
  openingHours?: string | null;
  startAt?: string | null;
  durationMin?: number | null;
  transportMode?: string | null;
  transportMin?: number | null;
  note?: string | null;
  coverUrl?: string | null;
  /** 需求 25:自定义地点(type CUSTOM、placeId null)带地址;营业时间来源 db / amap / meituan / xiaohongshu / other。 */
  address?: string | null;
  hoursSource?: string | null;
  /** 需求 29:代买路线里这一站由发起人代买。 */
  prepaid?: boolean | null;
  /** 店铺站点推荐的美团团购(2026-11-14);paid = 发起人已付款。 */
  deal?: {
    id?: string;
    title?: string;
    price?: number | null;
    originalPrice?: number | null;
    imageUrl?: string | null;
    pageTarget?: { page?: string; params?: Record<string, string> } | null;
    paid?: boolean;
  } | null;
};

export type WireRouteView = {
  id?: string;
  ownerId?: string;
  title?: string;
  city?: string;
  cityName?: string;
  date?: string | null;
  description?: string | null;
  status?: string;
  recruitmentStatus?: string;
  departureAt?: string | null;
  estimatedEndAt?: string | null;
  meeting?: {
    name?: string | null;
    lat?: number | null;
    lng?: number | null;
  } | null;
  maxParticipants?: number | null;
  plannedPartySize?: number | null;
  memberCount?: number;
  applyDeadlineAt?: string | null;
  requiresApproval?: boolean;
  requirements?: string | null;
  publishedAt?: string | null;
  revision?: number;
  coverUrl?: string | null;
  nodes?: WireRouteNode[];
  /** 需求 28:集合说明,只有详情给发起人与成员,列表与搜索里恒为 null。 */
  meetingNote?: string | null;
  /** 需求 29:费用方式、每人金额(分)、拼单状态。 */
  costMode?: string | null;
  pricePerPersonCents?: number | null;
  splitStatus?: string | null;
  formedAt?: string | null;
  /** 路线卡字段:画卡片、详情只用这一组(后端 docs/route.md「路线卡与排序」)。displayPrice 代买每人金额优先,没有用发布时填的预计人均。 */
  displayPrice?: {
    minAmountCents?: number | null;
    maxAmountCents?: number | null;
  } | null;
  host?: {
    accountId?: string;
    displayName?: string | null;
    avatarUrl?: string | null;
    /** 会员展示等级 0–7。 */
    level?: number | null;
  } | null;
  routeTags?: string[] | null;
  transportDistanceKm?: number | null;
  memberAvatarUrls?: string[] | null;
};

export type WireRouteDetail = {
  route?: WireRouteView;
  viewer?: {
    actions?: string[];
    myApplication?: { id?: string; status?: string } | null;
    myRole?: string | null;
    /** 已转账的成员退出前的提醒。 */
    leaveWarning?: string | null;
  } | null;
  summary?: {
    durationMin?: number | null;
    distanceKm?: number | null;
    distanceKind?: string | null;
    nodeCount?: number;
  } | null;
  /** 安排依据:只给发起人。 */
  planning?: {
    userWords?: string | null;
    wishes?: string | null;
    partySize?: number | null;
    timeWindow?: string | null;
    budgetYuan?: number | null;
    defaults?: string[] | null;
  } | null;
};

/** 路线公开搜索:每条外面多包一层 `{route, distance, keywordHit, seatsLeft}`。 */
export type WireRouteSearch = WirePage<{ route?: WireRouteView }> & {
  mode?: string | null;
  total?: number | null;
};

export type WireRouteMap = {
  points?: Array<{
    sortOrder?: number;
    lat?: number;
    lng?: number;
    title?: string;
  }>;
  path?: number[][] | null;
  pathSource?: string | null;
  legs?: Array<{
    fromSortOrder?: number;
    toSortOrder?: number;
    source?: string;
    /** 2026-11 起:到达站的交通方式、这一段路径和按乘车方式拆开的子段(旧后端没有) */
    mode?: string;
    path?: number[][];
    sections?: Array<{
      vehicle?: string;
      line?: string | null;
      path?: number[][];
    }>;
  }>;
};

export type WireRouteApplication = {
  id?: string;
  routeId?: string;
  applicantId?: string;
  applicantName?: string;
  applicantAvatarUrl?: string | null;
  message?: string | null;
  status?: string;
  rejectReason?: string | null;
  createdAt?: string | null;
  decidedAt?: string | null;
};

export type WireRouteMember = {
  accountId?: string;
  displayName?: string;
  avatarUrl?: string | null;
  role?: string;
  joinedAt?: string | null;
};

export type WireTrip = {
  route?: WireRouteView;
  myRole?: string;
  applicationStatus?: string | null;
  memberStatus?: string | null;
  draft?: boolean;
};

export type WireImMessage = {
  id?: string;
  conversationId?: string;
  sequence?: number;
  senderAccountId?: string | null;
  clientMessageId?: string | null;
  kind?: string;
  text?: string;
  image?: {
    mediaId?: string | null;
    url?: string;
    expiresAt?: string | null;
    width?: number | null;
    height?: number | null;
  } | null;
  status?: string;
  juggleMessageId?: string | null;
  sentAt?: string;
};

export type WireImConversation = {
  id?: string;
  type?: string;
  routeId?: string | null;
  title?: string;
  peer?: {
    accountId?: string;
    displayName?: string;
    avatarUrl?: string | null;
  } | null;
  status?: string;
  canSend?: boolean;
  unreadCount?: number;
  lastMessage?: WireImMessage | null;
  lastMessageAt?: string | null;
};

export type WireInboxItem = {
  id?: string;
  category?: string;
  eventType?: string;
  title?: string;
  summary?: string;
  targetType?: string | null;
  targetId?: string | null;
  occurredAt?: string;
  read?: boolean;
};

export type WireMembershipTrack = {
  code?: string;
  name?: string;
  iconKey?: string | null;
  active?: boolean;
  points?: number;
  level?: number;
  overflow?: number;
  nextGap?: number | null;
  display?: string | null;
  maxLevelAt?: string | null;
  thresholds?: number[];
};

export type WireMembership = {
  tracks?: WireMembershipTrack[];
  ruleVersion?: number | null;
  total?: {
    points?: number;
    level?: number;
    nextGap?: number | null;
    display?: string | null;
    maxLevelAt?: string | null;
    thresholds?: number[];
  };
  featuredBadges?: string[];
  featuredMode?: string;
  certifications?: Array<{
    code?: string;
    name?: string;
    iconKey?: string | null;
  }>;
  updatedAt?: string | null;
};

export type WireMembershipUnit = {
  id?: string;
  trackCode?: string;
  unitType?: string;
  status?: string;
  points?: number;
  reason?: string;
  createdAt?: string;
  updatedAt?: string;
};

export type WireTipOptions = {
  types?: Array<{
    type?: string;
    name?: string;
    title?: string;
    nameRequired?: boolean;
    body?: { min?: number; max?: number };
    images?: { min?: number; max?: number };
  }>;
  diningReasons?: Array<{ code?: string; name?: string }>;
  maxDiningReasons?: number;
  venueCategories?: Array<{ code?: string; name?: string }>;
  diningVideoSlots?: Array<{ code?: string; name?: string }>;
  video?: {
    maxBytes?: number;
    maxDurationMs?: number;
    maxPerTip?: number;
    mimeTypes?: string[];
  };
};

export type WireTipPlace = {
  mapPoiId?: string;
  name?: string;
  address?: string | null;
  location?: WireLatLng;
  category?: string | null;
  distanceM?: number | null;
  selectionToken?: string;
};

export type WireTipVideo = {
  videoId?: string;
  state?: string;
  partSizeBytes?: number;
  totalParts?: number;
  uploadedParts?: number[];
  durationMs?: number | null;
  failReason?: string | null;
  coverUrl?: string | null;
  playUrl?: string | null;
};

export type WireTip = {
  id?: string;
  type?: string;
  cityCode?: string;
  name?: string | null;
  address?: string | null;
  location?: WireLatLng;
  mapPoiId?: string | null;
  body?: string;
  details?: Record<string, unknown>;
  status?: string;
  reviewNote?: string | null;
  reviewedAt?: string | null;
  resubmissionOfId?: string | null;
  resubmissionId?: string | null;
  canResubmit?: boolean;
  images?: Array<{ mediaId?: string; url?: string | null }>;
  imageUrlExpiresAt?: string | null;
  videos?: Array<{
    videoId?: string;
    slot?: string | null;
    durationMs?: number | null;
    coverUrl?: string | null;
    playUrl?: string | null;
  }>;
  createdAt?: string;
};

/** 需求 29:路线上记的一笔已付订单。 */
export type WireRouteOrder = {
  orderNo?: string;
  nodeSortOrder?: number | null;
  dealName?: string;
  quantity?: number;
  paidCents?: number;
  status?: string;
  refundedCents?: number | null;
  note?: string | null;
  createdAt?: string | null;
};

export type WireRouteOrders = {
  items?: WireRouteOrder[];
  totalPaidCents?: number;
};

export type WireRouteSettlement = {
  accountId?: string;
  displayName?: string;
  amountCents?: number;
  status?: string;
  claimedAt?: string | null;
  confirmedAt?: string | null;
};

export type WireRouteSplit = {
  costMode?: string;
  splitStatus?: string | null;
  maxParticipants?: number | null;
  memberCount?: number;
  pricePerPersonCents?: number | null;
  totalPaidCents?: number;
  orders?: WireRouteOrder[];
  settlements?: WireRouteSettlement[];
};

/** AI 形象一次生成(GET/POST /account/persona,后端 docs/persona.md)。 */
export type WirePersona = {
  id?: string;
  mode?: string | null;
  status?: string | null;
  avatarMediaId?: string | null;
  imageUrl?: string | null;
  createdAt?: string | null;
  completedAt?: string | null;
};

export type WirePersonaState = {
  latest?: WirePersona | null;
  remainingToday?: number | null;
  available?: boolean | null;
};
