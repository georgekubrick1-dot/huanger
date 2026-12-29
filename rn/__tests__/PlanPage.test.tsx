import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { PlanPage } from '../src/pages/plan/PlanPage';
import {
  cardOf,
  isPlannedTrip,
  nextLabel,
  overviewOf,
} from '../src/pages/plan/cards';
import {
  buildTimeline,
  dayLabel,
  timeLabel,
  tripTime,
} from '../src/pages/plan/timeline';
import { parsePlans, parsePreview } from '../src/pages/plan/types';
import type { AgendaEntry, ScheduleItem } from '../src/pages/plan/types';
import type { TripItem } from '../src/api/models';
import { XhThemeProvider } from '../src/theme';
import { fakeEvents, fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText, byTestId, flatStyle, pressable } from './helpers';

// 时间线按手机时区分日(同 Compose 的 ZoneId.systemDefault()):这里用本地时间构造,跑在哪个时区都一样
const local = (y: number, m: number, d: number, h = 0, min = 0) =>
  new Date(y, m - 1, d, h, min).getTime();
// 2026-11-08(周日)10:00
const NOW = local(2026, 11, 8, 10);

const sched = (p: Partial<ScheduleItem> & { id: string }): ScheduleItem => ({
  threadId: 'c1',
  title: p.id,
  goal: p.id,
  enabled: true,
  nextAtMs: NOW + 3600_000,
  canToggle: true,
  tag: null,
  line: '仅一次 · 下次 2026-11-08 11:00',
  last: '还没执行过',
  delivered: false,
  editTime: '2026-11-08 11:00',
  group: null,
  memberLabel: p.id,
  memberLine: p.id,
  ...p,
});

const agendaItem = (
  p: Partial<AgendaEntry> & { id: string; atMs: number },
): AgendaEntry => ({
  threadId: 'c2',
  title: p.id,
  endMs: null,
  done: false,
  when: '11月8日 12:00',
  kind: '车票',
  kindKey: 'ticket',
  place: null,
  note: null,
  ...p,
});

const trip = (id: string, departureAt: string | null, draft = false) =>
  ({
    route: {
      id,
      title: `路线${id}`,
      cityName: null,
      date: null,
      description: null,
      status: draft ? 'DRAFT' : 'PUBLISHED',
      recruitmentStatus: null,
      meetingName: null,
      maxParticipants: null,
      memberCount: 0,
      applyDeadlineAt: null,
      requiresApproval: false,
      coverUrl: null,
      nodes: [],
      ownerId: null,
      departureAt,
    },
    role: 'OWNER',
    applicationStatus: null,
    draft,
  } as unknown as TripItem);

const iso = (ms: number) => new Date(ms).toISOString();

