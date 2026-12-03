/**
 * AI Phone Use 大赛活动页的数据与纯计算(接口见后端 docs/huanger-campaign.md 6.2,文案见活动开发文档第 4 节)。
 * 页面只画;这里的函数都是纯的,单测见 __tests__/campaign.test.ts。
 */
import { api, asBizError, errorText, newIdempotencyKey, seg } from '../../api';

export type CampaignPhase =
  | 'before'
  | 'enrolling'
  | 'waiting'
  | 'liking'
  | 'ended';
export type CampaignBoard = 'popular' | 'publish' | 'usage' | 'invite';
export const BOARDS: readonly CampaignBoard[] = [
  'popular',
  'publish',
  'usage',
  'invite',
];

export type CampaignInfo = {
  id: string;
  title: string;
  phase: CampaignPhase;
  serverNow: string;
  enrollStartAt: string;
  enrollEndAt: string;
  statStartAt: string;
  statEndAt: string;
  likeStartAt: string;
  likeEndAt: string;
  rulesUrl: string | null;
  privacyUrl: string | null;
  /** 申诉截止(= 榜单冻结);统计截止后到这之前是公示期,名次可能小幅变动。老后端没有这个字段 */
  appealEndAt?: string | null;
  frozen: boolean;
  /**
   * 报名是否要求打开「路书自动分享」(按活动配置)。字段名以后端为准;老后端没有这个字段时按要求处理。
   */
  requireAutoShare?: boolean;
};

export type MyEnrollment = {
  status: 'active' | 'removed' | 'voided';
  entryNo: string;
  schoolName: string;
};

export type CampaignCurrent = {
  campaign: CampaignInfo;
  enrollment: MyEnrollment | null;
  /** 账号手机号掩码;没绑手机号为 null。 */
  phoneMask: string | null;
  /** 账号的「路书自动分享」(服务端 /routebook/settings);老后端不给为 undefined。 */
  autoShare?: boolean;
};

export type BoardItem = { id: string; title: string };
export type BoardEntry = {
  rank: number;
  accountId: string;
  nickname: string;
  avatarUrl: string | null;
  schoolName: string;
  value: number;
  item?: BoardItem;
  /** 开赛前(preStart)才有:报名时间 */
  enrolledAt?: string;
};
export type BoardMe = {
  status: 'none' | 'active' | 'removed';
  rank: number | null;
  value: number;
  item: BoardItem | null;
  gapToPrev: number | null;
  leadOverNext: number | null;
};
export type BoardView = {
  board: CampaignBoard;
  /** 这张榜还没开始统计:按报名先后排,数值都是 0(老后端没有这个字段) */
  preStart?: boolean;
  top: BoardEntry[];
  me: BoardMe;
  updatedAt: string | null;
  final: boolean;
};

export type School = { id: string; name: string; shortName: string | null };

/** 学校榜一行(只有学校,不出现个人)。 */
export type SchoolEntry = {
  rank: number;
  schoolId: string;
  schoolName: string;
  /** 本校有得分的学生人数 */
  members: number;
  value: number;
};
export type SchoolMe = {
  status: 'none' | 'active' | 'removed';
  schoolName: string | null;
  /** 我的学校在不在学校库里(不在的不计入学校榜) */
  schoolListed: boolean;
  rank: number | null;
  value: number;
  members: number;
  gapToPrev: number | null;
  leadOverNext: number | null;
};
export type SchoolBoardView = {
  board: 'school';
  top: SchoolEntry[];
  me: SchoolMe;
  updatedAt: string | null;
  final: boolean;
};

/** 活动页两个页签。 */
export type CampaignTab = 'person' | 'school';

const H = '/v1/huanger';

export type SendPhoneCodeView = {
  ok: true;
  resendAfterSec: number;
  expiresInSec: number;
};

