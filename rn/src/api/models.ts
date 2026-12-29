/**
 * 业务页看到的数据,照 Compose 的 `BizModels.kt`(app/.../ui/biz/BizModels.kt):同名、同字段、同默认值。
 * 由 ./bizApi.ts 从后端原始形状(./wire.ts)转过来;页面只认这里的类型。
 * 枚举在 Kotlin 里是 enum class,这里写成字符串字面量联合(值取 Kotlin 的 name),标签放在同名的常量表里。
 */

export type PlaceSort = 'Recommend' | 'Distance' | 'Rating' | 'Popular';
export const PLACE_SORTS: ReadonlyArray<{
  value: PlaceSort;
  wire: string;
  label: string;
}> = [
  { value: 'Recommend', wire: 'recommend', label: '推荐' },
  { value: 'Distance', wire: 'distance', label: '离我最近' },
  { value: 'Rating', wire: 'rating', label: '口碑最好' },
  { value: 'Popular', wire: 'popular', label: '人气最高' },
];

export type SpotType = 'Scenic' | 'Hotel';
export const SPOT_TYPE_LABEL: Record<SpotType, string> = {
  Scenic: '景区',
  Hotel: '酒店',
};

export type FavoriteType = 'SHOP' | 'SCENIC' | 'HOTEL' | 'ROUTE';

export type GeoPoint = { lat: number; lng: number };
/** 城市:code 是地点接口的城市参数(如 wuhan);center 是市中心,只用来按定位挑最近的城市,页面不显示。 */
export type City = { code: string; name: string; center?: GeoPoint };

export type ShopItem = {
  id: string;
  name: string;
  category: string | null;
  district: string | null;
  businessArea: string | null;
  address: string | null;
  distanceM: number | null;
  avgPrice: number | null;
  rating: number | null;
  oneLiner: string | null;
  coverUrl: string | null;
  features: string[];
  dealSummary: string | null;
  /** 精选榜单里运营写的推荐语;别的列表没有。 */
  note: string | null;
};

export type CurationRef = { id: string; title: string };

export type ShopInfo = {
  location?: GeoPoint | null;
  shop: ShopItem;
  openingHours: string | null;
  tel: string | null;
  photos: string[];
  profile: string | null;
  brand: string | null;
  curationLists: CurationRef[];
  videoCount: number;
};

/** 商家录入的菜单;categoryId 为 null 是未分类。 */
export type MenuDish = {
  id: string;
  categoryId: string | null;
  name: string;
  description: string | null;
  priceCents: number | null;
  originalPriceCents: number | null;
  imageUrl: string | null;
  tags: string[];
  recommended: boolean;
  soldOut: boolean;
};
export type ShopMenu = {
  categories: { id: string; name: string }[];
  items: MenuDish[];
};

export type DealItem = {
  id: string;
  title: string;
  sellPrice: number | null;
  originalPrice: number | null;
  validity: string | null;
  imageUrl: string | null;
  webUrl: string | null;
  appUrl: string | null;
};

export type SpotItem = {
  type: SpotType;
  id: string;
  name: string;
  category: string | null;
  /** 景区 A 级(5A)或酒店品牌。 */
  level: string | null;
  district: string | null;
  address: string | null;
  rating: number | null;
  distanceM: number | null;
  coverUrl: string | null;
  isFree: boolean | null;
};

/** 景区里的点位种类:打卡、拍照、看点(入口、设施等不在详情页列)。 */
export type CheckinKind = 'checkin' | 'photo' | 'sight';

/** 景区里的一个打卡点(详情接口 spots[] 过滤后)。 */
export type CheckinSpot = {
  name: string;
  kind: CheckinKind;
  location: GeoPoint | null;
  tip: string | null;
};

export type SpotInfo = {
  spot: SpotItem;
  /** 景区中心点(算打卡点距离用);没有为 null。 */
  location: GeoPoint | null;
  /** 打卡点:只留 checkin / photo / sight,先打卡再看点再拍照,同类按接口顺序;按名称去重。 */
  checkins: CheckinSpot[];
  tel: string | null;
  openingHours: string | null;
  ticketNote: string | null;
  reservation: string | null;
  intro: string | null;
  tags: string[];
  photos: string[];
};

