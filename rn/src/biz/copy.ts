/**
 * 业务页上的说法与格式化,逐条照 Compose 的 `BizCopy` / `ProfileRules`(app/.../ui/biz/BizCopy.kt),纯函数,单测覆盖。
 * 闲晃业务目前只有中文界面;时间一律按北京时间(Asia/Shanghai,UTC+8、无夏令时)算,不看手机时区,和 Compose 一致。
 */
import type {
  CurationItem,
  Relation,
  RouteItem,
  ShopItem,
  SpotItem,
  TrackInfo,
  TripItem,
} from '../api/models';
import { isDraftRoute } from '../api/models';

export const COMING_SOON = '即将上线，敬请期待';
export const DRAFT = '草稿';
export const NO_DATE = '未定日期';
export const TBD = '待确认';

const SHANGHAI_OFFSET_MS = 8 * 3600 * 1000;
const DAY_MS = 24 * 3600 * 1000;

/** ISO 时刻 → 北京时间的年月日时分;读不出为 null。 */
export function shanghai(iso: string | null | undefined): {
  year: number;
  month: number;
  day: number;
  hour: number;
  minute: number;
  /** 北京时间的「第几天」(1970-01-01 起),比较今天、明天用。 */
  epochDay: number;
} | null {
  if (!iso) {
    return null;
  }
  // 只认带时间的 ISO(和 Instant.parse 一样);纯日期不算时刻
  if (!/T/.test(iso)) {
    return null;
  }
  const t = Date.parse(iso);
  if (Number.isNaN(t)) {
    return null;
  }
  return fromMillis(t);
}

function fromMillis(t: number) {
  const d = new Date(t + SHANGHAI_OFFSET_MS);
  return {
    year: d.getUTCFullYear(),
    month: d.getUTCMonth() + 1,
    day: d.getUTCDate(),
    hour: d.getUTCHours(),
    minute: d.getUTCMinutes(),
    epochDay: Math.floor((t + SHANGHAI_OFFSET_MS) / DAY_MS),
  };
}

const pad2 = (n: number) => String(n).padStart(2, '0');

/** 一位小数(去掉多余的 .0 由调用方决定)。 */
const fixed1 = (v: number) => v.toFixed(1);
/** 「2.0」写「2」。 */
const trim1 = (v: number) => fixed1(v).replace(/\.0$/, '');

/** 1234 米写「1.2km」,不到一公里写「850m」。 */
export function distance(m: number | null | undefined): string | null {
  if (m == null || m < 0) {
    return null;
  }
  return m < 1000 ? `${Math.round(m)}m` : `${fixed1(m / 1000)}km`;
}

/** 人均价:整数不带小数。 */
export function price(v: number | null | undefined): string | null {
  if (v == null || !(v > 0)) {
    return null;
  }
  return Number.isInteger(v) ? String(v) : fixed1(v);
}

export function rating(v: number | null | undefined): string | null {
  return v != null && v > 0 ? fixed1(v) : null;
}

const nonBlank = (s: string | null | undefined): s is string =>
  s != null && s.trim() !== '';

/** 店铺卡上「类别 · 商圈 · 距离」那一行(商圈没有用区)。 */
export function shopLocation(s: ShopItem): string {
  const area = nonBlank(s.businessArea)
    ? s.businessArea
    : nonBlank(s.district)
    ? s.district
    : null;
  return [nonBlank(s.category) ? s.category : null, area, distance(s.distanceM)]
    .filter(nonBlank)
    .join(' · ');
}

/** 店铺卡上的标签:匹配特点优先,最多两个。 */
export function shopTags(s: ShopItem): string[] {
  return s.features.filter(nonBlank).slice(0, 2);
}

export function spotLine(s: SpotItem): string {
  return [s.level, s.category, s.district, distance(s.distanceM)]
    .filter(nonBlank)
    .join(' · ');
}