describe('安排时间线的合并与分组(照 PlanTimeline.build)', () => {
  it('按时间排、按日分组;同一时间定时任务在前、记下的事其次、路线最后;重复路线只留一条', () => {
    const at = NOW + 2 * 3600_000;
    const d = buildTimeline(
      [
        sched({ id: 't1', nextAtMs: at }),
        sched({ id: 't2', nextAtMs: local(2026, 11, 9, 8) }),
      ],
      [
        trip('r1', iso(at)),
        trip('r2', iso(local(2026, 11, 11, 9))),
        trip('r3', null, true),
        trip('r1', iso(at)),
      ],
      [agendaItem({ id: 'a1', atMs: at })],
      NOW,
    );
    expect(d.days.map(x => x.label)).toEqual([
      '今天 · 11月8日',
      '明天 · 11月9日',
      '周三 · 11月11日',
    ]);
    expect(d.days.map(x => x.day)).toEqual([8, 9, 11]);
    expect(d.days[0]!.entries.map(e => e.key)).toEqual([
      't:t1',
      'a:a1',
      'r:r1',
    ]);
    expect(d.pending.map(e => e.key)).toEqual(['r:r3']);
  });

  it('已过去:停用且时间已过的任务、出发过的路线、标了完成或已结束的事,最近的在前', () => {
    const d = buildTimeline(
      [
        sched({ id: 'done', enabled: false, nextAtMs: NOW - 3600_000 }),
        // 开着的定时任务刚到点、调度器还没处理,仍算今天
        sched({ id: 'due', enabled: true, nextAtMs: NOW - 1000 }),
      ],
      [trip('old', iso(NOW - 2 * 3600_000))],
      [
        agendaItem({ id: 'fin', atMs: NOW + 3600_000, done: true }),
        agendaItem({
          id: 'over',
          atMs: NOW - 5 * 3600_000,
          endMs: NOW - 4 * 3600_000,
        }),
        agendaItem({
          id: 'ongoing',
          atMs: NOW - 3600_000,
          endMs: NOW + 3600_000,
        }),
      ],
      NOW,
    );
    expect(d.past.map(e => e.key)).toEqual([
      'a:fin',
      't:done',
      'r:old',
      'a:over',
    ]);
    expect(d.days[0]!.entries.map(e => e.key)).toEqual(['a:ongoing', 't:due']);
  });

  it('日期标签(定稿「今天 · 11月10日」)与左边的时间', () => {
    expect(dayLabel(local(2026, 11, 8, 23), NOW)).toBe('今天 · 11月8日');
    expect(dayLabel(local(2026, 11, 10, 9), NOW)).toBe('后天 · 11月10日');
    expect(dayLabel(local(2026, 11, 14, 9), NOW)).toBe('周六 · 11月14日');
    expect(dayLabel(local(2026, 11, 15, 9), NOW)).toBe('11月15日');
    expect(dayLabel(local(2027, 1, 2, 9), NOW)).toBe('2027年1月2日');
    expect(timeLabel(local(2026, 11, 8, 8, 5), false)).toBe('08:05');
    expect(timeLabel(local(2026, 11, 8, 8, 5), true)).toBe('11/8\n08:05');
  });

  it('路线出发时间只认带 Z 或时差的 ISO', () => {
    expect(tripTime({ departureAt: '2026-11-11T01:00:00+08:00' })).toBe(
      Date.parse('2026-11-10T17:00:00Z'),
    );
    expect(tripTime({ departureAt: '2026-11-11T01:00:00Z' })).not.toBeNull();
    expect(tripTime({ departureAt: '2026-11-11' })).toBeNull();
    expect(tripTime({ departureAt: '2026-11-11T01:00:00' })).toBeNull();
    expect(tripTime({ departureAt: ' ' })).toBeNull();
  });

  it('解析桥给的整份安排:缺字段的条目丢掉、缺的文字用默认', () => {
    const p = parsePlans(
      JSON.stringify({
        exact: false,
        schedules: [{ id: 's', nextAtMs: 5, title: '喝水' }, { id: 'x' }],
        agenda: [{ id: 'a', atMs: 1 }, { title: '没 id' }],
        labels: { runNow: 'Run now' },
      }),
    );
    expect(p.exact).toBe(false);
    expect(p.schedules.map(s => s.id)).toEqual(['s']);
    expect(p.schedules[0]!.goal).toBe('喝水');
    expect(p.agenda.map(a => a.id)).toEqual(['a']);
    expect(p.labels.runNow).toBe('Run now');
    expect(p.labels.openChat).toBe('看对话');
    expect(parsePreview('{"valid":true,"times":["a",1]}')).toEqual({
      valid: true,
      times: ['a'],
    });
  });

  it('事项卡:提醒用铃、记下的事按类型选图标、路线按角色写状态;草稿不进安排', () => {
    const at = NOW + 3600_000;
    const s = cardOf({
      kind: 'schedule',
      key: 't:a',
      atMs: at,
      plan: sched({ id: 'a', tag: '每天' }),
    });
    expect([s.category, s.icon, s.status]).toEqual([
      '提醒',
      'bell',
      { label: '每天', tone: 'success' },
    ]);
    expect(
      cardOf({
        kind: 'schedule',
        key: 't:b',
        atMs: at,
        plan: sched({ id: 'b' }),
      }).status,
    ).toEqual({ label: '待执行', tone: 'success' });
    const a = cardOf({
      kind: 'agenda',
      key: 'a:x',
      atMs: at,
      item: agendaItem({ id: 'x', atMs: at, kind: '订座', kindKey: 'booking' }),
    });
    expect([a.category, a.icon, a.status, a.desc]).toEqual([
      '订座',
      'clock',
      { label: '待执行', tone: 'success' },
      '已保存本机 · 待同步',
    ]);
    expect(
      cardOf({
        kind: 'agenda',
        key: 'a:y',
        atMs: at,
        item: agendaItem({
          id: 'y',
          atMs: at,
          place: '虹桥站',
          note: '12车05F',
        }),
      }).desc,
    ).toBe('虹桥站 · 12车05F · 已保存本机 · 待同步');
    const r = cardOf({
      kind: 'trip',
      key: 'r:1',
      atMs: at,
      trip: trip('1', iso(at)),
    });
    expect([r.category, r.icon, r.status]).toEqual([
      '路线',
      'route',
      { label: '我发起的', tone: 'success' },
    ]);
    expect(isPlannedTrip(trip('d', null, true))).toBe(false);
    expect(isPlannedTrip(trip('p', iso(at)))).toBe(true);
  });

  it('概览:往后的件数(不算已过去)、待你处理、下一件', () => {
    const d = buildTimeline(
      [
        sched({ id: 'soon', nextAtMs: local(2026, 11, 8, 15, 30) }),
        sched({ id: 'old', enabled: false, nextAtMs: NOW - 3600_000 }),
      ],
      [trip('r', iso(local(2026, 11, 9, 9)))],
      [],
      NOW,
    );
    const o = overviewOf(d);
    expect(o.total).toBe(2);
    expect(o.needsYou).toBe(0);
    expect(o.past).toBe(1);
    expect(nextLabel(o.next, NOW)).toBe('15:30');
    expect(nextLabel(d.days[1]!.entries[0]!, NOW)).toBe('11/9');
    expect(nextLabel(null, NOW)).toBe('—');
  });
});

