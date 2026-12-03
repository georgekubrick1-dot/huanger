/**
 * 会员中心的展示规则,逐条照 Compose 的 `MembershipLook` / `MedalArt`(app/.../ui/biz/MembershipLook.kt)。
 * 分数、等级、门槛都来自后端 `/v1/membership/me`,这里只决定怎么摆、怎么说。勋章图在 APK 的 assets/membership/,
 * RN 里用 `asset:/` 地址给 Image(见 `MedalImage`)。
 */
import type {
  CertInfo,
  MembershipInfo,
  TipKind,
  TrackInfo,
  UnitItem,
} from '../api/models';
import { levelLabel } from './levelLabel';

export { levelLabel, normalizeLevelText } from './levelLabel';

export type MedalGroup = 'Behavior' | 'Contribution' | 'Certification';

export const MEDAL_GROUP_LABEL: Record<MedalGroup, string> = {
  Behavior: '行为勋章',
  Contribution: '贡献勋章',
  Certification: '认证勋章',
};

export type Quantity = { unit: string; subject: string; action: string };

export type Medal = {
  code: string;
  name: string;
  group: MedalGroup;
  /** 认证为 null。 */
  level: number | null;
  lit: boolean;
  status: string;
};

/**
 * 推荐行动,同 Compose `MemberAction`:只放现在真能加分、App 里有入口的事(情报投稿计贡献线,路书发布计开路人),
 * 再加晃儿的本职「办件事」。原来的发布路线 / 参加路线 / 宝藏店铺对应的局头、吃货线后端还没接业务,不再推荐。
 */
export type MemberAction = 'SubmitTip' | 'ShareRoutebook' | 'AskHuanger';
export const MEMBER_ACTIONS: Record<
  MemberAction,
  { title: string; description: string; button: string }
> = {
  SubmitTip: {
    title: '投稿情报',
    description: '推荐宝藏店铺、好玩去处或机位，被采纳可点亮贡献勋章',
    button: '去投稿',
  },
  ShareRoutebook: {
    title: '分享路书',
    description: '分享办成的计开路人积分，分享卡住的计修路人积分',
    button: '去分享',
  },
  AskHuanger: {
    title: '交给晃儿办件事',
    description: '说一句话，晃儿替你在手机上把事办成',
    button: '去试试',
  },
};

/** 认证目录:`/me` 只返回有效的认证,未获得的也要在墙上显示成灰的。 */
export const CERTIFICATIONS: CertInfo[] = [
  { code: 'LOCAL_GUIDE', name: '本地推荐官' },
];

const BEHAVIOR = ['DINING_FOODIE', 'PLACE_PLAYER', 'ACTIVE_DAYS'];
/** 贡献线(其余认不出的线也归这一组)。 */
export const CONTRIBUTION = [
  'DINING_RADAR',
  'FUN_DETECTIVE',
  'PHOTO_SPOT_HUNTER',
  'GROWTH_AMBASSADOR',
  'ROUTE_PIONEER',
  'ROUTE_FIXER',
];
/** 开路人、修路人,勋章墙贡献组里排最前(修路人紧挨开路人)。 */
const ROUTE_FIRST = ['ROUTE_PIONEER', 'ROUTE_FIXER'];

const QUANTITY: Record<string, Quantity> = {
  DINING_RADAR: { unit: '家', subject: '店铺', action: '已贡献' },
  FUN_DETECTIVE: { unit: '处', subject: '好玩去处', action: '已贡献' },
  PHOTO_SPOT_HUNTER: { unit: '个', subject: '机位', action: '已贡献' },
  GROWTH_AMBASSADOR: {
    unit: '人',
    subject: '有效新用户',
    action: '已成功邀请',
  },
  DINING_FOODIE: { unit: '家', subject: '店铺', action: '已消费' },
  PLACE_PLAYER: { unit: '条', subject: '有效路线', action: '已发起并完成' },
  ACTIVE_DAYS: { unit: '天', subject: '', action: '已累计活跃' },
  // 开路人(0.7.2 新规则):分享办成的任务计分(后端 ROUTE_PIONEER,契约 v1 I-3)
  ROUTE_PIONEER: { unit: '次', subject: '办成的分享', action: '已分享' },
  // 修路人(0.7.2 新规则):分享卡住的任务计分(后端 ROUTE_FIXER,契约 v1 I-3)
  ROUTE_FIXER: { unit: '次', subject: '卡住的分享', action: '已分享' },
};

export const MAX_FEATURED = 3;

/** 0.7.2:开路人、修路人两条线换新规则,旧等级清零(契约 I-3、I-4);勋章详情、会员卡下面各写一行。 */
export const ROUTE_RESET_NOTE = '2026 年 12 月起新规则，旧等级已清零';

/** 路书的两条线(开路人、修路人)。 */
export function isRouteLine(code: string): boolean {
  return code === 'ROUTE_PIONEER' || code === 'ROUTE_FIXER';
}

/**
 * 会员卡总等级清零后的空状态(0.7.2):总等级 0、总积分 0 时说一句怎么重新攒,不画「距 L1 还差」以外的空数字;
 * 其余为 null。
 */