/** 路线的名额:「已报 3/8」,不限人数时「已报 3 人」。 */
export function seats(r: RouteItem): string {
  return r.maxParticipants != null
    ? `已报 ${r.memberCount}/${r.maxParticipants}`
    : `已报 ${r.memberCount} 人`;
}

export function recruitment(status: string | null | undefined): string | null {
  switch (status) {
    case 'OPEN':
      return '招募中';
    case 'FULL':
      return '已满员';
    case 'CLOSED':
      return '已截止';
    default:
      return null;
  }
}

/** 路线状态:草稿、已发布(有招募状态时用招募状态)、已取消、已下架。 */
export function routeStatus(
  status: string | null | undefined,
  recruitmentStatus?: string | null,
): string | null {
  switch (status) {
    case 'DRAFT':
    case 'SAVED':
      return DRAFT;
    case 'PUBLISHED':
      return recruitment(recruitmentStatus) ?? '已发布';
    case 'CANCELLED':
      return '已取消';
    case 'OFFLINE':
      return '已下架';
    case 'ONGOING':
      return '进行中';
    case 'FINISHED':
      return '已结束';
    default:
      return recruitment(recruitmentStatus);
  }
}

/** 对话里路线大卡的一行:「武汉 · 2026-11-08 · 5 个地点」;没日期写「未定日期」。 */
export function routeCardLine(
  cityName: string | null | undefined,
  date: string | null | undefined,
  stopCount: number | null | undefined,
): string {
  return [
    nonBlank(cityName) ? cityName : null,
    nonBlank(date) ? date : NO_DATE,
    stopCount != null && stopCount > 0 ? `${stopCount} 个地点` : null,
  ]
    .filter(nonBlank)
    .join(' · ');
}

/** 时长:不到一小时「约45分钟」,否则「约2.5小时」;没有为「待确认」。 */
export function duration(min: number | null | undefined): string {
  if (min == null || min <= 0) {
    return TBD;
  }
  return min < 60 ? `约${min}分钟` : `约${trim1(min / 60)}小时`;
}

/** 距离:后端给的是相邻节点直线距离之和,所以加「直线」。 */
export function routeDistance(km: number | null | undefined): string {
  return km == null || km < 0 ? TBD : `直线约${trim1(km)}公里`;
}

/** 集合时间:今天「今日 09:30」,明天「明日 09:30」,别的「11月8日 09:30」;没有为「待确认」。 */
export function meetingTime(
  iso: string | null | undefined,
  now: number = Date.now(),
): string {
  const t = shanghai(iso);
  if (!t) {
    return TBD;
  }
  const days = t.epochDay - fromMillis(now).epochDay;
  const hm = `${pad2(t.hour)}:${pad2(t.minute)}`;
  if (days === 0) {
    return `今日 ${hm}`;
  }
  if (days === 1) {
    return `明日 ${hm}`;
  }
  return `${t.month}月${t.day}日 ${hm}`;
}

/** ISO 时刻的「09:30」;没有或读不出为 null。 */
export function clock(iso: string | null | undefined): string | null {
  const t = shanghai(iso);
  return t ? `${pad2(t.hour)}:${pad2(t.minute)}` : null;
}

/** 交通方式(从上一站过来)。 */
export function transport(mode: string | null | undefined): string | null {
  switch (mode?.toLowerCase()) {
    case 'walk':
    case 'walking':
      return '步行';
    case 'transit':
    case 'bus':
    case 'subway':
      return '公交地铁';
    case 'drive':
    case 'driving':
    case 'taxi':
      return '驾车';
    case 'ride':
    case 'riding':
    case 'bike':
      return '骑行';
    default:
      return null;
  }
}

/** 两站之间的一行:「步行 约12分钟」;都没有为 null。 */
export function leg(
  mode: string | null | undefined,
  minutes: number | null | undefined,
): string | null {
  const parts = [
    transport(mode),
    minutes != null && minutes > 0 ? `约${minutes}分钟` : null,
  ].filter(nonBlank);
  return parts.length ? parts.join(' ') : null;
}

