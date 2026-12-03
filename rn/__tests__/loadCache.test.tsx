import React from 'react';
import { Text } from 'react-native';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { useLoadable, usePager } from '../src/api';
import type { Loadable } from '../src/api';
import {
  clearLoadCache,
  peekCached,
  readCached,
  writeCached,
} from '../src/api/loadCache';
import { MembershipPage } from '../src/pages/membership/MembershipPage';
import { MePage } from '../src/pages/me/MePage';
import { XhThemeProvider } from '../src/theme';
import { fakeEvents, fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText } from './helpers';

beforeEach(resetFakeHost);

const flush = () => act(async () => {});

function deferred<T>() {
  let resolve!: (v: T) => void;
  let reject!: (e: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

/** 记下每一帧看到的 Loadable。 */
function Probe({
  load,
  cacheKey,
  persist,
  seen,
}: {
  load: () => Promise<string>;
  cacheKey: string;
  persist?: boolean;
  seen: Loadable<string>[];
}) {
  const { value } = useLoadable(load, [cacheKey], { key: cacheKey, persist });
  seen.push(value);
  return <Text>{value.kind === 'ready' ? value.value : value.kind}</Text>;
}

async function mount(el: React.ReactElement) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(<XhThemeProvider>{el}</XhThemeProvider>);
  });
  return tree;
}

describe('loadCache:按账号的上次取到的样子', () => {
  it('内存按账号分;换号整份清掉', () => {
    writeCached('k', 1, false);
    expect(peekCached('k')).toBe(1);
    fakeState.session = { ...fakeState.session, accountId: 'a2' };
    expect(peekCached('k')).toBeUndefined();
    fakeState.session = { ...fakeState.session, accountId: 'a1' };
    // 切回来也没有:换号时内存已整份丢掉
    expect(peekCached('k')).toBeUndefined();
  });

  it('没登录不读不写', async () => {
    fakeState.session = { signedIn: false, accountId: null, phoneMasked: null };
    writeCached('k', 1, true);
    expect(peekCached('k')).toBeUndefined();
    expect(fakeState.cache.size).toBe(0);
    expect(await readCached('k', true)).toBeUndefined();
  });

  it('请求发出后换了号,回来的结果不记', () => {
    writeCached('k', 1, true, 'a0');
    expect(peekCached('k')).toBeUndefined();
    expect(fakeState.cache.size).toBe(0);
  });

  it('persist 的写进宿主本机缓存(按账号),App 重开(内存清空)后读得回来', async () => {
    writeCached('membership', { n: 1 }, true);
    expect(fakeState.cache.get('a1/membership')).toBe('{"n":1}');
    clearLoadCache();
    expect(peekCached('membership')).toBeUndefined();
    expect(await readCached('membership', true)).toEqual({ n: 1 });
    // 读回来也进了内存
    expect(peekCached('membership')).toEqual({ n: 1 });
    // 别的账号读不到
    clearLoadCache();
    fakeState.session = { ...fakeState.session, accountId: 'a2' };
    expect(await readCached('membership', true)).toBeUndefined();
  });

  it('不合规的 key 不写本机文件(只进内存)', () => {
    writeCached('route:1', 1, true);
    expect(peekCached('route:1')).toBe(1);
    expect(fakeState.cache.size).toBe(0);
  });
});

describe('useLoadable 带缓存:先摆缓存、后台静默刷新', () => {
  it('第一次是加载中;第二次进来首帧就是上次的,不经过加载中,新数据回来换掉', async () => {
    const seen1: Loadable<string>[] = [];
    const t1 = await mount(
      <Probe load={async () => 'v1'} cacheKey="p" seen={seen1} />,
    );
    expect(seen1[0]!.kind).toBe('loading');
    expect(allText(t1.root)).toBe('v1');
    await act(async () => t1.unmount());

    const d = deferred<string>();
    const seen2: Loadable<string>[] = [];
    const t2 = await mount(
      <Probe load={() => d.promise} cacheKey="p" seen={seen2} />,
    );
    expect(seen2.every(v => v.kind === 'ready')).toBe(true);
    expect(allText(t2.root)).toBe('v1');
    await act(async () => d.resolve('v2'));
    expect(allText(t2.root)).toBe('v2');
    expect(seen2.some(v => v.kind !== 'ready')).toBe(false);
    await act(async () => t2.unmount());
  });

  it('后台重取失败:留着摆着的,不出错页', async () => {
    writeCached('p', 'old', false);
    const seen: Loadable<string>[] = [];
    const t = await mount(
      <Probe
        load={() => Promise.reject(new Error('boom'))}
        cacheKey="p"
        seen={seen}
      />,
    );
    await flush();
    expect(allText(t.root)).toBe('old');
    expect(seen.some(v => v.kind === 'failed')).toBe(false);
    await act(async () => t.unmount());
  });

  it('没有内存时读本机缓存(persist):先摆本机的,再换成新的', async () => {
    fakeState.cache.set('a1/p', JSON.stringify('disk'));
    const d = deferred<string>();
    const seen: Loadable<string>[] = [];
    const t = await mount(
      <Probe load={() => d.promise} cacheKey="p" persist seen={seen} />,
    );
    expect(allText(t.root)).toBe('disk');
    await act(async () => d.resolve('net'));
    expect(allText(t.root)).toBe('net');
    expect(fakeState.cache.get('a1/p')).toBe('"net"');
    await act(async () => t.unmount());
  });

  it('换了账号:不摆上个账号的', async () => {
    writeCached('p', 'mine', true);
    fakeState.session = { ...fakeState.session, accountId: 'a2' };
    const d = deferred<string>();
    const seen: Loadable<string>[] = [];
    const t = await mount(
      <Probe load={() => d.promise} cacheKey="p" persist seen={seen} />,
    );
    expect(allText(t.root)).toBe('loading');
    await act(async () => d.resolve('theirs'));
    expect(allText(t.root)).toBe('theirs');
    await act(async () => t.unmount());
  });

  it('键变了(换一条详情):当场换成新键,不把上一条摆在新页上', async () => {
    writeCached('a', 'A', false);
    const seen: Loadable<string>[] = [];
    const never = () => new Promise<string>(() => {});
    const t = await mount(<Probe load={never} cacheKey="a" seen={seen} />);
    expect(allText(t.root)).toBe('A');
    await act(async () =>
      t.update(
        <XhThemeProvider>
          <Probe load={never} cacheKey="b" seen={seen} />
        </XhThemeProvider>,
      ),
    );
    expect(allText(t.root)).toBe('loading');
    await act(async () => t.unmount());
  });
});

