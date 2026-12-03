/**
 * 安排页从原生桥拿到的整份安排(`RnPlans.snapshot()`,app/.../ui/biz/RnPlans.kt)。卡片上的文字(重复规则、上次结果、
 * 小标签、记下的事的时间与类型)都由 Kotlin 用 Compose 安排页同一份 `ScheduleCopy` / `PlanTimeline` 算好,跟着 App 语言。
 */

/** 一条定时任务(`TriggerDefinition` + 最近一次执行记录)。 */
export type ScheduleItem = {
  id: string;
  threadId: string;
  /** 提醒原文,没有时是要做的事。 */
  title: string;
  /** 要做的事(删除确认里显示这句,同 Compose)。 */
  goal: string;
  enabled: boolean;
  nextAtMs: number;
  /** 一次性的做完后不能再打开(`ScheduleCopy.canToggle`)。 */
  canToggle: boolean;
  /** 时间线上循环任务的小标签(「每天」「每周三」);一次性的为 null。 */
  tag: string | null;
  /** 第二行:重复规则与下次时间(停用的写状态)。 */
  line: string;
  /** 第三行:上次时间与结果。 */
  last: string;
  /** 最近一次已送达:第三行用成功色。 */
  delivered: boolean;
  /** 改时间输入框的初值(本地时间 yyyy-MM-dd HH:mm)。 */
  editTime: string;
  /** 同属一件事的组名(外卖跟进 `delivery:<订单>`);没有为 null,照旧一条一张卡。 */
  group: string | null;
  /** 组卡里这一条叫什么(查单、问反馈)。 */
  memberLabel: string;
  /** 组卡里这一行:叫什么 · 时间(· 上次结果)。 */
  memberLine: string;
  /** 历次执行新开的对话(周期任务每次一个),新的在前;旧宿主没有。 */
  chats?: PlanChatRef[];
  /** 建这条计划的那一轮(`TriggerDefinition.originRun`);「看对话」定位用,旧计划为 null。 */
  originRun?: string | null;
};

/** 安排生成的一个对话(`PlanChat`):标题「安排名 · 日期」。 */
export type PlanChatRef = {
  conversationId: string;
  title: string;
  dueAtMs: number;
};

/** 同组的几条合成的一张卡(`RnPlans` 的 groups):标题已按 App 语言算好。 */
export type ScheduleGroupInfo = {
  group: string;
  title: string;
  threadId: string;
};

/** 晃儿记下的一件事(`AgendaItem`)。 */
export type AgendaEntry = {
  id: string;
  threadId: string;
  /** 记下这件事的那一轮(`AgendaItem.runId`);「看对话」定位用,没有为 null。 */
  runId?: string | null;
  /** 记下的时刻;旧条目没有 runId 时「看对话」按它找最近的晃儿回复。 */
  createdAtMs?: number | null;
  title: string;
  atMs: number | null;
  businessKind?: string;
  status?: string;
  syncState?: string;
  expiresAtMs?: number | null;
  merchant?: string | null;
  spec?: string | null;
  quantity?: number | null;
  amountCents?: number | null;
  amountEstimated?: boolean;
  queueNo?: string | null;
  etaAtMs?: number | null;
  sourceApp?: string | null;
  sourceOrderNo?: string | null;
  endMs: number | null;
  done: boolean;
  /** 第二行:时间与地点(`PlanTimeline.agendaWhen`)。 */
  when: string;
  /** 车票、订座、用车……(`PlanTimeline.kindLabel`)。 */
  kind: string;
  /** 类型的英文键(`AgendaKind.wire`:ticket / booking / ride / appointment / todo / other),选图标用。 */
  kindKey?: string;
  /** 地点、备注;没有为 null。 */
  place?: string | null;
  note?: string | null;
};

/** 界面文字(Compose 用 tr(...) 取的那些),Kotlin 按 App 语言给。 */
export type PlanLabels = {
  viewTimeline: string;
  viewRepeating: string;
  openChat: string;
  /** 「历次执行」:操作面板里列出这条安排新开过的对话。旧宿主没有。 */
  pastRuns?: string;
  runNow: string;
  editTime: string;
  delete: string;
  cancel: string;
  save: string;
  editTitle: string;
  editLabel: string;
  preview: string;
  deleteTitle: string;
  alarmTitle: string;
  alarmBody: string;
  turnOn: string;
  /** 「进行中 3」。 */
  running: string;
  /** 「已停用 1」。 */
  stopped: string;
  empty: string;
  noneRunning: string;
  noneStopped: string;
  footer: string;
  groupDelete: string;
  groupDeleteTitle: string;
  groupDeleteBody: string;
  /** 顶上三个筛选(0.6.17):「{n}个后续安排」「{n}个待处理」「{n}个以往安排」,{n} 换成个数。 */
  filterComing: string;
  filterTodo: string;
  filterPast: string;
  /** 筛完没有的时候。 */
  filterEmpty: string;
};

export type PlansSnapshot = {
  /** 系统准许了准时闹钟;没准许时两边顶上都有一张提示卡。 */
  exact: boolean;
  schedules: ScheduleItem[];
  groups: ScheduleGroupInfo[];
  agenda: AgendaEntry[];
  labels: PlanLabels;
};