/** 「3小时前发布」;没有发布时间为 null。 */
export function publishedAgo(
  iso: string | null | undefined,
  now: number = Date.now(),
): string | null {
  if (!iso) {
    return null;
  }
  const at = Date.parse(iso);
  if (Number.isNaN(at)) {
    return null;
  }
  const min = Math.max(0, Math.floor((now - at) / 60000));
  if (min < 1) {
    return '刚刚发布';
  }
  if (min < 60) {
    return `${min}分钟前发布`;
  }
  if (min < 1440) {
    return `${Math.floor(min / 60)}小时前发布`;
  }
  return `${Math.floor(min / 1440)}天前发布`;
}

export function applicationLabel(
  status: string | null | undefined,
): string | null {
  switch (status) {
    case 'PENDING':
      return '待审核';
    case 'APPROVED':
      return '已通过';
    case 'REJECTED':
      return '未通过';
    case 'WITHDRAWN':
      return '已撤回';
    case 'EXPIRED':
      return '已过期';
    case 'CANCELLED':
      return '已取消';
    default:
      return null;
  }
}

export function tripRole(
  role: string,
  applicationStatus: string | null,
): string {
  if (role === 'OWNER') {
    return '我发起的';
  }
  if (role === 'MEMBER') {
    return '已加入';
  }
  return applicationLabel(applicationStatus) ?? '已报名';
}

/** 我的行程卡上的徽标:草稿写「草稿」,其余按角色。 */
export function tripBadge(t: TripItem): string {
  return t.draft || isDraftRoute(t.route)
    ? DRAFT
    : tripRole(t.role, t.applicationStatus);
}

/** 关注按钮上的字。 */
export function followLabel(r: Relation): string {
  if (r.following && r.followedBy) {
    return '互相关注';
  }
  if (r.following) {
    return '已关注';
  }
  if (r.followedBy) {
    return '回关';
  }
  return '关注';
}

/** 计数:过万写「1.2万」。 */
export function count(n: number): string {
  return n >= 10000 ? `${fixed1(n / 10000)}万` : String(n);
}

/** 会话列表和消息盒子里的时间:今天写时刻,昨天写「昨天」,今年写月日,更早写年月日。 */
export function shortTime(
  iso: string | null | undefined,
  now: number = Date.now(),
): string {
  const t = shanghai(iso);
  if (!t) {
    return '';
  }
  const today = fromMillis(now);
  const days = today.epochDay - t.epochDay;
  if (days <= 0) {
    return `${t.hour}:${pad2(t.minute)}`;
  }
  if (days === 1) {
    return '昨天';
  }
  if (t.year === today.year) {
    return `${t.month}月${t.day}日`;
  }
  return `${t.year}/${t.month}/${t.day}`;
}

/** 精选卡片的一行:「12 家店 · 至 11月30日」(没有截止只写家数)。 */
export function curationLine(c: CurationItem): string {
  const end = shanghai(c.endsAt);
  return [`${c.shopCount} 家店`, end ? `至 ${end.month}月${end.day}日` : null]
    .filter(nonBlank)
    .join(' · ');
}

/** ISO 时刻写成「11月8日 09:30」;只有日期的原样。 */
export function dateTime(iso: string | null | undefined): string | null {
  if (!iso || !iso.trim()) {
    return null;
  }
  const t = shanghai(iso);
  if (!t) {
    return iso;
  }
  return `${t.month}月${t.day}日 ${pad2(t.hour)}:${pad2(t.minute)}`;
}

/** ISO 时刻的日期「2026/11/7」。 */
export function day(iso: string | null | undefined): string | null {
  const t = shanghai(iso);
  return t ? `${t.year}/${t.month}/${t.day}` : null;
}

/** 成长线下面一行:「再得 12 分升级」,到顶「已到顶级」。 */
export function nextLevel(t: TrackInfo): string {
  if (t.nextGap == null) {
    return '已到顶级';
  }
  return t.nextGap <= 0 ? '马上升级' : `再得 ${t.nextGap} 分升级`;
}

