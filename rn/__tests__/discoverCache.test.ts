import { DiscoverModel } from '../src/pages/discover/model';
import type { DiscoverSource } from '../src/pages/discover/model';
import { Pager } from '../src/api/paging';

const tick = () => new Promise<void>(resolve => setTimeout(resolve, 0));
function setup() {
  const load = jest.fn(async () => ({ items: [], nextCursor: null }));
  const src: DiscoverSource = {
    shops: load,
    spots: async () => ({ items: [], nextCursor: null }),
    routes: async () => ({ items: [], nextCursor: null }),
    users: async () => ({ items: [], nextCursor: null }),
    cities: async () => [],
    location: async () => null,
    say: jest.fn(),
  };
  return { model: new DiscoverModel(src), load };
}

test('query cache reuses matching pager, preserves offset owner and bounds entries', async () => {
  const { model } = setup();
  const original = model.getSnapshot().shops;
  model.search('a');
  const a = model.getSnapshot().shops;
  model.search('');
  expect(model.getSnapshot().shops).toBe(original);
  model.search('a');
  expect(model.getSnapshot().shops).toBe(a);
  for (let i = 0; i < 15; i++) model.search(String(i));
  model.search('a');
  expect(model.getSnapshot().shops).not.toBe(a);
});

test('refresh keeps rows until success, stale append cannot overwrite refreshed first page', async () => {
  const pending: Array<
    (p: { items: { id: string }[]; nextCursor: string | null }) => void
  > = [];
  const pager = new Pager<{ id: string }>(
    () => new Promise(resolve => pending.push(resolve)),
  );
  pager.loadMore();
  pending.shift()!({ items: [{ id: 'old' }], nextCursor: '2' });
  await tick();
  pager.loadMore();
  const append = pending.shift()!;
  pager.refresh();
  expect(pager.state.items).toEqual([{ id: 'old' }]);
  pending.shift()!({ items: [{ id: 'new' }], nextCursor: null });
  await tick();
  append({ items: [{ id: 'late' }], nextCursor: null });
  await tick();
  expect(pager.state.items).toEqual([{ id: 'new' }]);
  expect(pager.state.refreshing).toBe(false);
});

test('failed refresh keeps rows and retry replaces them', async () => {
  let attempt = 0;
  const pager = new Pager<{ id: string }>(async () => {
    attempt++;
    if (attempt === 2) throw new Error('offline');
    return { items: [{ id: attempt === 1 ? 'old' : 'new' }], nextCursor: null };
  });
  pager.loadMore();
  await tick();
  pager.refresh();
  await tick();
  expect(pager.state.items).toEqual([{ id: 'old' }]);
  expect(pager.state.error).not.toBeNull();
  pager.retry();
  await tick();
  expect(pager.state.items).toEqual([{ id: 'new' }]);
});
