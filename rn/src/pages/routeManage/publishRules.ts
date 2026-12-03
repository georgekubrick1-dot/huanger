/**
 * 发布页的输入与校验,逐条照 Compose `RouteManageStates.kt` 的 `PublishInput` / `PublishRules`。
 * 时间一律按北京时间(UTC+8、无夏令时),和 Compose 的 `ZoneId.of("Asia/Shanghai")` 一致,不看手机时区。
 */
import type {
  CostMode,
  GeoPoint,
  PublishForm,
  RouteItem,
} from '../../api/models';

/** 发布页的输入(都是用户打的字,提交时再校验)。集合地点:选了站点就用站点的名字和坐标,否则手填名字再查坐标。 */
export type PublishInput = {
  maxParticipants: string;
  stopIndex: number | null;
  meetingName: string;
  meetingAt: string;
  deadline: string;
  requirements: string;
  requiresApproval: boolean;
  /** 集合说明(需求 28),只有成员能看到。 */
  meetingNote: string;
  /** 费用方式(需求 29)。 */
  costMode: CostMode;
  /** 发起人代买的站(节点 sortOrder)。 */
  prepaidStops: number[];
  /** 每人金额(元,用户打的字);空 = 按已付合计 ÷ 满员人数自动算。 */
  price: string;
};

export const EMPTY_INPUT: PublishInput = {
  meetingNote: '',
  costMode: 'SELF_PAY',
  prepaidStops: [],
  price: '',
  maxParticipants: '4',
  stopIndex: null,
  meetingName: '',
  meetingAt: '',
  deadline: '',
  requirements: '',
  requiresApproval: true,
};

const OFFSET_MS = 8 * 3600 * 1000;
const HOUR_MS = 3600 * 1000;
const DAY_MS = 24 * HOUR_MS;
const pad2 = (n: number) => String(n).padStart(2, '0');

/** 北京时间的「年月日时分」(墙上时间)用毫秒表示:按 UTC 存,省得处理时区。 */
type Wall = number;

const toWall = (instantMs: number): Wall => instantMs + OFFSET_MS;
const fromWall = (w: Wall): number => w - OFFSET_MS;

function wallParts(w: Wall) {
  const d = new Date(w);
  return {
    y: d.getUTCFullYear(),
    m: d.getUTCMonth() + 1,
    d: d.getUTCDate(),
    h: d.getUTCHours(),
    mi: d.getUTCMinutes(),
  };
}

/**
 * 同 java.time 默认的 SMART 解析:月 1–12、日 1–31、时 0–23、分 0–59,日子超过当月天数(2 月 30 日)按当月最后一天。
 */
function wallOf(y: number, m: number, d: number, h: number, mi: number) {
  if (m < 1 || m > 12 || d < 1 || d > 31 || h > 23 || mi > 59) {
    return null;
  }
  const days = new Date(Date.UTC(y, m, 0)).getUTCDate();
  return Date.UTC(y, m - 1, Math.min(d, days), h, mi);
}