export type CurationItem = {
  id: string;
  title: string;
  cityCode: string | null;
  shopCount: number;
  startsAt: string | null;
  endsAt: string | null;
};

export type RouteNodeItem = {
  title: string;
  type: string | null;
  startAt: string | null;
  durationMin: number | null;
  note: string | null;
  transportMode: string | null;
  transportMin: number | null;
  coverUrl: string | null;
  lat: number | null;
  lng: number | null;
  sortOrder: number;
  placeId: string | null;
  address: string | null;
  hoursSource: string | null;
  prepaid: boolean;
  /** 店铺站点推荐的团购;点开只走后端给的美团联盟链接。 */
  deal: RouteStopDeal | null;
};

export type RouteStopDeal = {
  title: string;
  price: number | null;
  originalPrice: number | null;
  webUrl: string | null;
  appUrl: string | null;
  /** 发起人已付款(记过这一站未全额退款的订单)。 */
  paid: boolean;
};

/** 自定义地点(库外的店,需求 25):没有店铺页可进。 */
export const isCustomNode = (n: Pick<RouteNodeItem, 'type' | 'placeId'>) =>
  n.type?.toUpperCase() === 'CUSTOM' || n.placeId == null;

/** 费用方式(需求 29):各自付 / 发起人代买、大家 AA。 */
export type CostMode = 'SELF_PAY' | 'ORGANIZER_PAYS';
/** 拼单状态:招募中 / 已成团 / 未成团。 */
export type SplitStatus = 'COLLECTING' | 'FORMED' | 'FAILED';

/** 路线列表排序(R9a,同功能网址「今日路线」四个页签)。 */
export type RouteSort = 'recommended' | 'latest' | 'departure' | 'popular';

export type RouteItem = {
  id: string;
  title: string;
  cityName: string | null;
  date: string | null;
  description: string | null;
  status: string | null;
  recruitmentStatus: string | null;
  meetingName: string | null;
  maxParticipants: number | null;
  /** 规划时的人数(含发起人):发布页人数默认值用 */
  plannedPartySize?: number | null;
  memberCount: number;
  applyDeadlineAt: string | null;
  requiresApproval: boolean;
  coverUrl: string | null;
  nodes: RouteNodeItem[];
  ownerId: string | null;
  departureAt: string | null;
  estimatedEndAt: string | null;
  requirements: string | null;
  publishedAt: string | null;
  meetingNote: string | null;
  costMode: CostMode;
  pricePerPersonCents: number | null;
  splitStatus: SplitStatus | null;
  formedAt: string | null;
  /** 每人价格区间(分);null = 没定价格,价格块整块不显示。 */
  displayPrice: { min: number; max: number } | null;
  hostName: string | null;
  hostAvatarUrl: string | null;
  /** 发起人会员展示等级 0–7;没有为 null。 */
  hostLevel: number | null;
  /** 卡片标签(后端已去重,最多 4 个)。 */
  tags: string[];
  /** 路线总距离(公里),null = 后端没算出来。 */
  distanceKm: number | null;
  /** 发起人之外已加入成员的头像(最多 3 个,没头像的不占位);发起人头像用 hostAvatarUrl。 */
  memberAvatarUrls: string[];
};

/** 还没发布:AI 生成或保存的草稿(同 RouteItem.isDraft)。 */
export const isDraftRoute = (r: Pick<RouteItem, 'status'>): boolean =>
  r.status === 'DRAFT' || r.status === 'SAVED';

export type RouteViewer = {
  actions: string[];
  applicationId: string | null;
  applicationStatus: string | null;
  role: string | null;
  /** 已转账的成员退出前先给看的话;没有为 null。 */
  leaveWarning: string | null;
};

export type RouteSummaryItem = {
  durationMin: number | null;
  distanceKm: number | null;
  nodeCount: number;
};

export type RouteInfo = {
  route: RouteItem;
  /** 没登录为 null。 */
  viewer: RouteViewer | null;
  summary: RouteSummaryItem | null;
  /** 安排依据(为什么这样安排):只有发起人有,别人为 null。 */
  planning: RoutePlanning | null;
};