export const campaignApi = {
  current: (): Promise<CampaignCurrent | null> =>
    api
      .get<{ current: CampaignCurrent | null }>(`${H}/campaigns/current`)
      .then(d => d.current ?? null),
  board: (id: string, board: CampaignBoard): Promise<BoardView> =>
    api.get<BoardView>(`${H}/campaigns/${seg(id)}/boards/${board}`),
  schoolBoard: (id: string): Promise<SchoolBoardView> =>
    api.get<SchoolBoardView>(`${H}/campaigns/${seg(id)}/boards/school`),
  sendPhoneCode: (id: string, phone: string): Promise<SendPhoneCodeView> =>
    api.send<SendPhoneCodeView>(
      'POST',
      `${H}/campaigns/${seg(id)}/send-phone-code`,
      { phone },
    ),
  enroll: (
    id: string,
    body: {
      name: string;
      phone: string;
      phoneCode: string;
      schoolId: string;
      autoShare?: true;
    },
  ): Promise<CampaignCurrent> =>
    api.send<CampaignCurrent>(
      'POST',
      `${H}/campaigns/${seg(id)}/enroll`,
      { ...body, agreed: true },
      { idempotencyKey: newIdempotencyKey() },
    ),
  /** 打开「路书自动分享」(和设置 › 路书分享是同一个开关,原生侧回到前台时对账)。 */
  enableAutoShare: (): Promise<void> =>
    api.call('PUT', `${H}/routebook/settings`, { autoShare: true }),
  schools: (q: string): Promise<School[]> =>
    api
      .get<{ items?: School[] }>(`${H}/schools`, { q, limit: 20 })
      .then(d => d.items ?? []),
};

/** 每张榜的名字、单位、标题图。 */
export const BOARD_META: Record<
  CampaignBoard,
  { title: string; unit: string; part: string }
> = {
  popular: { title: '路书人气榜', unit: '赞', part: 'PART 01' },
  publish: {
    title: '路书发布榜',
    unit: '篇',
    part: 'PART 02',
  },
  usage: { title: '路书使用榜', unit: '次', part: 'PART 03' },
  invite: {
    title: '新用户邀请榜',
    unit: '人',
    part: 'PART 04',
  },
};

/** 数值:<1 万原样带千分位(9,876);≥1 万 x.xW(去掉 .0)。 */
export function formatValue(n: number): string {
  const v = Math.max(0, Math.floor(n));
  if (v < 10000) {
    return v.toString().replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  }
  const w = Math.floor(v / 1000) / 10;
  return `${w.toFixed(1).replace(/\.0$/, '')}W`;
}

/** 名次:两位补零(04);>9999 显示 1W+。 */
export function formatRank(rank: number): string {
  if (rank > 9999) {
    return '1W+';
  }
  return rank < 10 ? `0${rank}` : String(rank);
}

/** 昵称最长 10 字,超出加「…」(按字符算,不切坏表情)。 */
export function clipName(name: string, max = 10): string {
  const chars = Array.from(name.trim());
  return chars.length > max
    ? `${chars.slice(0, max).join('')}…`
    : chars.join('');
}

const pad = (n: number) => (n < 10 ? `0${n}` : String(n));

/** 北京时间「11 月 18 日 12:00」。 */
export function beijingMdHm(iso: string): string {
  const d = new Date(Date.parse(iso) + 8 * 3600_000);
  return `${d.getUTCMonth() + 1} 月 ${d.getUTCDate()} 日 ${pad(
    d.getUTCHours(),
  )}:${pad(d.getUTCMinutes())}`;
}

/** 榜上一行的数值:开赛前是报名时间,否则是成绩。 */
export function entryValue(e: BoardEntry, unit: string): string {
  return e.enrolledAt != null
    ? `${beijingShort(e.enrolledAt)} 报名`
    : `${formatValue(e.value)}${unit}`;
}

/** 北京时间「11-18 12:30」(上次更新)。 */
export function beijingShort(iso: string): string {
  const d = new Date(Date.parse(iso) + 8 * 3600_000);
  return `${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())} ${pad(
    d.getUTCHours(),
  )}:${pad(d.getUTCMinutes())}`;
}