// ---------- 页面 ----------

type State = {
  exact: boolean;
  schedules: ScheduleItem[];
  agenda: AgendaEntry[];
  groups?: { group: string; title: string; threadId: string }[];
};

/** 假宿主上的本机安排:桥方法改这里、返回整份(同 RnPlans)。 */
function installPlans(initial: State) {
  const s: State = JSON.parse(JSON.stringify(initial));
  const labels = { running: '', stopped: '' };
  const snap = () => {
    const on = s.schedules.filter(x => x.enabled).length;
    labels.running = `进行中 ${on}`;
    labels.stopped = `已停用 ${s.schedules.length - on}`;
    return JSON.stringify({ ...s, labels });
  };
  fakeState.planCall = (method, args) => {
    const id = args[0] as string;
    switch (method) {
      case 'setScheduleEnabled':
        s.schedules = s.schedules.map(x =>
          x.id === id ? { ...x, enabled: args[1] as boolean } : x,
        );
        break;
      case 'removeSchedule':
        s.schedules = s.schedules.filter(x => x.id !== id);
        break;
      case 'runScheduleNow':
        if (id === 'busy') {
          throw Object.assign(new Error('这条任务仍在执行'), {
            code: 'plans_failed',
          });
        }
        break;
      case 'previewScheduleTime':
        return JSON.stringify(
          (args[1] as string).startsWith('2030')
            ? { valid: true, times: ['2030-01-02 08:30', '2030-01-03 08:30'] }
            : { valid: false, times: [] },
        );
      case 'rescheduleSchedule':
        if (!(args[1] as string).startsWith('2030')) {
          throw Object.assign(new Error('请输入未来的有效时间'), {
            code: 'bad_time',
          });
        }
        s.schedules = s.schedules.map(x =>
          x.id === id ? { ...x, editTime: args[1] as string } : x,
        );
        break;
      case 'markAgendaDone':
        s.agenda = s.agenda.map(x => (x.id === id ? { ...x, done: true } : x));
        break;
      case 'removeAgenda':
        s.agenda = s.agenda.filter(x => x.id !== id);
        break;
      case 'removeScheduleGroup':
        s.schedules = s.schedules.filter(x => x.group !== id);
        s.groups = (s.groups ?? []).filter(g => g.group !== id);
        break;
    }
    return snap();
  };
  return s;
}

function noTrips(items: unknown[] = []) {
  fakeState.responses.set('GET /v1/routes/trips?limit=20', {
    status: 200,
    body: JSON.stringify({ items, nextCursor: null }),
  });
}

async function render(props: { view?: string; seq?: number } = {}) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(
      <XhThemeProvider>
        <PlanPage {...props} />
      </XhThemeProvider>,
    );
  });
  return tree;
}

