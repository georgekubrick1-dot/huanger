/**
 * 安排时间线的合并与分组(纯函数),逐条照 Compose 的 `PlanTimeline.build`(app/.../ui/biz/PlanTimeline.kt):
 * 定时任务、晃儿记下的事和我的行程按时间排在一起,往后按日分组(今天 / 明天 / 周几 / 月日 / 年月日),
 * 没定时间的放「待定」,过去的(最近的在前)仅保留在数据里，RN 页不展示。
 *
 * 和 Compose 一样按手机时区算日期(`ZoneId.systemDefault()`,JS 里就是 Date 的本地时间),不是 copy.ts 的北京时间。
 * 这里只决定怎么摆,定时任务的调度、改动全在 App 的 Kotlin 里。
 */
import type { RouteItem, TripItem } from '../../api/models';
import type { AgendaEntry, ScheduleGroupInfo, ScheduleItem } from './types';

/** 同组的几条定时任务(外卖跟进的查单 + 问反馈)合成的一张卡,同 Compose `ScheduleGroup`。 */
export type ScheduleGroupEntry = {
  info: ScheduleGroupInfo;
  /** 组里各条,按时间排好。 */
  members: ScheduleItem[];
  /** 还有开着的成员。 */
  enabled: boolean;
  /** 最早一条还开着的下次时间;都跑完了取最晚那条。 */
  atMs: number;
};

export type PlanEntry =
  | { kind: 'schedule'; key: string; atMs: number; plan: ScheduleItem }
  | { kind: 'group'; key: string; atMs: number; group: ScheduleGroupEntry }
  | { kind: 'trip'; key: string; atMs: number | null; trip: TripItem }
  | { kind: 'agenda'; key: string; atMs: number | null; item: AgendaEntry };

export type PlanDay = {
  /** 本地日期 yyyy-mm-dd(分组的键)。 */
  date: string;
  /** 日期头的大数字(几号)。 */
  day: number;
  label: string;
  entries: PlanEntry[];
};

export type PlanTimelineData = {
  days: PlanDay[];
  pending: PlanEntry[];
  past: PlanEntry[];
};

export const isEmptyTimeline = (d: PlanTimelineData): boolean =>
  d.days.length === 0 && d.pending.length === 0;

const WEEK = ['周日', '周一', '周二', '周三', '周四', '周五', '周六'];
const DAY_MS = 24 * 3600 * 1000;

/** 路线的出发时间:带 Z 或时差的 ISO 时刻(同 Instant.parse / OffsetDateTime.parse);没有或认不出为 null。 */
export function tripTime(route: Pick<RouteItem, 'departureAt'>): number | null {
  const s = route.departureAt?.trim();
  if (!s || !/^\d{4}-\d{2}-\d{2}T.+(Z|[+-]\d{2}:\d{2})$/i.test(s)) {
    return null;
  }
  const t = Date.parse(s);
  return Number.isNaN(t) ? null : t;
}

const rank = (e: PlanEntry): number =>
  e.kind === 'schedule' || e.kind === 'group' ? 0 : e.kind === 'agenda' ? 1 : 2;

/**
 * 拆成不带组的单条和按组合并的几组(组按首次出现的顺序,组内按时间),同 Compose `ScheduleGroups.split`。
 * 桥没给某组的标题时用组名。
 */
export function splitGroups(
  schedules: readonly ScheduleItem[],
  infos: readonly ScheduleGroupInfo[],
): { singles: ScheduleItem[]; groups: ScheduleGroupEntry[] } {
  const singles: ScheduleItem[] = [];
  const byGroup = new Map<string, ScheduleItem[]>();
  schedules.forEach(p => {
    if (p.group) {
      const list = byGroup.get(p.group) ?? [];
      list.push(p);
      byGroup.set(p.group, list);
    } else {
      singles.push(p);
    }
  });
  const groups: ScheduleGroupEntry[] = [];
  byGroup.forEach((list, group) => {
    const members = [...list].sort(
      (a, b) => a.nextAtMs - b.nextAtMs || (a.id < b.id ? -1 : 1),
    );
    const on = members.filter(m => m.enabled);
    const info = infos.find(i => i.group === group) ?? {
      group,
      title: group,
      threadId: members[0]!.threadId,
    };
    groups.push({
      info,
      members,
      enabled: on.length > 0,
      atMs:
        on.length > 0
          ? Math.min(...on.map(m => m.nextAtMs))
          : Math.max(...members.map(m => m.nextAtMs)),
    });
  });
  return { singles, groups };
}

const byKey = (a: PlanEntry, b: PlanEntry) =>
  a.key < b.key ? -1 : a.key > b.key ? 1 : 0;

/** 同 Compose 的 compareBy({ atMs }, { rank }, { key })。 */
function order(a: PlanEntry, b: PlanEntry): number {
  const d = (a.atMs ?? 0) - (b.atMs ?? 0);
  if (d !== 0) {
    return d;
  }
  return rank(a) - rank(b) || byKey(a, b);
}

/**
 * 记下的事到点就算过去的状态:待执行(SCHEDULED)和已付款(PAID,如付好的车票、订座,行程时间一过就办完了)。
 * 待使用(READY_TO_USE,没用的券)、待付款、已取号不按时间收走,要标完成/取消才进以往(0.6.18.3)。
 */
const TIME_ENDS = new Set(['SCHEDULED', 'PAID']);

/**
 * 过去了:开着的定时任务到点就排下一次,刚到点、调度器还没处理的那一刻仍算「今天」;
 * 停用且时间已过的(做完的一次性任务)、出发时间已过的路线、标了完成或已经结束的事进「已过去」。
 * 事的「结束」:有结束时间看结束,没有看开始(当天的不留到当天结束)。
 */
