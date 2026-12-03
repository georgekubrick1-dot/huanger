/**
 * 定稿「07 · 安排」(Figma DQraXcxb3jE2SSWiaMJLzy 4188:17222)的事项卡 ScheduleCard(4188:17178)上写什么(纯函数)。
 * 三种来源统一成一张卡:左边时间,右边「类别图标 · 类别名」+ 状态胶囊、标题、一行说明。
 *
 * 业务状态来自原生安排模型；只有待付款计入待你处理，有效期与开始时间独立。
 * 本地保存、待同步和同步冲突明确区分，不将付款当成履约完成。
 */
import { isDraftRoute } from '../../api/models';
import type { TripItem } from '../../api/models';
import { distance, splitStatus, tripRole } from '../../biz/copy';
import { routePriceLabel } from '../discover/miniModels';
import { dayLabel } from './timeline';
import type { PlanEntry, PlanTimelineData } from './timeline';

/** 类别图标(定稿组件:bell 4188:17158、clock 4188:17383、spark 4188:17386、ticket 4188:17161、route 4188:17173)。 */
export type PlanIcon = 'bell' | 'clock' | 'spark' | 'ticket' | 'route';

/** 状态胶囊:success 绿、payment 橙(定稿两种),neutral 灰(已停用、未通过这类)。 */
export type StatusTone = 'success' | 'payment' | 'neutral';

export type PlanCardModel = {
  category: string;
  icon: PlanIcon;
  status: { label: string; tone: StatusTone } | null;
  title: string;
  desc: string;
  /** 做完、停用的:标题灰掉。 */
  muted: boolean;
  /** 要用户自己动手的(待付款这类):时间旁加橙点、计入「待你处理」。现在的数据里还没有。 */
  needsYou: boolean;
};

/** 安排里只放行程:自己的草稿不进(草稿在草稿箱)。 */
export const isPlannedTrip = (t: TripItem): boolean =>
  !(t.draft || isDraftRoute(t.route));

/** 记下的事的类型(AgendaKind.wire)→ 图标;认不出的用提醒的铃。 */
const AGENDA_ICON: Record<string, PlanIcon> = {
  ticket: 'ticket',
  booking: 'clock',
  appointment: 'clock',
  ride: 'route',
  todo: 'bell',
  other: 'bell',
};

/** 路线状态:成团 / 未成团优先;否则按角色(我发起的、已加入绿色,待审核、未通过这类灰色)。 */
function tripStatus(t: TripItem): PlanCardModel['status'] {
  const s = t.route.splitStatus;
  if (s === 'FORMED' || s === 'FAILED') {
    return {
      label: splitStatus(s)!,
      tone: s === 'FORMED' ? 'success' : 'neutral',
    };
  }
  const joined =
    t.role === 'OWNER' ||
    t.role === 'MEMBER' ||
    t.applicationStatus === 'APPROVED';
  return {
    label: tripRole(t.role, t.applicationStatus),
    tone: joined ? 'success' : 'neutral',
  };
}

/** 说明行:「3站 · 1.2km · ¥126/人」(定稿示例),没有的项不写。 */
function tripDesc(t: TripItem): string {
  const r = t.route;
  const n = r.nodes?.length ?? 0;
  const km =
    r.distanceKm != null && r.distanceKm > 0
      ? distance(r.distanceKm * 1000)
      : null;
  return [n > 0 ? `${n}站` : null, km, routePriceLabel(r.displayPrice ?? null)]
    .filter((x): x is string => !!x)
    .join(' · ');
}

export function cardOf(e: PlanEntry): PlanCardModel {
  switch (e.kind) {
    case 'schedule': {
      const p = e.plan;
      return {
        category: '提醒',
        icon: 'bell',
        status: !p.enabled
          ? { label: '已停用', tone: 'neutral' }
          : { label: p.tag ?? '待执行', tone: 'success' },
        title: p.title,
        desc: p.line,
        muted: !p.enabled,
        needsYou: false,
      };
    }
    case 'group': {
      // 同组的几条定时任务(外卖跟进:查单、问反馈)合成一张卡,说明行列出各条;点开是整组的面板
      const g = e.group;
      return {
        category: '提醒',
        icon: 'bell',
        status: g.enabled
          ? { label: '待执行', tone: 'success' }
          : { label: '已停用', tone: 'neutral' },
        title: g.info.title,
        desc: g.members.map(m => m.memberLabel).join(' · '),
        muted: !g.enabled,
        needsYou: false,
      };
    }
    case 'agenda': {
      const a = e.item;
      const status = a.status ?? (a.done ? 'DONE' : 'SCHEDULED');
      const labels: Record<string, string> = {
        SCHEDULED: '待执行',
        QUEUED: '已取号',
        AWAITING_PAYMENT: '待付款',
        PAID: '已付款',
        READY_TO_USE: '待使用',
        DONE: '已完成',
        CANCELLED: '已取消',
      };
      const terminal = status === 'DONE' || status === 'CANCELLED';
      const date = (ms: number) => new Date(ms).toLocaleString();
      return {
        category:
          a.businessKind === 'QUEUE'
            ? '排队取号'
            : a.businessKind === 'ORDER'
            ? '代下单'
            : a.kind,
        icon: AGENDA_ICON[a.kindKey ?? ''] ?? 'bell',
        status: {
          label: labels[status] ?? status,
          tone:
            status === 'AWAITING_PAYMENT'
              ? 'payment'
              : terminal
              ? 'neutral'
              : 'success',
        },
        title: a.title,
        desc:
          [
            a.merchant,
            a.spec,
            a.quantity != null ? `×${a.quantity}` : null,
            a.amountCents != null
              ? `${a.amountEstimated ? '预估' : ''}¥${(
                  a.amountCents / 100
                ).toFixed(2)}`
              : null,
            a.queueNo ? `取号 ${a.queueNo}` : null,
            a.etaAtMs != null ? `预计 ${date(a.etaAtMs)}` : null,
            a.atMs == null ? '时间待定' : null,
            a.expiresAtMs != null ? `有效期至 ${date(a.expiresAtMs)}` : null,
            a.place,
            a.note,
            a.sourceApp,
            a.sourceOrderNo,
            a.syncState === 'CONFLICT'
              ? '同步冲突，请回原对话核对'
              : a.syncState !== 'SYNCED'
              ? '已保存本机 · 待同步'
              : null,
          ]
            .filter(Boolean)
            .join(' · ') || a.when,
        muted: terminal,
        needsYou: status === 'AWAITING_PAYMENT',
      };
    }
    case 'trip':
      return {
        category: '路线',
        icon: 'route',
        status: tripStatus(e.trip),
        title: e.trip.route.title,
        desc: tripDesc(e.trip),
        muted: false,
        needsYou: false,
      };
  }
}

