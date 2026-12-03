/*
 * 0.7.1 路线封面不加载:NetImage 自动重试、封面候选链(路线封面 → 地点图 → 品牌渐变)、
 * 失败后防抖重取签名(同一条只刷一次)、内存缓存命中时也立刻后台重取。
 */
import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { routeOf } from '../src/api/bizApi';
import { Pager } from '../src/api';
import type { RouteItem } from '../src/api';
import { UserPage } from '../src/pages/people/UserPage';
import { DeckCard } from '../src/pages/people/ProfileRoutes';
import { coverCandidates } from '../src/pages/route/rules';
import {
  DiscoverRouteCard,
  withFreshCovers,
} from '../src/pages/discover/libCards';
import { miniRoute } from '../src/pages/discover/miniModels';
import { XhThemeProvider } from '../src/theme';
import { COVER_REFRESH_DEBOUNCE_MS, useCoverRefresh } from '../src/ui';
import { fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { byTestId, failImage } from './helpers';

beforeEach(resetFakeHost);
jest.setTimeout(20000);

const mounted: ReactTestRenderer.ReactTestRenderer[] = [];
afterEach(async () => {
  await act(async () => mounted.splice(0).forEach(t => t.unmount()));
});

const sleep = (ms: number) =>
  act(() => new Promise<void>(r => setTimeout(r, ms)));

async function render(el: React.ReactElement) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(
      <XhThemeProvider scheme="dark">{el}</XhThemeProvider>,
    );
  });
  mounted.push(tree);
  await sleep(0);
  return tree;
}

const json = (status: number, body: unknown) => ({
  status,
  body: JSON.stringify(body),
});

const wire = (id: string, coverUrl: string | null, nodeCovers: string[]) => ({
  id,
  title: `路线${id}`,
  cityName: '武汉',
  status: 'PUBLISHED',
  coverUrl,
  nodes: nodeCovers.map((c, i) => ({
    title: `地点${i}`,
    sortOrder: i,
    coverUrl: c || null,
  })),
});

const imgUri = (tree: ReactTestRenderer.ReactTestRenderer, id: string) =>
  byTestId(tree.root, id).props.source?.uri as string | undefined;

describe('封面候选', () => {
  it('路线封面在前,其后第一个有图的地点;去重;都没有为空', () => {
    expect(
      coverCandidates(routeOf(wire('a', 'https/c', ['', ' ', 'https/n2']))),
    ).toEqual(['https/c', 'https/n2']);
    expect(coverCandidates(routeOf(wire('a', null, ['https/n1'])))).toEqual([
      'https/n1',
    ]);
    expect(coverCandidates(routeOf(wire('a', '  ', [])))).toEqual([]);
    expect(
      miniRoute(routeOf(wire('a', null, ['', 'https/n2']))).placeCoverUrl,
    ).toBe('https/n2');
  });

  it('withFreshCovers 只换封面和地点图,别的字段不动', () => {
    const old = routeOf({
      ...wire('a', 'old', ['n-old']),
      memberCount: 3,
    } as never);
    const fresh = routeOf(wire('a', 'new', ['n-new']));
    const merged = withFreshCovers(old, fresh);
    expect(merged.coverUrl).toBe('new');
    expect(merged.nodes[0]!.coverUrl).toBe('n-new');
    expect(merged.memberCount).toBe(3);
    expect(withFreshCovers(old, routeOf(wire('b', 'x', [])))).toBe(old);
  });
});