/** 按此刻(已校正到服务器时间)算阶段,和后端 phaseAt 一致。 */
export function phaseAt(c: CampaignInfo, nowMs: number): CampaignPhase {
  const t = (s: string) => Date.parse(s);
  const end = Math.max(t(c.statEndAt), t(c.likeEndAt));
  if (nowMs >= end) {
    return 'ended';
  }
  if (nowMs < t(c.enrollStartAt)) {
    return 'before';
  }
  if (nowMs < t(c.enrollEndAt)) {
    return 'enrolling';
  }
  return nowMs < t(c.likeStartAt) ? 'waiting' : 'liking';
}

/** 「X 天 X 时 X 分」(不足 1 分算 1 分,免得 0 分还没切阶段)。 */
export function dhm(ms: number): string {
  const mins = Math.max(1, Math.ceil(ms / 60_000));
  const d = Math.floor(mins / 1440);
  const h = Math.floor((mins % 1440) / 60);
  const m = mins % 60;
  return `${d} 天 ${h} 时 ${m} 分`;
}

/** 当前阶段倒计到哪个节点、这个节点叫什么(读屏用;画面上只显示天时分)。 */
function countdownTarget(
  c: CampaignInfo,
  nowMs: number,
): { label: string; at: number } | null {
  const t = (s: string) => Date.parse(s);
  switch (phaseAt(c, nowMs)) {
    case 'before':
      return { label: '距报名开放', at: t(c.enrollStartAt) };
    case 'enrolling':
      return { label: '距报名截止', at: t(c.enrollEndAt) };
    case 'waiting':
      return { label: '距点赞开启', at: t(c.likeStartAt) };
    case 'liking':
      return {
        label: '距比赛截止',
        at: Math.max(t(c.statEndAt), t(c.likeEndAt)),
      };
    case 'ended':
      return null;
  }
}

/** 比赛截止后的一句话:冻结前是公示期(结果核验中),冻结后最终结果已公布。 */
function endedText(c: CampaignInfo): string {
  return c.frozen ? '比赛已结束，最终结果已公布' : '比赛已截止，结果核验中';
}

/** 头图「倒计时」框里的字:只有「X 天 X 时 X 分」;比赛截止后显示结果核验中 / 已公布。 */
export function countdownText(c: CampaignInfo, nowMs: number): string {
  const x = countdownTarget(c, nowMs);
  return x ? dhm(x.at - nowMs) : endedText(c);
}

/** 倒计时的读屏文字(带上倒计的是哪个节点,文档 4.2)。 */
export function countdownLabel(c: CampaignInfo, nowMs: number): string {
  const x = countdownTarget(c, nowMs);
  return x ? `${x.label}：${dhm(x.at - nowMs)}` : endedText(c);
}

/**
 * 榜单底部的更新时间:最终榜「最终数据」;统计截止后、冻结前(公示期)「公示中 · 上次更新」,
 * 公示期还会照常每 30 分钟更新、名次可能小幅变动;其余「上次更新」。
 */
export function updatedText(
  view: { final: boolean; updatedAt: string },
  phase: CampaignPhase,
): string {
  const at = beijingShort(view.updatedAt);
  if (view.final) {
    return `最终数据 ${at}`;
  }
  return phase === 'ended' ? `公示中 · 上次更新 ${at}` : `上次更新 ${at}`;
}

export type BottomButton = {
  label: string;
  enabled: boolean;
  /** 点了做什么:报名浮层 / 打开保姆攻略页;不可点为 null。 */
  action: 'enroll' | 'guide' | null;
};

/** 底部按钮(文档 4.5);报过名后换成「保姆攻略」,点进攻略页。 */
export function bottomButton(
  cur: CampaignCurrent,
  phase: CampaignPhase,
): BottomButton {
  if (cur.enrollment && cur.enrollment.status !== 'voided') {
    return { label: '保姆攻略', enabled: true, action: 'guide' };
  }
  if (phase === 'before') {
    return {
      label: `${beijingMdHm(cur.campaign.enrollStartAt)} 开放报名`,
      enabled: false,
      action: null,
    };
  }
  if (phase === 'enrolling') {
    return { label: '立即报名', enabled: true, action: 'enroll' };
  }
  return { label: '报名已截止', enabled: false, action: null };
}