export type RoutePlanning = {
  userWords: string | null;
  wishes: string | null;
  partySize: number | null;
  timeWindow: string | null;
  budgetYuan: number | null;
  defaults: string[];
};

export type MapPoint = {
  sortOrder: number;
  title: string;
  lat: number;
  lng: number;
};

/** 地图上一段线怎么走(决定颜色、虚线和交通图标),同小程序 legendKey。 */
export type MapLineMode =
  | 'walking'
  | 'transit'
  | 'subway'
  | 'bicycling'
  | 'driving';

/** 地图上的一段线:相邻两站之间按乘车方式拆开的一截,[lng, lat]。 */
export type MapLine = {
  mode: MapLineMode;
  /** 乘车段的线路名(如「地铁2号线」),其他为 null */
  line: string | null;
  path: Array<[number, number]>;
};

export type RouteMapInfo = {
  points: MapPoint[];
  /** [lng, lat] 折线。 */
  path: Array<[number, number]> | null;
  pathSource: string | null;
  /** 分段的线(按段分色画);旧后端没有 legs 分段时整条 path 当一段公交。 */
  lines: MapLine[];
};

export type ApplicationItem = {
  id: string;
  applicantId: string;
  applicantName: string;
  /** 报名人头像(签名地址),没有为 null */
  applicantAvatarUrl: string | null;
  message: string | null;
  status: string;
  rejectReason: string | null;
  createdAt: string | null;
};

export type MemberItem = {
  accountId: string;
  displayName: string;
  /** 头像(签名地址),没有为 null */
  avatarUrl: string | null;
  role: string;
  joinedAt: string | null;
};

export type PublishForm = {
  maxParticipants: number;
  meetingName: string;
  meetingLat: number;
  meetingLng: number;
  meetingAt: string;
  applyDeadlineAt: string;
  requirements?: string | null;
  requiresApproval?: boolean;
  meetingNote?: string | null;
  costMode?: CostMode;
  prepaidStops?: number[];
  pricePerPersonCents?: number | null;
};

export type RouteOrderItem = {
  orderNo: string;
  nodeSortOrder: number | null;
  dealName: string;
  quantity: number;
  paidCents: number;
  status: string;
};

export type SettlementStatus = 'PENDING' | 'CLAIMED' | 'CONFIRMED';

export type SettlementItem = {
  accountId: string;
  displayName: string;
  amountCents: number;
  status: string;
  claimedAt: string | null;
  confirmedAt: string | null;
};

export type RouteSplitInfo = {
  costMode: CostMode;
  splitStatus: SplitStatus | null;
  maxParticipants: number | null;
  memberCount: number;
  pricePerPersonCents: number | null;
  totalPaidCents: number;
  orders: RouteOrderItem[];
  settlements: SettlementItem[];
};

export type ReportReason =
  | 'SPAM'
  | 'PORN'
  | 'ABUSE'
  | 'FRAUD'
  | 'ILLEGAL'
  | 'OTHER';
export const REPORT_REASON_LABEL: Record<ReportReason, string> = {
  SPAM: '垃圾广告',
  PORN: '色情低俗',
  ABUSE: '辱骂骚扰',
  FRAUD: '诈骗',
  ILLEGAL: '违法违规',
  OTHER: '其他',
};

export type TripItem = {
  route: RouteItem;
  role: string;
  applicationStatus: string | null;
  draft: boolean;
};

export type Counts = { following: number; followers: number; friends: number };
export type Relation = { following: boolean; followedBy: boolean };
/** 互相关注 = 晃友。 */
export const isFriends = (r: Relation): boolean => r.following && r.followedBy;

export type UserInfo = {
  accountId: string;
  displayName: string;
  avatarUrl: string | null;
  /** 主页封面(PROFILE_COVER 签名地址);没设为 null,画 App 内置默认封面。 */
  coverUrl: string | null;
  signature: string | null;
  tags: string[];
  /** 性别(MALE / FEMALE);个性标签页据此画「性别标签」。 */
  gender: 'MALE' | 'FEMALE' | null;
  /** 主页不显示性别标签。 */
  genderTagHidden: boolean;
  /** 年代两位数("00" 即 00 后);具体生日不对外。 */
  birthDecade: string | null;
  /** 完整生日 YYYY-MM-DD,只有看自己(编辑资料)时有。 */
  birthday?: string | null;
  region: UserRegion | null;
  level: number | null;
  /** 已佩戴的勋章(按佩戴顺序),别人主页、路线发起人行画在等级徽章后面。 */
  featuredBadges: FeaturedBadge[];
  counts: Counts;
  relation: Relation;
};