function isPast(e: PlanEntry, nowMs: number): boolean {
  switch (e.kind) {
    case 'schedule':
      return !e.plan.enabled && e.plan.nextAtMs < nowMs;
    case 'group':
      return !e.group.enabled && e.group.atMs < nowMs;
    case 'trip':
      return e.atMs != null && e.atMs < nowMs;
    case 'agenda':
      return (
        e.item.done ||
        e.item.status === 'DONE' ||
        e.item.status === 'CANCELLED' ||
        ((!e.item.status || TIME_ENDS.has(e.item.status)) &&
          (e.item.endMs ?? e.item.atMs) != null &&
          (e.item.endMs ?? e.item.atMs)! < nowMs)
      );
  }
}

function localDate(ms: number): {
  y: number;
  m: number;
  d: number;
  key: string;
} {
  const t = new Date(ms);
  const y = t.getFullYear();
  const m = t.getMonth() + 1;
  const d = t.getDate();
  return {
    y,
    m,
    d,
    key: `${y}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`,
  };
}

/**
 * 日期头大数字旁边那句(定稿 07 · 安排「今天 · 11月10日」):今天 / 明天 / 后天,一周内写周几,后面接月日;
 * 更远的只写月日,跨年写年月日。
 */
export function dayLabel(ms: number, nowMs: number): string {
  const a = localDate(ms);
  const b = localDate(nowMs);
  // 按日历日算差(夏令时那天不是 24 小时,四舍五入)
  const diff = Math.round(
    (Date.UTC(a.y, a.m - 1, a.d) - Date.UTC(b.y, b.m - 1, b.d)) / DAY_MS,
  );
  const md = `${a.m}月${a.d}日`;
  const near =
    diff === 0
      ? '今天'
      : diff === 1
      ? '明天'
      : diff === 2
      ? '后天'
      : diff >= 3 && diff <= 6
      ? WEEK[new Date(a.y, a.m - 1, a.d).getDay()]!
      : null;
  if (near) {
    return `${near} · ${md}`;
  }
  return a.y === b.y ? md : `${a.y}年${md}`;
}

/** 时间线左边那一列:钟点;「已过去」里另带月/日一行。 */
export function timeLabel(ms: number, withDate: boolean): string {
  const t = new Date(ms);
  const hm = `${String(t.getHours()).padStart(2, '0')}:${String(
    t.getMinutes(),
  ).padStart(2, '0')}`;
  return withDate ? `${t.getMonth() + 1}/${t.getDate()}\n${hm}` : hm;
}

function distinctBy<T>(list: readonly T[], key: (t: T) => string): T[] {
  const seen = new Set<string>();
  return list.filter(t => {
    const k = key(t);
    if (seen.has(k)) {
      return false;
    }
    seen.add(k);
    return true;
  });
}

/**
 * 下一次要重新分组的时刻(页面停着跨过它时重算,0.6.18.3):往后各条的时间、事的结束时间里最早的一个,
 * 和下一个本地零点(「今天/明天」换日)取早的。
 */
export function nextRegroupAt(d: PlanTimelineData, nowMs: number): number {
  const t = new Date(nowMs);
  let next = new Date(t.getFullYear(), t.getMonth(), t.getDate() + 1).getTime();
  const consider = (ms: number | null | undefined) => {
    if (ms != null && ms > nowMs && ms < next) {
      next = ms;
    }
  };
  [...d.days.flatMap(x => x.entries), ...d.pending].forEach(e => {
    consider(e.atMs);
    if (e.kind === 'agenda') {
      consider(e.item.endMs);
    }
  });
  return next;
}

/** 合并、排序、分组;路线 id、事的 id 重复的只留第一条。 */
export function buildTimeline(
  schedules: readonly ScheduleItem[],
  trips: readonly TripItem[],
  agenda: readonly AgendaEntry[],
  nowMs: number,
  groupInfos: readonly ScheduleGroupInfo[] = [],
): PlanTimelineData {
  const { singles, groups } = splitGroups(schedules, groupInfos);
  const entries: PlanEntry[] = [
    ...groups.map(
      (group): PlanEntry => ({
        kind: 'group',
        key: `g:${group.info.group}`,
        atMs: group.atMs,
        group,
      }),
    ),
    ...singles.map(
      (plan): PlanEntry => ({
        kind: 'schedule',
        key: `t:${plan.id}`,
        atMs: plan.nextAtMs,
        plan,
      }),
    ),
    ...distinctBy(agenda, a => a.id).map(
      (item): PlanEntry => ({
        kind: 'agenda',
        key: `a:${item.id}`,
        atMs: item.atMs,
        item,
      }),
    ),
    ...distinctBy(trips, t => t.route.id).map(
      (trip): PlanEntry => ({
        kind: 'trip',
        key: `r:${trip.route.id}`,
        atMs: tripTime(trip.route),
        trip,
      }),
    ),
  ];
  const past = entries.filter(e => isPast(e, nowMs));
  const active = entries.filter(e => !isPast(e, nowMs));
  const pending = active.filter(e => e.atMs == null).sort(byKey);
  const coming = active.filter(e => e.atMs != null).sort(order);
  const days: PlanDay[] = [];
  coming.forEach(e => {
    const displayAt = e.atMs!;
    const { key, d } = localDate(displayAt);
    const last = days[days.length - 1];
    if (last && last.date === key) {
      last.entries.push(e);
    } else {
      days.push({
        date: key,
        day: d,
        label: dayLabel(displayAt, nowMs),
        entries: [e],
      });
    }
  });
  return { days, pending, past: past.sort(order).reverse() };
}