export type MyBar = {
  /** 左边名次:数字串、「未上榜」或「—」。 */
  rank: string;
  text: string;
  /** 右边按钮:报名 / 找晃儿办事 / 没有。 */
  action: 'enroll' | 'work' | null;
};

/** 人气榜点赞还没开始统计(likeStartAt 前)。 */
export function likesNotStarted(c: CampaignInfo, nowMs: number): boolean {
  return nowMs < Date.parse(c.likeStartAt);
}

/** 已报名、还是 0 时的鼓励语(文档 4.3「快去拿下第一个 赞/篇/次/人」,按量词改写通顺)。 */
const FIRST_GOAL: Record<CampaignBoard, string> = {
  popular: '快去拿下第一个赞',
  publish: '快去发布第一篇路书',
  usage: '快去拿下第一次使用',
  invite: '快去邀请第一位新用户',
};

/** 我的排名条(文档 4.3 第 4 条)。 */
export function myBar(
  board: CampaignBoard,
  me: BoardMe,
  cur: CampaignCurrent,
  phase: CampaignPhase,
  nowMs: number,
  preStart = false,
): MyBar {
  const unit = BOARD_META[board].unit;
  if (me.status === 'removed') {
    return {
      rank: '—',
      text: '你已被移出榜单，如有疑问请联系客服',
      action: null,
    };
  }
  if (me.status === 'none') {
    return phase === 'before' || phase === 'enrolling'
      ? {
          rank: '—',
          text: '报名后的成绩才计入榜单',
          action: phase === 'enrolling' ? 'enroll' : null,
        }
      : { rank: '—', text: '你未报名本次比赛', action: null };
  }
  if (preStart) {
    return {
      rank: me.rank != null ? formatRank(me.rank) : '—',
      text:
        board === 'popular'
          ? `按报名先后排位\n${beijingMdHm(cur.campaign.likeStartAt)} 开始统计`
          : '按报名先后排位，开赛后按成绩排名',
      action: 'work',
    };
  }
  if (board === 'popular' && likesNotStarted(cur.campaign, nowMs)) {
    return {
      rank: '—',
      text: `${beijingMdHm(cur.campaign.likeStartAt)} 开始统计`,
      action: 'work',
    };
  }
  if (phase === 'ended') {
    return {
      rank: me.rank != null ? formatRank(me.rank) : '未上榜',
      text: `${formatValue(me.value)} ${unit}`,
      action: null,
    };
  }
  if (me.rank == null || me.value <= 0) {
    // 已报名还没成绩:后端按报名先后排在有成绩的人后面,有名次就显示名次
    return {
      rank: me.rank != null ? formatRank(me.rank) : '未上榜',
      text: FIRST_GOAL[board],
      action: 'work',
    };
  }
  if (me.rank === 1) {
    return {
      rank: '1',
      text: `领先第二名：${formatValue(me.leadOverNext ?? me.value)} ${unit}`,
      action: 'work',
    };
  }
  return {
    rank: formatRank(me.rank),
    text: `距离上一名：${formatValue(me.gapToPrev ?? 0)} ${unit}`,
    action: 'work',
  };
}

/** 学校榜标题、单位(学校分数 = 本校所有报名学生所有路书的点赞之和)。 */
export const SCHOOL_META = { title: '学校榜', unit: '赞', part: 'PART 01' };

/** 学校图标里的字:学校名第一个字(「中国地质大学（武汉）」→「中」)。 */
export function schoolMark(name: string): string {
  return Array.from(name.trim())[0] ?? '校';
}

/** 「N 人参赛」。 */
export function membersText(n: number): string {
  return `${n} 人参赛`;
}

