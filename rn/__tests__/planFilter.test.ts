/**
 * 0.6.17 纯逻辑:安排页三个筛选(计数 / 切换 / 取列表)、打开对话的定位串、「闲晃天数」显示名。
 */
import {
  filterLabel,
  filterTimeline,
  overviewOf,
  toggleFilter,
} from '../src/pages/plan/cards';
import { buildTimeline } from '../src/pages/plan/timeline';
import type { AgendaEntry, ScheduleItem } from '../src/pages/plan/types';
import {
  focusOf,
  focusRun,
  focusNear,
  focusText,
  focusTrigger,
  reminderFocus,
} from '../src/nav/focus';
import { trackName } from '../src/api/bizApi';

const local = (y: number, m: number, d: number, h = 0, min = 0) =>
  new Date(y, m - 1, d, h, min).getTime();
const NOW = local(2026, 11, 8, 10);

const sched = (p: Partial<ScheduleItem> & { id: string }): ScheduleItem => ({
  threadId: 'c1',
  title: p.id,
  goal: p.id,
  enabled: true,
  nextAtMs: NOW + 3600_000,
  canToggle: true,
  tag: null,
  line: '',
  last: '',
  delivered: false,
  editTime: '',
  group: null,
  memberLabel: p.id,
  memberLine: p.id,
  ...p,
});

const agendaItem = (
  p: Partial<AgendaEntry> & { id: string; atMs: number | null },
): AgendaEntry =>
  ({
    threadId: 'c2',
    title: p.id,
    endMs: null,
    done: false,
    when: '',
    kind: '车票',
    kindKey: 'ticket',
    place: null,
    note: null,
    ...p,
  } as AgendaEntry);

const keys = (d: ReturnType<typeof buildTimeline>) => [
  ...d.days.flatMap(x => x.entries.map(e => e.key)),
  ...d.pending.map(e => e.key),
];

describe('安排筛选', () => {
  const data = () =>
    buildTimeline(
      [
        sched({ id: 'soon' }),
        sched({ id: 'old1', enabled: false, nextAtMs: local(2026, 11, 7, 8) }),
        sched({ id: 'old2', enabled: false, nextAtMs: local(2026, 11, 7, 9) }),
        sched({ id: 'old3', enabled: false, nextAtMs: local(2026, 11, 5, 9) }),
      ],
      [],
      [
        agendaItem({
          id: 'pay',
          atMs: local(2026, 11, 10, 12),
          status: 'AWAITING_PAYMENT',
        }),
        agendaItem({ id: 'free', atMs: local(2026, 11, 10, 15) }),
      ],
      NOW,
    );

  it('三个计数:后续(往后全部)、待处理(要你动手)、以往', () => {
    const o = overviewOf(data());
    expect([o.total, o.needsYou, o.past]).toEqual([3, 1, 3]);
  });

  it('toggleFilter:点生效的取消,点别的换过去', () => {
    expect(toggleFilter(null, 'todo')).toBe('todo');
    expect(toggleFilter('todo', 'todo')).toBeNull();
    expect(toggleFilter('todo', 'past')).toBe('past');
    expect(toggleFilter('past', 'coming')).toBe('coming');
  });

  it('filterLabel 换上个数', () => {
    expect(filterLabel('{n}个后续安排', 3)).toBe('3个后续安排');
    expect(filterLabel('{n} upcoming', 0)).toBe('0 upcoming');
    expect(filterLabel('没有占位', 2)).toBe('没有占位');
  });

  it('不筛和「后续」都是默认那份', () => {
    const d = data();
    expect(filterTimeline(d, null, NOW)).toBe(d);
    expect(filterTimeline(d, 'coming', NOW)).toBe(d);
    expect(keys(d)).toEqual(['t:soon', 'a:pay', 'a:free']);
  });

  it('待处理:只留要你动手的,空的日子去掉', () => {
    const f = filterTimeline(data(), 'todo', NOW);
    expect(keys(f)).toEqual(['a:pay']);
    expect(f.days).toHaveLength(1);
  });

  it('以往:已过去的按日分组、最近的在前', () => {
    const f = filterTimeline(data(), 'past', NOW);
    expect(f.days.map(x => x.date)).toEqual(['2026-11-07', '2026-11-05']);
    expect(f.days[0]!.entries.map(e => e.key)).toEqual(['t:old2', 't:old1']);
    expect(f.days[0]!.label).toBe('11月7日');
    expect(f.pending).toEqual([]);
  });

  it('什么都没有时三类都空', () => {
    const empty = buildTimeline([], [], [], NOW);
    expect(overviewOf(empty).past).toBe(0);
    expect(keys(filterTimeline(empty, 'past', NOW))).toEqual([]);
    expect(keys(filterTimeline(empty, 'todo', NOW))).toEqual([]);
  });
});

describe('打开对话的定位串', () => {
  it('run / trigger 空的给 null', () => {
    expect(focusRun('r1')).toBe('run:r1');
    expect(focusRun(' ')).toBeNull();
    expect(focusRun(null)).toBeNull();
    expect(focusTrigger('t1')).toBe('trigger:t1');
    expect(focusTrigger(undefined)).toBeNull();
  });

  it('focusOf 去空、去重、保序', () => {
    expect(focusOf('trigger:a', null, 'run:b', 'trigger:a', 'run:')).toBe(
      'trigger:a|run:b',
    );
    expect(focusOf(null, undefined, '')).toBeNull();
  });

  it('本机提醒:先那一轮,再这个计划最近一次', () => {
    expect(
      reminderFocus({
        triggerId: 't1',
        threadId: 'c9',
        text: 'x',
        atMs: 123,
      } as Parameters<typeof reminderFocus>[0]),
    ).toBe('text:x|run:reminder:t1:123|trigger:t1'.replace('text:x|', ''));
  });

  // 0721 线上:「晃儿提醒 11:00 该交物业费了」点进对话停在末尾。0.6.17 起提醒不写进对话,
  // run:reminder:… / trigger:… 在对话里永远找不到;要先定位到建这条提醒的那一轮(originRun)
  it('晃儿通知的提醒:先定位到建它的那一轮,再按原文兜底', () => {
    const f = reminderFocus({
      triggerId: 't1',
      threadId: 'c9',
      text: '该交物业费了，记得去缴费哦。',
      atMs: 123,
      originRun: 'k-create',
    });
    expect(f?.split('|')[0]).toBe('run:k-create');
    expect(f).toBe(
      'run:k-create|text:该交物业费了，记得去缴费哦。|run:reminder:t1:123|trigger:t1',
    );
  });

  it('原文、时间兜底的拼法', () => {
    expect(focusText(' a | b ')).toBe('text:ab');
    expect(focusText('x')).toBeNull();
    expect(focusNear(5)).toBe('near:5');
    expect(focusNear(null)).toBeNull();
  });
});

describe('闲晃天数', () => {
  it('后端的「闲晃 X 天」和空名显示成「闲晃天数」,别的线不动', () => {
    expect(trackName('ACTIVE_DAYS', '闲晃 X 天')).toBe('闲晃天数');
    expect(trackName('ACTIVE_DAYS', '闲晃x天')).toBe('闲晃天数');
    expect(trackName('ACTIVE_DAYS', '')).toBe('闲晃天数');
    expect(trackName('ACTIVE_DAYS', '常来常往')).toBe('常来常往');
    expect(trackName('ROUTES', '闲晃 X 天')).toBe('闲晃 X 天');
  });
});