/** 佩戴的勋章:线 code + 等级(认证没有等级,为 null)。 */
export type FeaturedBadge = { code: string; level: number | null };

/** 所在地:国内带最细一级编号,海外只有国家名;text 是展示文案。 */
export type UserRegion = {
  type: 'MAINLAND' | 'OVERSEAS';
  /** 国内最细一级(区县或市)的编号。 */
  code: string | null;
  cityName: string | null;
  countryName: string | null;
  text: string;
};

/** 地区选择器节点。 */
export type RegionNode = { code: string; name: string; children: RegionNode[] };

export type UserItem = {
  accountId: string;
  displayName: string;
  avatarUrl: string | null;
  signature: string | null;
  level: number | null;
  relation: Relation;
};

export type FollowKind = 'Following' | 'Followers' | 'Friends';
export const FOLLOW_KIND_LABEL: Record<FollowKind, string> = {
  Following: '关注',
  Followers: '粉丝',
  Friends: '晃友',
};

export type FavoriteItem = {
  type: FavoriteType;
  targetId: string;
  title: string | null;
  coverUrl: string | null;
  /** 收藏时间(ISO);旧数据没有为 null。 */
  createdAt: string | null;
};

export type ConversationItem = {
  id: string;
  title: string;
  peerAccountId: string | null;
  avatarUrl: string | null;
  preview: string | null;
  lastAt: string | null;
  unread: number;
  canSend: boolean;
};

export type MessageItem = {
  id: string | null;
  clientMessageId: string | null;
  senderAccountId: string | null;
  sequence: number;
  text: string;
  imageUrl: string | null;
  imageMediaId: string | null;
  sentAt: string | null;
  juggleMessageId: string | null;
};

export type InboxEntry = {
  id: string;
  title: string;
  summary: string | null;
  occurredAt: string | null;
  read: boolean;
  /** 点开去哪(BizPage 编码,交给 nav.open);不跳转为 null。 */
  target: string | null;
};

// ---------- 会员 ----------

export type TrackInfo = {
  code: string;
  name: string;
  points: number;
  level: number;
  /** 后端给的「L3」(老后端「LV3」,取数时已规范成 L3)「顶级·2」。 */
  display: string;
  /** null 表示已到顶。 */
  nextGap: number | null;
  active: boolean;
  thresholds: number[];
  maxLevelAt: string | null;
};

export type CertInfo = { code: string; name: string };

export type MembershipInfo = {
  total: TrackInfo;
  tracks: TrackInfo[];
  certifications: CertInfo[];
  featured: string[];
  featuredManual: boolean;
  /** 0.7.2 契约 I-4:成长线规则版本(2 = 2026-12 新规则,旧等级已清零);老服务端不给为 undefined。 */
  ruleVersion?: number | null;
};

export type UnitItem = {
  id: string;
  trackCode: string;
  points: number;
  valid: boolean;
  reason: string;
  createdAt: string | null;
};

// ---------- 情报站 ----------

export type TipKind = 'Dining' | 'Fun' | 'Photo';
export const TIP_KINDS: ReadonlyArray<{
  kind: TipKind;
  wire: string;
  label: string;
  slogan: string;
}> = [
  {
    kind: 'Dining',
    wire: 'DINING_RADAR',
    label: '干饭雷达',
    slogan: '推荐宝藏店铺',
  },
  {
    kind: 'Fun',
    wire: 'FUN_DETECTIVE',
    label: '乐子侦探',
    slogan: '推荐好玩去处',
  },
  {
    kind: 'Photo',
    wire: 'PHOTO_SPOT_HUNTER',
    label: '机位猎手',
    slogan: '分享我的机位',
  },
];
export const tipKindOf = (wire: string | null | undefined): TipKind | null =>
  TIP_KINDS.find(k => k.wire === wire)?.kind ?? null;