/** 学校榜底部「我的学校」排名条(学校榜梳理 v3 第 3.3 节)。 */
export function schoolBar(
  me: SchoolMe,
  cur: CampaignCurrent,
  phase: CampaignPhase,
  nowMs: number,
): MyBar {
  const unit = SCHOOL_META.unit;
  const school = me.schoolName ?? '';
  if (me.status === 'removed') {
    return {
      rank: '—',
      text: '你已被移出榜单，如有疑问请联系客服',
      action: null,
    };
  }
  if (me.status === 'none') {
    return phase === 'before' || phase === 'enrolling'
      ? {
          rank: '—',
          text: '报名后为你的学校加分',
          action: phase === 'enrolling' ? 'enroll' : null,
        }
      : { rank: '—', text: '你未报名本次比赛', action: null };
  }
  if (!me.schoolListed) {
    return {
      rank: '—',
      text: '你的学校暂未收录，成绩只计入个人榜',
      action: null,
    };
  }
  if (likesNotStarted(cur.campaign, nowMs)) {
    return {
      rank: '—',
      text: `${school}\n${beijingMdHm(cur.campaign.likeStartAt)} 开始统计`,
      action: 'work',
    };
  }
  if (phase === 'ended') {
    return {
      rank: me.rank != null ? formatRank(me.rank) : '未上榜',
      text: `${school}\n最终 ${formatValue(me.value)} ${unit}`,
      action: null,
    };
  }
  if (me.rank == null || me.value <= 0) {
    return {
      rank: '未上榜',
      text: `${school}\n快去为学校拿下第一个赞`,
      action: 'work',
    };
  }
  if (me.rank === 1) {
    return {
      rank: '1',
      text: `${school}\n领先第二名：${formatValue(
        me.leadOverNext ?? me.value,
      )} ${unit}`,
      action: 'work',
    };
  }
  return {
    rank: formatRank(me.rank),
    text: `${school}\n距离上一名：${formatValue(me.gapToPrev ?? 0)} ${unit}`,
    action: 'work',
  };
}

/** 报名姓名:2–20 个字,中文、英文字母、「·」(和后端 normalizeEnrollName 同一规则);不合格为 null。 */
export function normalizeName(raw: string): string | null {
  const s = raw
    .trim()
    .replace(/[•．.・]/g, '·')
    .replace(/\s+/g, ' ');
  const n = Array.from(s).length;
  if (n < 2 || n > 20) {
    return null;
  }
  if (!/^[\p{Script=Han}A-Za-z·]+(?: [A-Za-z·]+)*$/u.test(s)) {
    return null;
  }
  if (s.startsWith('·') || s.endsWith('·')) {
    return null;
  }
  return s;
}

/** 「找晃儿办事」预填的话(文档 4.3)。 */
export const WORK_PROMPT = '帮我办件事，办成后分享成路书';

/** 报名与发码失败时的话:自动分享、禁报、手机号与短信验证码错误给出明确中文提示。 */
export function enrollErrorText(e: unknown): string {
  const err = asBizError(e);
  switch (err.code) {
    case 'auto_share_required':
      return '报名需要先打开「路书自动分享」';
    case 'enroll_banned':
      return '你关闭过路书自动分享，本届大赛报名和积分已作废，本届不能再报名';
    case 'bad_phone':
      return '请填写正确的 11 位手机号';
    case 'bad_phone_code':
      return err.message.trim() || '验证码不正确或已过期';
    case 'phone_taken':
      return '这个手机号已经报过名了';
    case 'already_enrolled':
      return '你已经报过名了';
    case 'send_code_failed':
      return '验证码发送太频繁，请稍后再试';
    case 'rate_limited':
      return '操作太频繁，请稍后再试';
    default:
      return errorText(e);
  }
}

/** 这届活动报名要不要求打开自动分享;后端没给这个字段按要求处理。 */
export function requiresAutoShare(c: CampaignInfo): boolean {
  return c.requireAutoShare !== false;
}

/** 已报名(有效)、活动要求、服务端记的自动分享却关着:提示开启。老后端不给 autoShare 时不提示。 */
export function needsAutoShare(cur: CampaignCurrent): boolean {
  return (
    requiresAutoShare(cur.campaign) &&
    cur.enrollment?.status === 'active' &&
    cur.autoShare === false
  );
}

/** 「提示开启自动分享」只提示一次:按活动记在本机缓存里。 */
export const autoSharePromptKey = (campaignId: string) =>
  `campaign-autoshare-prompt-${campaignId}`;