/** 进度条:按「已有 / (已有 + 还差)」估;没分时为 0。 */
export function progress(points: number, gap: number): number {
  if (points <= 0) {
    return 0;
  }
  return Math.min(1, Math.max(0, points / (points + Math.max(0, gap))));
}

/**
 * 个性标签目录,照线上小程序 subpackages/account/tags/screen.ts 的 TAG_CATEGORIES(顺序、文案一致)。
 * `limited` 的四类(性格、出行、口味、日常)合计最多 [ProfileRules.PRESET_LIMITED_MAX] 个;
 * 后端只存一个字符串数组,分类由前端按目录判断,自定义标签不占这 8 个。
 */
export const TAG_CATEGORIES: ReadonlyArray<{
  id: string;
  title: string;
  limited: boolean;
  labels: readonly string[];
}> = [
  {
    id: 'personality',
    title: '性格相处',
    limited: true,
    labels: [
      '熟了话多',
      '不冷场选手',
      '守时达人',
      '偶尔发呆',
      '轻微社恐',
      '完美主义',
    ],
  },
  {
    id: 'travel',
    title: '出行习惯',
    limited: true,
    labels: [
      '旅行特种兵',
      '说走就走',
      '攻略控',
      '错峰出游',
      '海边优先',
      '山里吸氧',
      '雪场常客',
      '潜水达人',
      '周末短途',
    ],
  },
  {
    id: 'food',
    title: '口味档案',
    limited: true,
    labels: [
      '新店尝鲜',
      '夜宵雷达',
      '无辣不欢',
      '咖啡控',
      '奶茶去冰',
      '不要香菜',
      '漂亮饭',
      '甜品脑袋',
      '海鲜必吃',
    ],
  },
  {
    id: 'rhythm',
    title: '日常节奏',
    limited: true,
    labels: ['早起派', '熬夜党', '假期不宅', '午后有空', '慢悠悠'],
  },
  {
    id: 'buddy',
    title: '结伴偏好',
    limited: false,
    labels: [
      '神仙拍摄',
      '逛累就歇',
      '探路先锋',
      '专业苦力',
      '边吃边逛',
      '佛系跟随',
      '预算相近',
    ],
  },
  {
    id: 'hobby',
    title: '兴趣偏好',
    limited: false,
    labels: [
      '徒步爬坡',
      '露营野炊',
      '二次元',
      '铲屎官',
      '桌游高手',
      '赛博算命',
      '手作花艺',
      '灵魂歌手',
    ],
  },
];

const LIMITED_TAGS = new Set(
  TAG_CATEGORIES.filter(c => c.limited).flatMap(c => c.labels),
);

/**
 * 主页上画的标签:性别(没隐藏时)在前,再是个性标签;同小程序 profileTagView。
 * 年龄段、城市标签小程序也有,等主页接上生日 / 地区再加。
 */
export function profileTags(u: {
  tags: readonly string[];
  gender: 'MALE' | 'FEMALE' | null;
  genderTagHidden: boolean;
}): Array<{ label: string; icon?: 'gender-female' | 'gender-male' }> {
  const out: Array<{ label: string; icon?: 'gender-female' | 'gender-male' }> =
    [];
  if (!u.genderTagHidden && u.gender === 'FEMALE') {
    out.push({ label: '女生', icon: 'gender-female' });
  } else if (!u.genderTagHidden && u.gender === 'MALE') {
    out.push({ label: '男生', icon: 'gender-male' });
  }
  const seen = new Set(out.map(t => t.label));
  for (const raw of u.tags) {
    const label = raw.trim();
    if (label && !seen.has(label)) {
      seen.add(label);
      out.push({ label });
    }
  }
  return out;
}