/** 还没读到(或桥给的不全)时的文字:同 values-zh 的那几条。 */
export const FALLBACK_LABELS: PlanLabels = {
  viewTimeline: '时间线',
  viewRepeating: '定时任务',
  openChat: '看对话',
  runNow: '立即执行',
  editTime: '改时间',
  delete: '删除',
  cancel: '取消',
  save: '保存',
  editTitle: '修改下次时间',
  editLabel: '本地时间：yyyy-MM-dd HH:mm',
  preview: '本次修改后的接下来几次触发：',
  deleteTitle: '删除这条安排？',
  alarmTitle: '定时任务需要「闹钟和提醒」权限',
  alarmBody: '没有这个权限,定时任务到点可能不准时,甚至不会启动。开一次就行。',
  turnOn: '去开启',
  running: '进行中 0',
  stopped: '已停用 0',
  empty: '还没有安排\n在对话里告诉闲晃什么时候提醒你，或什么时候帮你做事。',
  noneRunning: '没有进行中的安排',
  noneStopped: '没有已停用的安排',
  footer:
    '点右边「⋯」可以改时间、删除。在对话里说「每天 8 点…」「降价了告诉我」也能建，同一时间的同一件事不会重复建，结果会发回建它的那个对话。定时触发可能受系统省电影响；停用或删除只影响后续触发。',
  groupDelete: '删除整组',
  groupDeleteTitle: '删除这组跟进？',
  groupDeleteBody: '这一单的查单和问反馈都会撤掉。',
  filterComing: '{n}个后续安排',
  filterTodo: '{n}个待处理',
  filterPast: '{n}个以往安排',
  filterEmpty: '这一类暂时没有安排',
};

export const EMPTY_PLANS: PlansSnapshot = {
  exact: true,
  schedules: [],
  groups: [],
  agenda: [],
  labels: FALLBACK_LABELS,
};

const str = (v: unknown, d = ''): string => (typeof v === 'string' ? v : d);
const num = (v: unknown): number | null =>
  typeof v === 'number' && Number.isFinite(v) ? v : null;

/** 解析桥给的 JSON 文本;缺字段的条目丢掉,缺的文字用 [FALLBACK_LABELS]。 */
export function parsePlans(json: string): PlansSnapshot {
  const v = JSON.parse(json || '{}') as Record<string, unknown>;
  const rawLabels = (v.labels ?? {}) as Record<string, unknown>;
  const labels = { ...FALLBACK_LABELS };
  (Object.keys(labels) as Array<keyof PlanLabels>).forEach(k => {
    if (typeof rawLabels[k] === 'string') {
      labels[k] = rawLabels[k] as string;
    }
  });
  const list = (x: unknown) =>
    (Array.isArray(x) ? x : []) as Array<Record<string, unknown>>;
  const schedules = list(v.schedules).flatMap((o): ScheduleItem[] => {
    const id = str(o.id);
    const nextAtMs = num(o.nextAtMs);
    if (!id || nextAtMs == null) {
      return [];
    }
    return [
      {
        id,
        threadId: str(o.threadId),
        title: str(o.title),
        goal: str(o.goal, str(o.title)),
        enabled: o.enabled === true,
        nextAtMs,
        canToggle: o.canToggle !== false,
        tag: typeof o.tag === 'string' && o.tag ? o.tag : null,
        line: str(o.line),
        last: str(o.last),
        delivered: o.delivered === true,
        editTime: str(o.editTime),
        group: typeof o.group === 'string' && o.group ? o.group : null,
        memberLabel: str(o.memberLabel, str(o.title)),
        memberLine: str(o.memberLine, str(o.line)),
        originRun: str(o.originRun) || null,
      },
    ];
  });
  const groups = list(v.groups).flatMap((o): ScheduleGroupInfo[] => {
    const group = str(o.group);
    return group
      ? [{ group, title: str(o.title, group), threadId: str(o.threadId) }]
      : [];
  });
  const agenda = list(v.agenda).flatMap((o): AgendaEntry[] => {
    const id = str(o.id);
    const atMs = num(o.atMs);
    if (!id) {
      return [];
    }
    return [
      {
        id,
        threadId: str(o.threadId),
        runId: str(o.runId) || null,
        createdAtMs: num(o.createdAtMs),
        title: str(o.title),
        atMs,
        endMs: num(o.endMs),
        businessKind: str(o.businessKind, 'TASK'),
        status: str(o.status, o.done === true ? 'DONE' : 'SCHEDULED'),
        syncState: str(o.syncState, 'PENDING'),
        expiresAtMs: num(o.expiresAtMs),
        merchant: str(o.merchant) || null,
        spec: str(o.spec) || null,
        quantity: num(o.quantity),
        amountCents: num(o.amountCents),
        amountEstimated: o.amountEstimated === true,
        queueNo: str(o.queueNo) || null,
        etaAtMs: num(o.etaAtMs),
        sourceApp: str(o.sourceApp) || null,
        sourceOrderNo: str(o.sourceOrderNo) || null,
        done: o.done === true,
        when: str(o.when),
        kind: str(o.kind),
        kindKey: str(o.kindKey),
        place: str(o.place) || null,
        note: str(o.note) || null,
      },
    ];
  });
  return { exact: v.exact !== false, schedules, groups, agenda, labels };
}

/** 改时间的预览(`RnPlans.preview`)。 */
export type TimePreview = { valid: boolean; times: string[] };

export function parsePreview(json: string): TimePreview {
  const v = JSON.parse(json || '{}') as Record<string, unknown>;
  const times = Array.isArray(v.times)
    ? v.times.filter((t): t is string => typeof t === 'string')
    : [];
  return { valid: v.valid === true, times };
}