const press = async (tree: ReactTestRenderer.ReactTestRenderer, id: string) =>
  act(async () => pressable(tree.root, id).props.onPress());

beforeEach(() => {
  resetFakeHost();
  jest.useFakeTimers({ now: NOW, doNotFake: ['nextTick', 'setImmediate'] });
});
afterEach(() => jest.useRealTimers());

describe('RN「安排」页', () => {
  it('单条和组成员面板可暂停恢复，已完成一次性不能恢复', async () => {
    installPlans({
      exact: true,
      schedules: [
        sched({ id: 'daily', tag: '每天' }),
        sched({ id: 'member', group: 'delivery:test', enabled: false }),
        sched({ id: 'finished', enabled: false, canToggle: false }),
      ],
      agenda: [],
    });
    noTrips();
    const tree = await render();
    await press(tree, 'plan-schedule-daily');
    await press(tree, 'plan-schedule-sheet-4');
    expect(fakeState.calls).toContainEqual([
      'setScheduleEnabled',
      'daily',
      false,
    ]);
    await press(tree, 'plan-schedule-daily');
    expect(allText(tree.root)).toContain('恢复');
    await press(tree, 'plan-schedule-sheet-4');
    expect(fakeState.calls).toContainEqual([
      'setScheduleEnabled',
      'daily',
      true,
    ]);
    await press(tree, 'plan-group-delivery:test');
    await press(tree, 'plan-group-sheet-1');
    await press(tree, 'plan-schedule-sheet-4');
    expect(fakeState.calls).toContainEqual([
      'setScheduleEnabled',
      'member',
      true,
    ]);
    await press(tree, 'plan-schedule-finished');
    expect(
      tree.root.findAll(n => n.props.testID === 'plan-schedule-sheet-4'),
    ).toHaveLength(0);
  });
  it('跨日未用券保留原日期；远项索引失败会估算滚动并重试', async () => {
    installPlans({
      exact: true,
      schedules: [],
      agenda: [
        agendaItem({
          id: 'old',
          atMs: local(2026, 11, 7, 18),
          status: 'READY_TO_USE',
          expiresAtMs: null,
        }),
      ],
    });
    noTrips();
    const tree = await render();
    expect(allText(tree.root)).toContain('11/7\n18:00');
    expect(allText(tree.root)).not.toContain('今天 · 11月8日');
    const list = byTestId(tree.root, 'plan-timeline');
    const instance = tree.root.findByType(require('react-native').FlatList)
      .instance as {
      scrollToOffset: (...args: unknown[]) => void;
      scrollToIndex: (...args: unknown[]) => void;
    };
    const offset = jest
      .spyOn(instance, 'scrollToOffset')
      .mockImplementation(() => {});
    const index = jest
      .spyOn(instance, 'scrollToIndex')
      .mockImplementation(() => {});
    await act(async () =>
      list.props.onScrollToIndexFailed({
        index: 30,
        averageItemLength: 80,
        highestMeasuredFrameIndex: 5,
      }),
    );
    expect(offset).toHaveBeenCalledWith({ offset: 2400, animated: true });
    await act(async () => jest.advanceTimersByTime(250));
    expect(index).toHaveBeenCalledWith({ index: 30, animated: true });
    offset.mockRestore();
    index.mockRestore();
  });

  it('宿主切换深色采用专用稿，切回浅色原视觉不变', async () => {
    installPlans({ exact: true, schedules: [], agenda: [] });
    noTrips();
    const tree = await render();
    const light = JSON.stringify(tree.toJSON());
    await act(async () => {
      tree.update(
        <XhThemeProvider scheme="dark">
          <PlanPage />
        </XhThemeProvider>,
      );
    });
    expect(flatStyle(byTestId(tree.root, 'plan-overview'))).toMatchObject({
      backgroundColor: 'rgba(64,64,64,0.24)',
      borderColor: '#555555',
      height: 70,
      borderRadius: 16,
    });
    expect(byTestId(tree.root, 'plan-dark-header')).toBeTruthy();
    await act(async () => {
      tree.update(
        <XhThemeProvider scheme="light">
          <PlanPage />
        </XhThemeProvider>,
      );
    });
    expect(JSON.stringify(tree.toJSON())).toBe(light);
    await act(async () => tree.unmount());
  });

  it('未授权时安排页不显示权限条，也不退出或自动打开设置', async () => {
    installPlans({ exact: false, schedules: [], agenda: [] });
    noTrips();
    const tree = await render();
    expect(byTestId(tree.root, 'rn-plan')).toBeTruthy();
    expect(allText(tree.root)).not.toContain('闹钟和提醒');
    await act(async () => fakeEvents.plansChange.emit(''));
    expect(fakeState.calls).not.toContainEqual(['openHuanger']);
    expect(fakeState.calls).not.toContainEqual(['openExactAlarmSettings']);
  });

  it('权限快照变化不影响安排页访问', async () => {
    const s = installPlans({ exact: true, schedules: [], agenda: [] });
    noTrips();
    const tree = await render();
    s.exact = false;
    await act(async () => fakeEvents.plansChange.emit(''));
    expect(byTestId(tree.root, 'rn-plan')).toBeTruthy();
    expect(fakeState.calls).not.toContainEqual(['openHuanger']);
    expect(fakeState.calls).not.toContainEqual(['openExactAlarmSettings']);
  });

  it('时间线:统一展示定时任务、记下的事、行程，不显示旧 Tab 和权限条', async () => {
    installPlans({
      exact: true,
      schedules: [
        sched({
          id: 's1',
          title: '看天气',
          tag: '每天',
          nextAtMs: NOW + 3600_000,
        }),
      ],
      agenda: [
        agendaItem({
          id: 'a1',
          title: 'G1234 上海→北京',
          atMs: NOW + 7200_000,
        }),
      ],
    });
    noTrips([
      {
        route: {
          id: 'r1',
          title: '周末徒步',
          status: 'PUBLISHED',
          departureAt: new Date(local(2026, 11, 9, 9)).toISOString(),
        },
        myRole: 'OWNER',
      },
    ]);
    const tree = await render();
    const text = allText(tree.root);
    expect(text).toContain('今天 · 11月8日');
    expect(text).toContain('明天 · 11月9日');
    // 概览卡(0.6.17):三个筛选,默认谁都不高亮
    expect(text).toContain('3|个后续安排|0|个待处理|0|个以往安排');
    expect(
      byTestId(tree.root, 'plan-overview-coming').props.accessibilityState,
    ).toEqual({ selected: false });
    expect(text).toContain('看天气');
    expect(text).toContain('每天');
    expect(text).toContain('G1234 上海→北京');
    expect(text).toContain('车票');
    expect(text).toContain('周末徒步');
    expect(text).toContain('我发起的');
    expect(text).toContain('11:00');
    expect(text).not.toContain('闹钟和提醒');
    expect(
      tree.root.findAll(n => n.props.testID === 'plan-views'),
    ).toHaveLength(0);
    expect(fakeState.calls).not.toContainEqual(['openExactAlarmSettings']);
    await press(tree, 'plan-trip-r1');
    expect(fakeState.calls).toContainEqual(['openPage', 'route|r1']);
  });

  it('草稿不进安排:行程里只有已发布、已加入、报过名的', async () => {
    installPlans({ exact: true, schedules: [], agenda: [] });
    noTrips([
      {
        route: { id: 'd1', title: '还没发的线', status: 'DRAFT' },
        myRole: 'OWNER',
        draft: true,
      },
      {
        route: {
          id: 'p1',
          title: '已发的线',
          status: 'PUBLISHED',
          departureAt: new Date(local(2026, 11, 9, 9)).toISOString(),
        },
        myRole: 'MEMBER',
      },
    ]);
    const tree = await render();
    const text = allText(tree.root);
    expect(text).not.toContain('还没发的线');
    expect(text).not.toContain('发布到闲晃找搭子');
    expect(text).toContain('已发的线');
    expect(text).toContain('已加入');
    expect(text).not.toContain('待定');
  });

  it('顶上三个筛选:点了按条件筛、生效的高亮,再点取消回到默认', async () => {
    installPlans({
      exact: true,
      schedules: [
        sched({ id: 'soon', title: '看天气' }),
        sched({
          id: 'old',
          title: '昨天的提醒',
          enabled: false,
          nextAtMs: local(2026, 11, 7, 8),
        }),
      ],
      agenda: [
        agendaItem({
          id: 'pay',
          title: '待付的票',
          atMs: local(2026, 11, 9, 12),
          status: 'AWAITING_PAYMENT',
        }),
      ],
    });
    noTrips();
    const tree = await render();
    const selected = (k: string) =>
      byTestId(tree.root, `plan-overview-${k}`).props.accessibilityState
        .selected;
    expect(allText(tree.root)).toContain(
      '2|个后续安排|1|个待处理|1|个以往安排',
    );
    // 默认:往后的都在,以往的不显示
    expect(allText(tree.root)).toContain('看天气');
    expect(allText(tree.root)).toContain('待付的票');
    expect(allText(tree.root)).not.toContain('昨天的提醒');

    await press(tree, 'plan-overview-todo');
    expect(selected('todo')).toBe(true);
    expect(selected('coming')).toBe(false);
    expect(allText(tree.root)).toContain('待付的票');
    expect(allText(tree.root)).not.toContain('看天气');

    await press(tree, 'plan-overview-past');
    expect(selected('past')).toBe(true);
    expect(selected('todo')).toBe(false);
    expect(allText(tree.root)).toContain('昨天的提醒');
    expect(allText(tree.root)).not.toContain('看天气');

    // 再点一次取消,回到默认视图
    await press(tree, 'plan-overview-past');
    expect(selected('past')).toBe(false);
    expect(allText(tree.root)).toContain('看天气');
    expect(allText(tree.root)).not.toContain('昨天的提醒');

    await press(tree, 'plan-overview-coming');
    expect(selected('coming')).toBe(true);
    expect(allText(tree.root)).toContain('看天气');
    expect(allText(tree.root)).toContain('待付的票');
  });

  it('筛完是空的:说一句「这一类暂时没有安排」', async () => {
    installPlans({ exact: true, schedules: [sched({ id: 'a' })], agenda: [] });
    noTrips();
    const tree = await render();
    await press(tree, 'plan-overview-todo');
    expect(allText(tree.root)).toContain('这一类暂时没有安排');
    expect(allText(tree.root)).not.toContain('还没有安排。');
  });

  it('什么都没有时是空态那句话', async () => {
    installPlans({ exact: true, schedules: [], agenda: [] });
    noTrips();
    const tree = await render();
    expect(allText(tree.root)).toContain(
      '0|个后续安排|0|个待处理|0|个以往安排',
    );
    expect(fakeState.calls.some(c => c[0] === 'openConversation')).toBe(false);
    expect(allText(tree.root)).toContain(
      '还没有安排。跟晃儿说「明早 8 点提醒我…」或让它规划一条路线，就会出现在这里',
    );
    expect(allText(tree.root)).not.toContain('闹钟和提醒');
  });

  it('只有历史时显示空态，已过去标题和内容完全不渲染且不删除记录', async () => {
    const stored = installPlans({
      exact: true,
      schedules: [
        sched({
          id: 'old',
          title: '昨天的提醒',
          enabled: false,
          nextAtMs: local(2026, 11, 7, 8),
        }),
      ],
      agenda: [],
    });
    noTrips();
    const tree = await render();
    expect(allText(tree.root)).not.toContain('已过去');
    expect(allText(tree.root)).not.toContain('昨天的提醒');
    expect(tree.root.findAll(n => n.props.testID === 'plan-past')).toHaveLength(
      0,
    );
    expect(allText(tree.root)).toContain('还没有安排');
    expect(stored.schedules).toHaveLength(1);
    expect(fakeState.calls.some(c => String(c[0]).startsWith('remove'))).toBe(
      false,
    );
  });

  it('操作面板(看对话、立即执行、删除)都经原生桥;失败的话写在顶上', async () => {
    installPlans({
      exact: true,
      schedules: [sched({ id: 'busy', title: '查降价', threadId: 'c9' })],
      agenda: [],
    });
    noTrips();
    const tree = await render();
    await press(tree, 'plan-schedule-busy');
    expect(allText(tree.root)).toContain('立即执行');
    await press(tree, 'plan-schedule-sheet-1');
    expect(fakeState.calls).toContainEqual(['runScheduleNow', 'busy']);
    expect(byTestId(tree.root, 'plan-error').props.children).toBe(
      '这条任务仍在执行',
    );

    await press(tree, 'plan-schedule-busy');
    await press(tree, 'plan-schedule-sheet-0');
    // 看对话(0.7.2.1):建它的那一轮(这条旧计划没记),再按原文找建它时那条回复,最后这条计划最近一次
    expect(fakeState.calls).toContainEqual([
      'openConversationAt',
      'c9',
      'text:查降价|trigger:busy',
    ]);

    await press(tree, 'plan-schedule-busy');
    await press(tree, 'plan-schedule-sheet-3');
    expect(allText(tree.root)).toContain('删除这条安排？');
    await press(tree, 'plan-delete-confirm');
    expect(fakeState.calls).toContainEqual(['removeSchedule', 'busy']);
    expect(allText(tree.root)).not.toContain('查降价');
    // 成功一次就清掉上次的错误
    expect(
      tree.root.findAll(n => n.props.testID === 'plan-error'),
    ).toHaveLength(0);
  });

  it('改时间:预览接下来几次;不是以后的时间时对话框留着并提示,改对了才保存', async () => {
    installPlans({
      exact: true,
      schedules: [
        sched({ id: 's1', title: '喝水', editTime: '2026-11-08 11:00' }),
      ],
      agenda: [],
    });
    noTrips();
    const tree = await render();
    await press(tree, 'plan-schedule-s1');
    await press(tree, 'plan-schedule-sheet-2');
    expect(allText(tree.root)).toContain('修改下次时间');
    expect(fakeState.calls).toContainEqual([
      'previewScheduleTime',
      's1',
      '2026-11-08 11:00',
    ]);
    await act(async () =>
      byTestId(tree.root, 'plan-edit-input').props.onChangeText(
        '2030-01-02 08:30',
      ),
    );
    expect(allText(tree.root)).toContain('1  2030-01-02 08:30');

    await act(async () =>
      byTestId(tree.root, 'plan-edit-input').props.onChangeText('明天早上'),
    );
    await press(tree, 'plan-edit-confirm');
    expect(allText(tree.root)).toContain('请输入未来的有效时间');
    expect(allText(tree.root)).toContain('修改下次时间');

    await act(async () =>
      byTestId(tree.root, 'plan-edit-input').props.onChangeText(
        '2030-01-02 08:30',
      ),
    );
    await press(tree, 'plan-edit-confirm');
    expect(fakeState.calls).toContainEqual([
      'rescheduleSchedule',
      's1',
      '2030-01-02 08:30',
    ]);
    expect(allText(tree.root)).not.toContain('修改下次时间');
  });

  it('记下的事标记完成后隐藏但保留；未完成事项仍能确认删除', async () => {
    const stored = installPlans({
      exact: true,
      schedules: [],
      agenda: [agendaItem({ id: 'a1', title: '牙医', atMs: NOW + 3600_000 })],
    });
    noTrips();
    const tree = await render();
    await press(tree, 'plan-agenda');
    expect(allText(tree.root)).toContain('标记完成');
    await press(tree, 'plan-agenda-sheet-1');
    expect(fakeState.calls).toContainEqual(['markAgendaDone', 'a1']);
    expect(allText(tree.root)).not.toContain('已过去');
    expect(allText(tree.root)).not.toContain('牙医');
    expect(stored.agenda[0]?.done).toBe(true);
    stored.agenda[0]!.done = false;
    await act(async () => fakeEvents.plansChange.emit(''));
    await press(tree, 'plan-agenda');
    await press(tree, 'plan-agenda-sheet-2');
    expect(allText(tree.root)).toContain('删除这项安排?');
    await press(tree, 'plan-agenda-delete-confirm');
    expect(fakeState.calls).toContainEqual(['removeAgenda', 'a1']);
    expect(allText(tree.root)).not.toContain('牙医');
  });

  it('「重复的」:进行中 / 已停用两段、没有小标签、空态与说明;切换报给宿主', async () => {
    installPlans({
      exact: true,
      schedules: [
        sched({ id: 'on', title: '每天看天气', tag: '每天' }),
        sched({
          id: 'off',
          title: '停了的',
          enabled: false,
          canToggle: false,
          last: '上次 2026-11-07 08:00 · 已送达',
          delivered: true,
        }),
      ],
      agenda: [],
    });
    noTrips();
    const tree = await render({ view: 'Repeating', seq: 0 });
    expect(fakeState.calls).toContainEqual(['setPlanView', 'Timeline']);
    const text = allText(tree.root);
    expect(text).toContain('每天看天气');
    expect(text).toContain('停了的');
    expect(
      tree.root.findAll(n => n.props.testID === 'plan-views'),
    ).toHaveLength(0);
    expect(
      tree.root.findAll(n => n.props.testID === 'plan-schedules'),
    ).toHaveLength(0);
  });

  it('宿主从外面切到「重复的」(旧定时任务页的通知)时跟过去', async () => {
    installPlans({ exact: true, schedules: [], agenda: [] });
    noTrips();
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <PlanPage view="Timeline" seq={0} />
        </XhThemeProvider>,
      );
    });
    expect(
      tree.root.findAll(n => n.props.testID === 'plan-timeline').length,
    ).toBeGreaterThan(0);
    await act(async () =>
      tree.update(
        <XhThemeProvider>
          <PlanPage view="Repeating" seq={1} />
        </XhThemeProvider>,
      ),
    );
    expect(
      tree.root.findAll(n => n.props.testID === 'plan-schedules'),
    ).toHaveLength(0);
    expect(byTestId(tree.root, 'plan-timeline')).toBeTruthy();
    expect(fakeState.calls).toContainEqual(['setPlanView', 'Timeline']);
  });

  it('对话里晃儿记下一件事(onPlansChange)就重读;卡片浅色白底(定稿),深色跟着换底', async () => {
    const s = installPlans({ exact: true, schedules: [], agenda: [] });
    noTrips();
    const tree = await render();
    s.agenda.push(
      agendaItem({ id: 'n1', title: '新记的', atMs: NOW + 60_000 }),
    );
    await act(async () => fakeEvents.plansChange.emit(''));
    expect(allText(tree.root)).toContain('新记的');
    const card = () => byTestId(tree.root, 'plan-agenda');
    expect(flatStyle(card()).backgroundColor).toBe('#FFFFFF');
    await act(async () => fakeEvents.scheme.emit('dark'));
    expect(flatStyle(card()).backgroundColor).toBe('#404040');
    expect(flatStyle(byTestId(tree.root, 'plan-agenda-title')).color).toBe(
      '#E5E5E5',
    );
  });

  it('外卖跟进:同组的查单、问反馈合成一张卡,点卡可整组删除;没组的照旧', async () => {
    const g = 'delivery:com.sankuai.meituan:8899';
    installPlans({
      exact: true,
      schedules: [
        sched({
          id: `${g}#feedback`,
          group: g,
          nextAtMs: NOW + 65 * 60_000,
          memberLabel: '问反馈',
          memberLine: '问反馈 · 2026-11-08 11:05',
        }),
        sched({
          id: `${g}#check`,
          group: g,
          nextAtMs: NOW + 30 * 60_000,
          memberLabel: '查单',
          memberLine: '查单 · 2026-11-08 10:30',
        }),
        sched({ id: 'w', title: '喝水' }),
      ],
      groups: [{ group: g, title: '外卖跟进 · 老王面馆', threadId: 'c1' }],
      agenda: [],
    });
    noTrips();
    const tree = await render();
    const text = allText(tree.root);
    expect(text).toContain('外卖跟进 · 老王面馆');
    // 新版时间线一张卡一行说明:列出组里各条;各条的时间在点开的面板里
    expect(text).toContain('查单 · 问反馈');
    expect(text).toContain('喝水');
    // 组卡按查单的时间排(10:30)
    expect(text).toContain('10:30');
    expect(
      tree.root.findAll(n => n.props.testID === `plan-schedule-${g}#check`)
        .length,
    ).toBe(0);
    await press(tree, `plan-group-${g}`);
    expect(allText(tree.root)).toContain('删除整组');
    expect(allText(tree.root)).toContain('查单');
    expect(allText(tree.root)).toContain('问反馈');
    // 面板:看对话、查单、问反馈、删除整组
    await press(tree, 'plan-group-sheet-3');
    expect(allText(tree.root)).toContain('删除这组跟进？');
    await press(tree, 'plan-group-delete-confirm');
    expect(fakeState.calls).toContainEqual(['removeScheduleGroup', g]);
    expect(allText(tree.root)).not.toContain('外卖跟进 · 老王面馆');
    expect(allText(tree.root)).toContain('喝水');
  });
});
