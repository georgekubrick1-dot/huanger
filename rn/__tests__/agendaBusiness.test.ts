import { parsePlans } from '../src/pages/plan/types';
import { buildTimeline, nextRegroupAt } from '../src/pages/plan/timeline';
import { cardOf, overviewOf } from '../src/pages/plan/cards';

test.each(['READY_TO_USE'])('跨日%s无有效期保留原预约日期', status => {
  const yesterday = new Date(2026, 10, 10, 18).getTime();
  const today = new Date(2026, 10, 11, 9).getTime();
  const data = buildTimeline(
    [],
    [],
    [parse(status, { atMs: yesterday })],
    today,
  );
  expect(data.past).toHaveLength(0);
  expect(data.days[0]?.date).toBe('2026-11-10');
  expect(data.days[0]?.label).toBe('11月10日');
  expect(data.days[0]?.entries[0]?.atMs).toBe(yesterday);
});

describe('已过期的安排归入以往(0.6.18.3)', () => {
  // 2026-11-16 10:16 本地时间
  const NOW = new Date(2026, 10, 16, 10, 16).getTime();
  const ticket = (id: string, atMs: number, endMs: number | null = null) =>
    parse('PAID', { id, atMs, endMs, businessKind: 'TASK', title: id });

  test('两天前已付款的火车票进以往,未来的在后续', () => {
    const g584 = ticket(
      'G584',
      new Date(2026, 10, 14, 9, 3).getTime(),
      new Date(2026, 10, 14, 13, 29).getTime(),
    );
    const later = ticket('G100', new Date(2026, 10, 18, 8).getTime());
    const data = buildTimeline([], [], [g584, later], NOW);
    expect(data.past.map(e => e.key)).toEqual(['a:G584']);
    expect(data.days.flatMap(d => d.entries).map(e => e.key)).toEqual([
      'a:G100',
    ]);
    expect(overviewOf(data)).toMatchObject({ total: 1, past: 1 });
  });

  test('今天已发车:没有到达时间按发车算以往;有到达时间且未到站仍在后续', () => {
    const dep = new Date(2026, 10, 16, 9, 7).getTime();
    const gone = ticket('C3054', dep);
    const riding = ticket('C3055', dep, new Date(2026, 10, 16, 11).getTime());
    const data = buildTimeline([], [], [gone, riding], NOW);
    expect(data.past.map(e => e.key)).toEqual(['a:C3054']);
    expect(data.days[0]?.entries.map(e => e.key)).toEqual(['a:C3055']);
  });

  test('待付款、已取号不按时间收走', () => {
    const at = new Date(2026, 10, 14, 9).getTime();
    const data = buildTimeline(
      [],
      [],
      [parse('AWAITING_PAYMENT', { atMs: at }), parse('QUEUED', { atMs: at })],
      NOW,
    );
    expect(data.past).toHaveLength(0);
  });

  test('nextRegroupAt:最近的开始/结束时间,最晚到下一个零点', () => {
    const riding = ticket(
      'C3055',
      new Date(2026, 10, 16, 9, 7).getTime(),
      new Date(2026, 10, 16, 11).getTime(),
    );
    const data = buildTimeline([], [], [riding], NOW);
    expect(nextRegroupAt(data, NOW)).toBe(new Date(2026, 10, 16, 11).getTime());
    const empty = buildTimeline([], [], [], NOW);
    expect(nextRegroupAt(empty, NOW)).toBe(new Date(2026, 10, 17).getTime());
  });
});

const now = Date.now();
const parse = (status: string, extra = {}) =>
  parsePlans(
    JSON.stringify({
      agenda: [
        {
          id: status,
          threadId: 'c',
          title: status,
          atMs: null,
          status,
          businessKind: 'ORDER',
          ...extra,
        },
      ],
    }),
  ).agenda[0]!;

test('待定券保留、有效期独立、付款后仍未履约；只有待付款计入待你处理', () => {
  const entries = [
    'AWAITING_PAYMENT',
    'PAID',
    'READY_TO_USE',
    'DONE',
    'CANCELLED',
  ].map(s => parse(s, { expiresAtMs: now - 1000 }));
  const data = buildTimeline([], [], entries, now);
  expect(data.pending).toHaveLength(3);
  expect(data.past).toHaveLength(2);
  expect(overviewOf(data)).toMatchObject({ total: 3, needsYou: 1 });
  const c = cardOf(data.pending.find(e => e.key === 'a:READY_TO_USE')!);
  expect(c.status?.label).toBe('待使用');
  expect(c.desc).toContain('有效期至');
  expect(c.desc).toContain('时间待定');
});

test('业务字段分币精确显示；冲突与本地保存不冒称云同步成功', () => {
  const item = parse('QUEUED', {
    syncState: 'CONFLICT',
    merchant: '店铺',
    spec: '双人餐',
    quantity: 2,
    amountCents: 1601,
    amountEstimated: true,
    queueNo: 'A12',
    etaAtMs: now,
  });
  const entry = buildTimeline([], [], [item], now).pending[0]!;
  const c = cardOf(entry);
  expect(c.desc).toContain('预估¥16.01');
  expect(c.desc).toContain('取号 A12');
  expect(c.desc).toContain('同步冲突');
  expect(c.needsYou).toBe(false);
  expect(
    cardOf({
      ...entry,
      kind: 'agenda',
      item: { ...item, syncState: 'PENDING' },
    }).desc,
  ).toContain('已保存本机 · 待同步');
});