describe('个人主页路线卡封面', () => {
  it('封面重试后仍失败:退到地点图,并通知重取一次', async () => {
    const onCoverError = jest.fn();
    const r = routeOf(
      wire('r1', 'https://img/ai.webp?s=a%2Bb', ['https://img/p.webp']),
    );
    const tree = await render(
      <DeckCard route={r} onPress={() => {}} onCoverError={onCoverError} />,
    );
    expect(imgUri(tree, 'deck-cover-r1-img')).toBe(
      'https://img/ai.webp?s=a%2Bb',
    );
    await failImage(tree.root, 'deck-cover-r1-img', act);
    expect(onCoverError).toHaveBeenCalledTimes(1);
    expect(onCoverError).toHaveBeenCalledWith('r1');
    expect(imgUri(tree, 'deck-cover-r1-img')).toBe('https://img/p.webp');
    // 地点图也失败:品牌渐变,不留灰底
    await failImage(tree.root, 'deck-cover-r1-img', act);
    expect(byTestId(tree.root, 'deck-cover-r1-brand')).toBeTruthy();
    expect(
      tree.root.findAll(n => n.props.testID === 'deck-cover-r1-img'),
    ).toHaveLength(0);
  });

  it('没有封面也没有地点图:直接品牌渐变', async () => {
    const tree = await render(
      <DeckCard route={routeOf(wire('r2', null, []))} onPress={() => {}} />,
    );
    expect(byTestId(tree.root, 'deck-cover-r2-brand')).toBeTruthy();
  });

  it('换了新签名(reload 回来)重新用路线封面', async () => {
    const r = routeOf(wire('r3', 'https://img/old', ['https://img/p']));
    const tree = await render(<DeckCard route={r} onPress={() => {}} />);
    await failImage(tree.root, 'deck-cover-r3-img', act);
    expect(imgUri(tree, 'deck-cover-r3-img')).toBe('https://img/p');
    await act(async () =>
      tree.update(
        <XhThemeProvider scheme="dark">
          <DeckCard
            route={routeOf(wire('r3', 'https://img/new', ['https://img/p']))}
            onPress={() => {}}
          />
        </XhThemeProvider>,
      ),
    );
    expect(imgUri(tree, 'deck-cover-r3-img')).toBe('https://img/new');
  });

  it('主页:封面失败 → 防抖后重取 /v1/routes 一次;同一条再失败不再刷;新签名换上', async () => {
    fakeState.responses.set(
      'GET /v1/social/users/u2',
      json(200, { accountId: 'u2', displayName: '小李' }),
    );
    const LIST = 'GET /v1/routes?ownerId=u2&limit=10';
    let n = 0;
    fakeState.handlers.set(LIST, () => {
      n += 1;
      return json(200, {
        items: [
          { route: wire('ra', `https://img/ai-${n}`, []) },
          { route: wire('rb', `https://img/b-${n}`, []) },
        ],
      });
    });
    const tree = await render(<UserPage accountId="u2" />);
    await sleep(0);
    const listCalls = () =>
      fakeState.calls.filter(
        c => c[0] === 'request' && c[2] === '/v1/routes?ownerId=u2&limit=10',
      ).length;
    expect(listCalls()).toBe(1);
    expect(imgUri(tree, 'deck-cover-ra-img')).toBe('https://img/ai-1');
    // 两张卡同时失败:合成一次重取
    const onErr = (id: string) =>
      act(async () =>
        tree.root
          .findAll(
            x => x.props.testID === id && typeof x.props.onError === 'function',
          )[0]!
          .props.onError(),
      );
    await onErr('deck-cover-ra-img');
    await onErr('deck-cover-rb-img');
    await sleep(650); // NetImage 自动重试
    await onErr('deck-cover-ra-img');
    await onErr('deck-cover-rb-img');
    expect(listCalls()).toBe(1);
    await sleep(COVER_REFRESH_DEBOUNCE_MS + 50);
    expect(listCalls()).toBe(2);
    expect(imgUri(tree, 'deck-cover-ra-img')).toBe('https://img/ai-2');
    // 新签名还是失败:同一条不再刷,画品牌渐变
    await failImage(tree.root, 'deck-cover-ra-img', act);
    await sleep(COVER_REFRESH_DEBOUNCE_MS + 50);
    expect(listCalls()).toBe(2);
    expect(byTestId(tree.root, 'deck-cover-ra-brand')).toBeTruthy();
  });

  it('user-routes 缓存命中(旧签名)时也立刻后台重取,新签名换上', async () => {
    fakeState.responses.set(
      'GET /v1/social/users/u3',
      json(200, { accountId: 'u3', displayName: '小王' }),
    );
    let n = 0;
    fakeState.handlers.set('GET /v1/routes?ownerId=u3&limit=10', () => {
      n += 1;
      return json(200, {
        items: [{ route: wire('rc', `https://img/c-${n}`, []) }],
      });
    });
    const first = await render(<UserPage accountId="u3" />);
    await sleep(0);
    expect(imgUri(first, 'deck-cover-rc-img')).toBe('https://img/c-1');
    await act(async () => first.unmount());
    mounted.splice(mounted.indexOf(first), 1);
    // 再进来:先摆上缓存(c-1),同时发请求换成 c-2
    const second = await render(<UserPage accountId="u3" />);
    await sleep(0);
    expect(n).toBe(2);
    expect(imgUri(second, 'deck-cover-rc-img')).toBe('https://img/c-2');
  });
});

describe('首页/发现页路线卡封面', () => {
  it('封面失败退到地点图并回调路线 id;都失败写「暂无路线图片」', async () => {
    const onCoverError = jest.fn();
    const r = routeOf(wire('d1', 'https://img/d', ['https://img/dp']));
    const tree = await render(
      <DiscoverRouteCard
        route={r}
        onPress={() => {}}
        onCoverError={onCoverError}
      />,
    );
    expect(imgUri(tree, 'mini-route-d1-cover-img')).toBe('https://img/d');
    await failImage(tree.root, 'mini-route-d1-cover-img', act);
    expect(onCoverError).toHaveBeenCalledWith('d1');
    expect(imgUri(tree, 'mini-route-d1-cover-img')).toBe('https://img/dp');
    await failImage(tree.root, 'mini-route-d1-cover-img', act);
    expect(byTestId(tree.root, 'mini-route-d1-nocover')).toBeTruthy();
  });

  it('列表防抖:同一条只刷一次,不同条合成一批', async () => {
    const refresh = jest.fn();
    let report!: (id: string) => void;
    function Probe() {
      report = useCoverRefresh(refresh, 'scope');
      return null;
    }
    await render(<Probe />);
    act(() => {
      report('a');
      report('a');
      report('b');
    });
    expect(refresh).not.toHaveBeenCalled();
    await sleep(COVER_REFRESH_DEBOUNCE_MS + 50);
    expect(refresh).toHaveBeenCalledTimes(1);
    expect(refresh).toHaveBeenCalledWith(['a', 'b']);
    act(() => report('a'));
    await sleep(COVER_REFRESH_DEBOUNCE_MS + 50);
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('发现页 Pager:按 id 取详情换上新签名,只改那一条', async () => {
    const pager = new Pager<RouteItem>(async () => ({
      items: [
        routeOf(wire('p1', 'https://img/old1', [])),
        routeOf(wire('p2', 'https://img/old2', [])),
      ],
      nextCursor: null,
    }));
    pager.loadMore();
    await sleep(0);
    fakeState.responses.set(
      'GET /v1/routes/p1',
      json(200, { route: wire('p1', 'https://img/new1', []) }),
    );
    const { useRouteCoverRefresh } = require('../src/pages/discover/libCards');
    let report!: (id: string) => void;
    function Probe() {
      report = useRouteCoverRefresh(pager);
      return null;
    }
    await render(<Probe />);
    act(() => report('p1'));
    await sleep(COVER_REFRESH_DEBOUNCE_MS + 50);
    expect(pager.state.items.map(r => r.coverUrl)).toEqual([
      'https://img/new1',
      'https://img/old2',
    ]);
  });
});