export const PublishRules = {
  MIN: 2,
  MAX: 6,
  REQ_MAX: 200,

  /** 人数落到 2–6(设计库人数步进器的范围;老路线可能存过更大的数)。 */
  clampParty(n: number): number {
    return Math.min(
      PublishRules.MAX,
      Math.max(PublishRules.MIN, Math.round(n)),
    );
  },
  NAME_MAX: 120,
  NOTE_MAX: 500,

  /** 默认每人金额(分):已付合计 ÷ 满员人数,向上取整;没订单或人数不对为 null(同后端)。 */
  defaultPrice(totalPaidCents: number, maxParticipants: number): number | null {
    if (!(totalPaidCents > 0) || !(maxParticipants > 0)) {
      return null;
    }
    return Math.ceil(totalPaidCents / maxParticipants);
  },

  /** 「45」「45.5」→ 分;空为 null;不合法为 NaN。 */
  priceCents(s: string): number | null {
    const t = s.trim();
    if (!t) {
      return null;
    }
    return /^\d{1,6}(\.\d{1,2})?$/.test(t) ? Math.round(Number(t) * 100) : NaN;
  },

  /** 「2026-11-08 09:00」(北京时间);格式不对为 null。 */
  parse(s: string): Wall | null {
    const m = /^(\d{4})-(\d{2})-(\d{2}) (\d{2}):(\d{2})$/.exec(s.trim());
    if (!m) {
      return null;
    }
    const [y, mo, d, h, mi] = m.slice(1).map(Number) as [
      number,
      number,
      number,
      number,
      number,
    ];
    return wallOf(y, mo, d, h, mi);
  },

  format(w: Wall): string {
    const p = wallParts(w);
    return `${p.y}-${pad2(p.m)}-${pad2(p.d)} ${pad2(p.h)}:${pad2(p.mi)}`;
  },

  /** 带秒和时区,如 2026-11-08T09:00:00+08:00(后端要求必须有秒)。 */
  iso(w: Wall): string {
    const p = wallParts(w);
    return `${p.y}-${pad2(p.m)}-${pad2(p.d)}T${pad2(p.h)}:${pad2(
      p.mi,
    )}:00+08:00`;
  },

  /** 默认值:人数用已发布的上限,没有用规划时的人数(晃儿存的 partySize),再没有是 4;集合时间是路线第一站的时间(没有用路线日期 09:00,再没有是明天 09:00);截止比集合早 2 小时。 */
  defaults(r: RouteItem, now: number = Date.now()): PublishInput {
    const startAt = r.nodes[0]?.startAt;
    const t =
      startAt && /T/.test(startAt) && !Number.isNaN(Date.parse(startAt))
        ? toWall(Date.parse(startAt))
        : null;
    const first = t != null ? t - (t % 60000) : null;
    const dm = r.date ? /^(\d{4})-(\d{2})-(\d{2})$/.exec(r.date) : null;
    const day = dm
      ? wallOf(Number(dm[1]), Number(dm[2]), Number(dm[3]), 9, 0)
      : null;
    let meet = first ?? day;
    if (meet == null) {
      const tomorrow = wallParts(toWall(now) + DAY_MS);
      meet = Date.UTC(tomorrow.y, tomorrow.m - 1, tomorrow.d, 9, 0);
    }
    const stop = r.nodes.findIndex(n => n.lat != null && n.lng != null);
    return {
      ...EMPTY_INPUT,
      maxParticipants: String(
        PublishRules.clampParty(r.maxParticipants ?? r.plannedPartySize ?? 4),
      ),
      stopIndex: stop >= 0 ? stop : null,
      meetingAt: PublishRules.format(meet),
      deadline: PublishRules.format(meet - 2 * HOUR_MS),
      requirements: r.requirements ?? '',
      meetingNote: r.meetingNote ?? '',
      costMode: r.costMode,
      prepaidStops: r.nodes.filter(n => n.prepaid).map(n => n.sortOrder),
      price:
        r.pricePerPersonCents != null
          ? String(r.pricePerPersonCents / 100)
          : '',
    };
  },

  /**
   * 校验并转成要发的内容;不对返回 `{ error }`(给用户看的一句话)。[coords] 是手填地名查到的坐标(选站点时不用)。
   */
  build(
    r: RouteItem,
    i: PublishInput,
    coords: GeoPoint | null,
    now: number = Date.now(),
  ): { form: PublishForm } | { error: string } {
    const R = PublishRules;
    const t = i.maxParticipants.trim();
    const n = /^[+-]?\d+$/.test(t) ? Number(t) : NaN;
    if (Number.isNaN(n)) {
      return { error: '人数要填数字' };
    }
    if (n < R.MIN || n > R.MAX) {
      return { error: `人数要在 ${R.MIN}–${R.MAX} 人之间（含你自己）` };
    }
    const meet = R.parse(i.meetingAt);
    if (meet == null) {
      return { error: '集合时间格式是 2026-11-08 09:00' };
    }
    const dl = R.parse(i.deadline);
    if (dl == null) {
      return { error: '报名截止时间格式是 2026-11-08 07:00' };
    }
    const nowWall = toWall(now);
    if (!(meet > nowWall)) {
      return { error: '集合时间要晚于现在' };
    }
    if (dl > meet) {
      return { error: '报名截止不能晚于集合时间' };
    }
    if (!(dl > nowWall)) {
      return { error: '报名截止要晚于现在' };
    }
    if (i.requirements.trim().length > R.REQ_MAX) {
      return { error: `报名要求最多 ${R.REQ_MAX} 个字` };
    }
    if (i.meetingNote.trim().length > R.NOTE_MAX) {
      return { error: `集合说明最多 ${R.NOTE_MAX} 个字` };
    }
    const organizer = i.costMode === 'ORGANIZER_PAYS';
    const cents = organizer ? R.priceCents(i.price) : null;
    if (organizer) {
      if (i.prepaidStops.length === 0) {
        return { error: '选「发起人代买」时，至少勾一个代买的站' };
      }
      if (cents != null && Number.isNaN(cents)) {
        return { error: '每人金额要填数字，最多两位小数' };
      }
    }
    const stop = i.stopIndex != null ? r.nodes[i.stopIndex] : undefined;
    let name: string;
    let at: GeoPoint;
    if (stop?.lat != null && stop.lng != null) {
      name = stop.title;
      at = { lat: stop.lat, lng: stop.lng };
    } else {
      name = i.meetingName.trim();
      if (!name) {
        return { error: '请选一个站点或填写集合地点' };
      }
      if (name.length > R.NAME_MAX) {
        return { error: '集合地点名字太长' };
      }
      if (!coords) {
        return { error: `没找到「${name}」的位置，换个更具体的名字试试` };
      }
      at = coords;
    }
    return {
      form: {
        maxParticipants: n,
        meetingName: name.slice(0, R.NAME_MAX),
        meetingLat: at.lat,
        meetingLng: at.lng,
        meetingAt: R.iso(meet),
        applyDeadlineAt: R.iso(dl),
        requirements: i.requirements.trim() || null,
        requiresApproval: i.requiresApproval,
        meetingNote: i.meetingNote.trim() || null,
        costMode: i.costMode,
        ...(organizer
          ? {
              prepaidStops: [...i.prepaidStops].sort((a, b) => a - b),
              pricePerPersonCents: cents,
            }
          : {}),
      },
    };
  },

  /** 换算:北京时间墙上时间 → 时刻(毫秒),测试用。 */
  instantOf(w: Wall): number {
    return fromWall(w);
  },
};

/** 选了站点、且站点有坐标时不用查坐标。 */
export function needsGeocode(r: RouteItem, i: PublishInput): boolean {
  const stop = i.stopIndex != null ? r.nodes[i.stopIndex] : undefined;
  return stop?.lat == null || stop.lng == null;
}