/** 编辑资料的限制(与后端 PATCH /account/me 一致;标签数与小程序一致)。 */
export const ProfileRules = {
  NAME_MAX: 20,
  SIGNATURE_MAX: 60,
  TAGS_MAX: 10,
  /** 后端单个标签上限;App 里自定义标签按小程序限 [CUSTOM_TAG_MAX]。 */
  TAG_MAX: 10,
  CUSTOM_TAG_MAX: 4,
  /** 性格、出行、口味、日常四类合计上限。 */
  PRESET_LIMITED_MAX: 8,

  /** 前四类(占 8 个名额)里的标签。 */
  isLimited(tag: string): boolean {
    return LIMITED_TAGS.has(tag);
  },

  limitedCount(tags: readonly string[]): number {
    return tags.filter(t => LIMITED_TAGS.has(t)).length;
  },

  /** 目录里的标签现在能不能选(已选的总能取消);不能选时给原因。 */
  blocked(tags: readonly string[], tag: string): string | null {
    const R = ProfileRules;
    if (tags.includes(tag)) {
      return null;
    }
    if (tags.length >= R.TAGS_MAX) {
      return `最多选择 ${R.TAGS_MAX} 个标签`;
    }
    if (R.isLimited(tag) && R.limitedCount(tags) >= R.PRESET_LIMITED_MAX) {
      return `性格、出行、口味和日常标签合计最多 ${R.PRESET_LIMITED_MAX} 个`;
    }
    return null;
  },

  /** 自定义标签输入的问题(空、超长、重复、满了);可以添加时为 null。 */
  customProblem(tags: readonly string[], raw: string): string | null {
    const R = ProfileRules;
    const t = raw.trim();
    if (!t) {
      return '请输入自定义标签';
    }
    if (R.len(t) > R.CUSTOM_TAG_MAX) {
      return `单个标签最多 ${R.CUSTOM_TAG_MAX} 个字符`;
    }
    if (tags.includes(t)) {
      return '该标签已存在';
    }
    if (tags.length >= R.TAGS_MAX) {
      return `最多选择 ${R.TAGS_MAX} 个标签`;
    }
    return null;
  },

  /** 按码点数(表情算一个)。 */
  len(s: string): number {
    return Array.from(s).length;
  },

  /** 不合规时返回给用户看的一句话;合规为 null。 */
  problem(name: string, signature: string, tags: string[]): string | null {
    const R = ProfileRules;
    if (!name.trim()) {
      return '昵称不能为空';
    }
    if (R.len(name.trim()) > R.NAME_MAX) {
      return `昵称最多 ${R.NAME_MAX} 个字`;
    }
    if (R.len(signature) > R.SIGNATURE_MAX) {
      return `个性签名最多 ${R.SIGNATURE_MAX} 个字`;
    }
    if (tags.length > R.TAGS_MAX) {
      return `最多选择 ${R.TAGS_MAX} 个标签`;
    }
    if (R.limitedCount(tags) > R.PRESET_LIMITED_MAX) {
      return `性格、出行、口味和日常标签合计最多 ${R.PRESET_LIMITED_MAX} 个`;
    }
    if (tags.some(t => R.len(t) > R.TAG_MAX)) {
      return `每个标签最多 ${R.TAG_MAX} 个字`;
    }
    return null;
  },

  /** 新加一个自定义标签:去空白、去重、到上限或超过 4 字不加。 */
  addTag(tags: string[], raw: string): string[] {
    return ProfileRules.customProblem(tags, raw) ? tags : [...tags, raw.trim()];
  },

  /** 点目录里的标签:已选则取消,否则在允许时加上。 */
  toggle(tags: string[], tag: string): string[] {
    if (tags.includes(tag)) {
      return tags.filter(t => t !== tag);
    }
    return ProfileRules.blocked(tags, tag) ? tags : [...tags, tag];
  },
};

/** 对话卡片的类型徽标(同 BizApiPages.cardBadge)。 */
export function cardBadge(type: string): string | null {
  switch (type) {
    case 'shop':
      return '店铺';
    case 'scenic':
      return '景区';
    case 'hotel':
      return '酒店';
    case 'curation':
      return '精选';
    case 'route':
      return '路线';
    case 'deal':
      return '团购';
    default:
      return null;
  }
}