describe('usePager 带缓存', () => {
  function List({ load }: { load: () => Promise<string[]> }) {
    const { state } = usePager<string>(
      () => load().then(items => ({ items, nextCursor: null })),
      [],
      undefined,
      { key: 'list' },
    );
    return <Text>{state.items.join(',') || (state.loading ? '…' : '-')}</Text>;
  }

  it('第二次进来先摆上次的第一页,后台取回来整页换掉', async () => {
    const t1 = await mount(<List load={async () => ['a', 'b']} />);
    expect(allText(t1.root)).toBe('a,b');
    await act(async () => t1.unmount());
    const d = deferred<string[]>();
    const t2 = await mount(<List load={() => d.promise} />);
    expect(allText(t2.root)).toBe('a,b');
    await act(async () => d.resolve(['c']));
    expect(allText(t2.root)).toBe('c');
    await act(async () => t2.unmount());
  });
});

const ok = (body: unknown) => ({ status: 200, body: JSON.stringify(body) });
const ME_BODY = {
  accountId: 'a1',
  displayName: '晃友小王',
  signature: '周末出门晃',
  tags: ['咖啡'],
  level: 2,
  counts: { following: 1, followers: 2, friends: 0 },
};
const MEMBER_BODY = {
  total: { points: 120, level: 3, display: 'LV3', nextGap: 30 },
  tracks: [
    {
      code: 'DINING_RADAR',
      name: '干饭雷达',
      points: 4,
      level: 2,
      active: true,
    },
  ],
  certifications: [],
  featuredBadges: [],
  featuredMode: 'AUTO',
};

describe('页面:第二次进来不闪占位', () => {
  it('「我的」:第一次是按真内容占位(不是一句「加载中」),第二次首帧就是资料', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    fakeState.responses.set('GET /v1/membership/me', ok(MEMBER_BODY));
    let t!: ReactTestRenderer.ReactTestRenderer;
    // 第一帧(请求还没回来)
    act(() => {
      t = ReactTestRenderer.create(
        <XhThemeProvider>
          <MePage />
        </XhThemeProvider>,
      );
    });
    expect(
      t.root.findAll(n => n.props.testID === 'me-state').length,
    ).toBeGreaterThan(0);
    expect(allText(t.root)).not.toContain('资料加载中');
    await flush();
    expect(allText(t.root)).toContain('晃友小王');
    await act(async () => t.unmount());

    // 第二次:同步首帧就有资料,没有占位
    let t2!: ReactTestRenderer.ReactTestRenderer;
    act(() => {
      t2 = ReactTestRenderer.create(
        <XhThemeProvider>
          <MePage />
        </XhThemeProvider>,
      );
    });
    expect(allText(t2.root)).toContain('晃友小王');
    expect(allText(t2.root)).toContain('周末出门晃');
    expect(t2.root.findAll(n => n.props.testID === 'me-state').length).toBe(0);
    await act(async () => t2.unmount());
  });

  it('会员中心:第二次首帧就是会员卡;退出登录换号后不摆上个账号的', async () => {
    fakeState.responses.set('GET /v1/membership/me', ok(MEMBER_BODY));
    const t1 = await mount(<MembershipPage />);
    expect(allText(t1.root)).toContain('L3');
    await act(async () => t1.unmount());

    let t2!: ReactTestRenderer.ReactTestRenderer;
    act(() => {
      t2 = ReactTestRenderer.create(
        <XhThemeProvider>
          <MembershipPage />
        </XhThemeProvider>,
      );
    });
    expect(allText(t2.root)).toContain('L3');
    expect(
      t2.root.findAll(n => n.props.testID === 'membership-ghost').length,
    ).toBe(0);
    await act(async () => t2.unmount());

    fakeState.session = { ...fakeState.session, accountId: 'b9' };
    fakeEvents.session.emit(fakeState.session);
    fakeState.responses.delete('GET /v1/membership/me');
    let t3!: ReactTestRenderer.ReactTestRenderer;
    act(() => {
      t3 = ReactTestRenderer.create(
        <XhThemeProvider>
          <MembershipPage />
        </XhThemeProvider>,
      );
    });
    expect(
      t3.root.findAll(n => n.props.testID === 'membership-ghost').length,
    ).toBeGreaterThan(0);
    await act(async () => t3.unmount());
  });
});