export const tipWire = (kind: TipKind): string =>
  TIP_KINDS.find(k => k.kind === kind)!.wire;

export type TipRule = {
  kind: TipKind;
  title: string;
  nameRequired: boolean;
  bodyMin: number;
  bodyMax: number;
  imagesMin: number;
  imagesMax: number;
};

export type CodeName = { code: string; name: string };

export type TipOptionsInfo = {
  rules: TipRule[];
  reasons: CodeName[];
  maxReasons: number;
  categories: CodeName[];
  /** 干饭雷达视频的拍摄建议格(9 个,只是提示)。 */
  videoSlots: CodeName[];
  /** 视频规则(只有干饭雷达,选填)。 */
  video: {
    maxBytes: number;
    maxDurationMs: number;
    maxPerTip: number;
    mimeTypes: string[];
  };
};

/** 搜索选地点的一条候选(GET /v1/tips/places);提交时把 selectionToken 带回。 */
export type TipPlace = {
  mapPoiId: string;
  name: string;
  address: string | null;
  lat: number;
  lng: number;
  category: string | null;
  distanceM: number | null;
  selectionToken: string;
};

/** 投稿视频上传会话(POST /v1/tips/videos 等)。 */
export type TipVideoState =
  | 'UPLOADING'
  | 'PROCESSING'
  | 'READY'
  | 'FAILED'
  | 'REMOVED';
export type TipVideoSession = {
  videoId: string;
  state: TipVideoState;
  partSizeBytes: number;
  totalParts: number;
  uploadedParts: number[];
  durationMs: number | null;
  failReason: string | null;
  coverUrl: string | null;
  playUrl: string | null;
};

/** 投稿里的一个视频(详情)。 */
export type TipVideo = {
  videoId: string;
  slot: string | null;
  durationMs: number | null;
  coverUrl: string | null;
  playUrl: string | null;
};

export type TipSpot = { lat: number; lng: number; address: string | null };

/** 随类型变化的字段;金额单位是分。 */
export type TipDetails = {
  reasonCodes: string[];
  perPersonCents: number | null;
  recommendedDishes: string | null;
  categoryCode: string | null;
  ticketCents: number | null;
  bestTime: string | null;
};

export type TipItem = {
  id: string;
  kind: TipKind | null;
  name: string | null;
  address: string | null;
  body: string;
  /** SUBMITTED / REVIEWING / ADOPTED / REJECTED / DUPLICATE。 */
  status: string;
  createdAt: string | null;
  reviewNote: string | null;
  reviewedAt: string | null;
  canResubmit: boolean;
  resubmissionId: string | null;
  resubmissionOfId: string | null;
  images: Array<{ mediaId: string; url: string | null }>;
  videos: TipVideo[];
  details: TipDetails;
  cityCode: string | null;
  spot: TipSpot | null;
};

export type TipSubmission = {
  kind: TipKind;
  cityCode: string;
  name: string | null;
  spot: TipSpot;
  body: string;
  imageMediaIds: string[];
  details: TipDetails;
  resubmissionOfId?: string | null;
  /** 干饭雷达:选中的店的候选凭证(地址、坐标、店名以它为准)。 */
  poiSelectionToken?: string | null;
  /** 干饭雷达视频(选填)。 */
  videos?: Array<{ videoId: string; slot: string | null }>;
};

/** AI 形象:FACE 用自拍,RANDOM 随机虚构一个人。 */
export type PersonaMode = 'FACE' | 'RANDOM';
export type PersonaStatus = 'QUEUED' | 'PROCESSING' | 'READY' | 'FAILED';

export type PersonaItem = {
  id: string;
  mode: PersonaMode;
  status: PersonaStatus;
  /** 只有 READY 有:PATCH /account/me {avatarMediaId} 即换成这张。 */
  avatarMediaId: string | null;
  /** 只有 READY 有,1 小时签名地址。 */
  imageUrl: string | null;
  createdAt: string | null;
  completedAt: string | null;
};

export type PersonaInfo = {
  latest: PersonaItem | null;
  /** 今天(北京时间)还能生成几次。 */
  remainingToday: number;
  /** 后端生图服务是否可用;false 时发起会 503。 */
  available: boolean;
};