// ---------- 需求 28、29:发布到闲晃、代买拼单 ----------

/** 发布入口的说法:只发到闲晃自己的「发现 › 今日路线」,不是分享到别的平台。 */
export const PUBLISH_TO_XIANHUANG = '发布到闲晃找搭子';
export const PUBLISH_PAGE_TITLE = '发布到今日路线';

/**
 * 本人草稿点「发布」时替用户在对话里说的话,由晃儿用 `biz_route_publish` 发布(缺集合时间、地点等它会问)。
 * 与对话路线卡的发布话术 `CardRules.publishText`(app/.../ui/biz/BizStates.kt)逐字一致,`routePublishRequest.test.ts` 锁住两边。
 */
export function routePublishRequest(title: string, id: string): string {
  return `把路线「${title.trim()}」发布到闲晃找搭子（路线编号 ${id}）`;
}

/**
 * 路线详情里点某一站的团购:回对话替用户说的那句话,由晃儿按「按路线下单」(route-order)技能去美团下单(付款按付款保护的开关走,验密交用户本人)。
 * 带路线编号、第几站、店名和套餐名,晃儿用 biz_route_detail 读路线就能定位到这一单。
 */
export function routeDealOrderRequest(
  routeTitle: string,
  routeId: string,
  stopNo: number,
  stopTitle: string,
  dealTitle: string,
): string {
  return `帮我按路线下单：路线「${routeTitle.trim()}」（路线编号 ${routeId}）第 ${stopNo} 站「${stopTitle.trim()}」的团购「${dealTitle.trim()}」`;
}

/** 金额:分 → 「¥12.5」(整元不带小数)。 */
export function yuan(cents: number | null | undefined): string | null {
  if (cents == null || !Number.isFinite(cents)) {
    return null;
  }
  const v = Math.round(cents) / 100;
  return `¥${Number.isInteger(v) ? v : v.toFixed(2).replace(/0$/, '')}`;
}

/** 拼单标签:「拼单 ¥45/人」;金额还没定为「拼单 · 金额待定」;各自付为 null。 */
export function splitPrice(
  r: Pick<RouteItem, 'costMode' | 'pricePerPersonCents'>,
): string | null {
  if (r.costMode !== 'ORGANIZER_PAYS') {
    return null;
  }
  const p = yuan(r.pricePerPersonCents);
  return p ? `拼单 ${p}/人` : '拼单 · 金额待定';
}

/** 拼单状态:招募中 / 已成团 / 未成团。 */
export function splitStatus(s: string | null | undefined): string | null {
  switch (s) {
    case 'COLLECTING':
      return '招募中';
    case 'FORMED':
      return '已成团';
    case 'FAILED':
      return '未成团';
    default:
      return null;
  }
}

/** 成团进度:「成团进度 3/4」(含发起人);不限人数为 null。 */
export function splitProgress(
  r: Pick<RouteItem, 'memberCount' | 'maxParticipants'>,
): string | null {
  return r.maxParticipants != null
    ? `成团进度 ${r.memberCount}/${r.maxParticipants}`
    : null;
}

/** 转账状态:待转账 / 已转账，等发起人确认 / 发起人已收到。 */
export function transferStatus(s: string | null | undefined): string | null {
  switch (s) {
    case 'PENDING':
      return '待转账';
    case 'CLAIMED':
      return '已转账，等发起人确认';
    case 'CONFIRMED':
      return '发起人已收到';
    default:
      return null;
  }
}

/** 拼单规则说明(发布页、详情页)。 */
export const SPLIT_RULE =
  '必须满员才成团；报名截止时没满员视为未成团，发起人会去退款。钱不经过闲晃，成团后大家直接转给发起人。';

/** 没勾代买的站。 */
export const PAY_AT_SHOP = '到店各自付';
