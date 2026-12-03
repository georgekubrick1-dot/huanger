import { appendUnique, Pager } from '../src/api/paging';
import type { Page } from '../src/api/paging';

const tick = () => new Promise<void>(resolve => setTimeout(resolve, 0));

describe('appendUnique', () => {
  it('翻页时去掉已有 id，没有 id 的照常接上', () => {
    type Loose = { id?: string; name?: string };
    const have: Loose[] = [{ id: 'a' }, { id: 'b' }];
    const next: Loose[] = [
      { id: 'b' },
      { id: 'c' },
      { id: 'c' },
      { name: 'x' },
    ];
    expect(appendUnique(have, next)).toEqual([
      { id: 'a' },
      { id: 'b' },
      { id: 'c' },
      { name: 'x' },
    ]);
  });
});

type Row = { id: string };

/** 每次 load 挂起,由用例放行。 */
function deferredPager() {
  const pending: Array<{
    cursor: string | null;
    resolve: (p: Page<Row>) => void;
    reject: (e: unknown) => void;
  }> = [];
  const pager = new Pager<Row>(
    (cursor: string | null) =>
      new Promise<Page<Row>>((resolve, reject) =>
        pending.push({ cursor, resolve, reject }),
      ),
  );
  return { pager, pending };
}

describe('Pager:先显示上次的、后台取新的', () => {
  it('prime 摆上缓存,第一页回来整页换掉;摆着缓存时不往下翻', async () => {
    const { pager, pending } = deferredPager();
    pager.prime([{ id: 'old' }]);
    expect(pager.state.items).toEqual([{ id: 'old' }]);
    pager.revalidate();
    expect(pending).toHaveLength(1);
    expect(pending[0]!.cursor).toBeNull();
    pager.loadMore();
    expect(pending).toHaveLength(1);
    pending[0]!.resolve({ items: [{ id: 'new' }], nextCursor: 'c2' });
    await tick();
    expect(pager.state.items).toEqual([{ id: 'new' }]);
    pager.loadMore();
    expect(pending[1]!.cursor).toBe('c2');
  });

  it('取首页时缓存才到:摆上,首页回来仍整页换掉', async () => {
    const { pager, pending } = deferredPager();
    pager.revalidate();
    pager.prime([{ id: 'old' }]);
    expect(pager.state.items).toEqual([{ id: 'old' }]);
    pending[0]!.resolve({ items: [{ id: 'new' }], nextCursor: null });
    await tick();
    expect(pager.state.items).toEqual([{ id: 'new' }]);
  });

  it('后端已经回来(哪怕是空的)之后再到的缓存不摆', async () => {
    const { pager, pending } = deferredPager();
    pager.revalidate();
    pending[0]!.resolve({ items: [], nextCursor: null });
    await tick();
    pager.prime([{ id: 'old' }]);
    expect(pager.state.items).toEqual([]);
  });

  it('重取失败时留着旧的,只记错误', async () => {
    const { pager, pending } = deferredPager();
    pager.prime([{ id: 'old' }]);
    pager.revalidate();
    pending[0]!.reject(new Error('boom'));
    await tick();
    expect(pager.state.items).toEqual([{ id: 'old' }]);
    expect(pager.state.error).not.toBeNull();
    expect(pager.state.loading).toBe(false);
  });

  it('后台重取中不重复发,也不进下拉刷新态', async () => {
    const { pager, pending } = deferredPager();
    pager.loadMore();
    pending[0]!.resolve({ items: [{ id: 'a' }], nextCursor: null });
    await tick();
    pager.revalidate();
    pager.revalidate();
    expect(pending).toHaveLength(2);
    expect(pager.state.refreshing).toBe(false);
    expect(pager.state.items).toEqual([{ id: 'a' }]);
  });
});