export function totalEmptyText(total: {
  level: number;
  points: number;
}): string | null {
  if (total.level > 0 || total.points > 0) return null;
  return '还没有等级：分享办成的计开路人积分，分享卡住的计修路人积分';
}

/** 会员数据(`/v1/membership/me`)的页面缓存:我的、会员中心、勋章详情、佩戴、贡献记录共用一份。 */
export const MEMBERSHIP_CACHE = { key: 'membership', persist: true } as const;

export const membershipLook = {
  quantity(code: string): Quantity {
    return (
      QUANTITY[code] ?? { unit: '次', subject: '有效行为', action: '已累计' }
    );
  },

  groupOf(code: string): MedalGroup {
    return BEHAVIOR.includes(code) ? 'Behavior' : 'Contribution';
  },

  isCertification(code: string): boolean {
    return CERTIFICATIONS.some(c => c.code === code);
  },

  /** 「L3」,0 级「未解锁」;超过最高门槛也统一写最高级(L10)(不再写「顶级·12天」)。 */
  levelText(t: TrackInfo): string {
    return t.level <= 0 ? '未解锁' : levelLabel(t.level);
  },

  /**
   * 勋章墙:贡献、行为、认证三组(贡献在前);贡献组开路人、修路人打头,其余按后端顺序;已下线的线照样显示。
   */
  wall(m: MembershipInfo): Array<[MedalGroup, Medal[]]> {
    const tracks: Medal[] = m.tracks.map(t => ({
      code: t.code,
      name: t.name,
      group: membershipLook.groupOf(t.code),
      level: t.level,
      lit: t.level > 0,
      status:
        !t.active && t.level === 0 ? '暂未开放' : membershipLook.levelText(t),
    }));
    const catalog = [
      ...CERTIFICATIONS,
      ...m.certifications.filter(
        c => !CERTIFICATIONS.some(x => x.code === c.code),
      ),
    ];
    const certs: Medal[] = catalog.map(c => {
      const valid = m.certifications.some(x => x.code === c.code);
      return {
        code: c.code,
        name: c.name,
        group: 'Certification',
        level: null,
        lit: valid,
        status: valid ? '有效认证' : '未获得',
      };
    });
    const contribution = tracks.filter(t => t.group === 'Contribution');
    return [
      [
        'Contribution',
        [
          ...ROUTE_FIRST.flatMap(code =>
            contribution.filter(t => t.code === code),
          ),
          ...contribution.filter(t => !ROUTE_FIRST.includes(t.code)),
        ],
      ],
      ['Behavior', tracks.filter(t => t.group === 'Behavior')],
      ['Certification', certs],
    ];
  },

  /** 总等级卡下面一行:「距 L3 还差 120 分」。 */
  totalProgress(t: TrackInfo): string {
    if (t.nextGap == null) {
      return t.display.startsWith('顶级')
        ? `${levelLabel(t.level)}·${t.points}分`
        : '已达到最高等级';
    }
    return `距 ${levelLabel(t.level + 1)} 还差 ${Math.max(0, t.nextGap)} 分`;
  },

  threshold(t: TrackInfo, level: number): number | null {
    return t.thresholds[level - 1] ?? null;
  },

  /** 等级一览显示几级:至少 7 级(老后端只给 7 个门槛),新后端给到 10 个门槛就显示到 L10。同 Kotlin `MembershipLook.maxLevel`。 */
  maxLevel(t: TrackInfo): number {
    return Math.max(MIN_LEVEL_COUNT, t.thresholds.length);
  },

  /** 本级进度 [已走, 本级要走];到顶或不知道门槛时为 null。 */
  stepProgress(t: TrackInfo): [number, number] | null {
    const next = membershipLook.threshold(t, t.level + 1);
    if (next == null) {
      return null;
    }
    const prev = t.level <= 0 ? 0 : membershipLook.threshold(t, t.level) ?? 0;
    const need = Math.max(1, next - prev);
    return [Math.min(need, Math.max(0, t.points - prev)), need];
  },

  /** 详情页「距 L4 还差 3 家店铺」。 */
  nextLevelText(t: TrackInfo): string {
    const q = membershipLook.quantity(t.code);
    if (t.nextGap == null) {
      return '已达到最高等级';
    }
    return `距 ${levelLabel(t.level + 1)} 还差 ${Math.max(0, t.nextGap)} ${
      q.unit
    }${q.subject}`;
  },

  previewState(t: TrackInfo, level: number): string {
    if (level === t.level) {
      return '当前等级';
    }
    return level < t.level ? '当前已解锁' : '尚未解锁';
  },

  /** 勋章详情底部的去处:情报三条线去投稿,开路人去分享路书;其余线现在没有能加分的入口,不给按钮。 */
  nextStep(
    code: string,
  ):
    | { label: string; tip: TipKind }
    | { label: string; action: MemberAction }
    | null {
    switch (code) {
      case 'DINING_RADAR':
        return { label: '提交本地情报', tip: 'Dining' };
      case 'FUN_DETECTIVE':
        return { label: '提交本地情报', tip: 'Fun' };
      case 'PHOTO_SPOT_HUNTER':
        return { label: '提交本地情报', tip: 'Photo' };
      case 'ROUTE_PIONEER':
      case 'ROUTE_FIXER':
        return { label: '分享路书', action: 'ShareRoutebook' };
      default:
        return null;
    }
  },

  /** 贡献记录一行右边:「+1 家」;撤销的是「-1 家」。 */
  unitPoints(u: UnitItem): string {
    const n = u.valid ? u.points : -u.points;
    return `${n > 0 ? '+' : ''}${n} ${
      membershipLook.quantity(u.trackCode).unit
    }`;
  },

  unitKind(u: UnitItem): string {
    return u.valid ? '贡献生效' : '贡献撤销';
  },

  /** 佩戴页:能戴的在前(按等级降序),灰的在后。 */
  wearOptions(m: MembershipInfo): Medal[] {
    const all = membershipLook.wall(m).flatMap(([, medals]) => medals);
    return [
      ...all.filter(x => x.lit).sort((a, b) => (b.level ?? 0) - (a.level ?? 0)),
      ...all.filter(x => !x.lit),
    ];
  },

  /** 佩戴页点一枚:已选则取消;没选且没满就追加到末尾。 */
  toggle(chosen: string[], code: string, max: number = MAX_FEATURED): string[] {
    if (chosen.includes(code)) {
      return chosen.filter(c => c !== code);
    }
    return chosen.length >= max ? chosen : [...chosen, code];
  },

  /** 能佩戴的:展示等级到 1 级的线和有效认证。 */
  wearable(m: MembershipInfo): string[] {
    return [
      ...m.tracks.filter(t => t.level >= 1).map(t => t.code),
      ...m.certifications.map(c => c.code),
    ];
  },

  nameOf(m: MembershipInfo, code: string): string {
    return (
      m.tracks.find(t => t.code === code)?.name ??
      m.certifications.find(c => c.code === code)?.name ??
      code
    );
  },
};