export type PlanOverview = {
  /** 往后的安排(含待定),不算已过去。 */
  total: number;
  needsYou: number;
  /** 以往的安排(已过去、做完、取消的)。 */
  past: number;
  /** 下一件:往后最早的那件;没有为 null。 */
  next: PlanEntry | null;
  firstNeedsYou: PlanEntry | null;
};

export function overviewOf(d: PlanTimelineData): PlanOverview {
  const coming = [...d.days.flatMap(x => x.entries), ...d.pending];
  const mine = coming.filter(e => cardOf(e).needsYou);
  return {
    total: coming.length,
    needsYou: mine.length,
    past: d.past.length,
    next: d.days[0]?.entries[0] ?? null,
    firstNeedsYou: mine[0] ?? null,
  };
}

/** 概览卡「下一件」那格:今天写钟点,别的日子写 月/日。 */
export function nextLabel(e: PlanEntry | null, nowMs: number): string {
  if (!e || e.atMs == null) {
    return '—';
  }
  const t = new Date(e.atMs);
  const n = new Date(nowMs);
  if (
    t.getFullYear() === n.getFullYear() &&
    t.getMonth() === n.getMonth() &&
    t.getDate() === n.getDate()
  ) {
    return `${String(t.getHours()).padStart(2, '0')}:${String(
      t.getMinutes(),
    ).padStart(2, '0')}`;
  }
  return `${t.getMonth() + 1}/${t.getDate()}`;
}

/**
 * 顶上三个筛选(0.6.17):后续安排(往后的,含待定)、待处理(要你自己动手的,如待付款)、以往安排(已过去、做完、取消的)。
 * null 是默认视图:和以前一样只摆往后的(按日分组 + 待定),不高亮任何一个。再点生效的那个回到 null。
 */
export type PlanFilter = 'coming' | 'todo' | 'past';

/** 点了 [tapped] 之后生效的筛选:点生效的那个取消,点别的换过去。 */
export const toggleFilter = (
  current: PlanFilter | null,
  tapped: PlanFilter,
): PlanFilter | null => (current === tapped ? null : tapped);

/** 「{n}个后续安排」这类句子换上个数。 */
export const filterLabel = (template: string, n: number): string =>
  template.split('{n}').join(String(n));

/** 按筛选取时间线:后续 = 默认那份;待处理 = 往后里要你动手的(日期分组保留,空的日子去掉);以往 = 已过去的,按日分组、最近的在前。 */
export function filterTimeline(
  d: PlanTimelineData,
  filter: PlanFilter | null,
  nowMs: number,
): PlanTimelineData {
  switch (filter) {
    case null:
    case 'coming':
      return d;
    case 'todo': {
      const keep = (e: PlanEntry) => cardOf(e).needsYou;
      return {
        days: d.days
          .map(x => ({ ...x, entries: x.entries.filter(keep) }))
          .filter(x => x.entries.length > 0),
        pending: d.pending.filter(keep),
        past: d.past,
      };
    }
    case 'past': {
      const days: PlanTimelineData['days'] = [];
      const pending: PlanEntry[] = [];
      d.past.forEach(e => {
        if (e.atMs == null) {
          pending.push(e);
          return;
        }
        const key = localDayKey(e.atMs);
        const last = days[days.length - 1];
        if (last && last.date === key) {
          last.entries.push(e);
        } else {
          days.push({
            date: key,
            day: new Date(e.atMs).getDate(),
            label: dayLabel(e.atMs, nowMs),
            entries: [e],
          });
        }
      });
      return { days, pending, past: d.past };
    }
  }
}

function localDayKey(ms: number): string {
  const t = new Date(ms);
  return `${t.getFullYear()}-${String(t.getMonth() + 1).padStart(
    2,
    '0',
  )}-${String(t.getDate()).padStart(2, '0')}`;
}