/** 老后端只给 7 个门槛,等级一览至少显示这么多级。同 Kotlin `MembershipLook.MIN_LEVEL_COUNT`。 */
export const MIN_LEVEL_COUNT = 7;
/** 勋章图画到 L10(0.7.1.2 起 L8~L10 有自己的图),更高沿用 L10。同 Kotlin `MedalArt.MAX_ART_LEVEL`。 */
export const MAX_ART_LEVEL = 10;
/** 某一级用哪张图:1..MAX_ART_LEVEL,0 级或没给等级用 1 级的图。 */
export const artLevel = (level: number | null | undefined) =>
  Math.min(MAX_ART_LEVEL, Math.max(1, level ?? 1));
const clampLevel = artLevel;

/** 勋章图在 APK assets 里的路径(同 MedalArt.path);认不出的 code 为 null。 */
export function medalAssetPath(
  code: string,
  level: number | null,
  lit: boolean,
): string | null {
  const state = lit ? 'lit' : 'unlit';
  switch (code) {
    case 'LOCAL_GUIDE':
    case 'LOCAL_RECOMMENDER':
      return `membership/local-recommender-cert-${state}.webp`;
    case 'TOTAL':
      return `membership/total-level-l${clampLevel(level)}-lit.webp`;
    case 'DINING_RADAR':
    case 'FUN_DETECTIVE':
    case 'PHOTO_SPOT_HUNTER':
    case 'GROWTH_AMBASSADOR':
    case 'DINING_FOODIE':
    case 'PLACE_PLAYER':
    case 'ACTIVE_DAYS':
    case 'ROUTE_PIONEER':
    case 'ROUTE_FIXER':
      return `membership/${code.toLowerCase().replace(/_/g, '-')}-l${clampLevel(
        level,
      )}-${state}.webp`;
    default:
      return null;
  }
}

/**
 * 个人介绍卡(昵称旁佩戴位)用的 24px 小图(总等级 26px),APK assets 里的,L1~L10 全部切自
 * Figma「勋章 · 小图」4561:36522。设计库副本(design-rn)的勋章还是旧稿,不再用,免得和安卓两处图不一样。
 * 没有小图的 code(认证类)为 null。
 */
export function medalSmallAssetPath(
  code: string,
  level: number | null,
): string | null {
  const lv = clampLevel(level);
  switch (code) {
    case 'ROUTE_PIONEER':
    case 'ROUTE_FIXER':
    case 'TOTAL':
    case 'DINING_RADAR':
    case 'FUN_DETECTIVE':
    case 'PHOTO_SPOT_HUNTER':
    case 'GROWTH_AMBASSADOR':
    case 'DINING_FOODIE':
    case 'PLACE_PLAYER':
    case 'ACTIVE_DAYS':
      break;
    default:
      return null;
  }
  const slug =
    code === 'TOTAL' ? 'total-level' : code.toLowerCase().replace(/_/g, '-');
  return `membership/${slug}-l${lv}-small-lit.webp`;
}
