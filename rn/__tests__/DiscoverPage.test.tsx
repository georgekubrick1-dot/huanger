import {
  TAB_BACKGROUND_DARK,
  TAB_BACKGROUND_LIGHT,
  tabPageColor,
} from '../src/ui/TabBackdrop';
import React from 'react';
import { Dimensions } from 'react-native';
import type { RouteItem } from '../src/api';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { DiscoverPage } from '../src/pages/discover/DiscoverPage';
import { discoverColors } from '../src/pages/discover/appearance';
import {
  DiscoverModel,
  NO_LOCATION,
  WUHAN,
  initialFilters,
  nearestCity,
} from '../src/pages/discover/model';
import type { DiscoverSource } from '../src/pages/discover/model';
import {
  groupLabel,
  miniRoute,
  nodesKm,
  routeHours,
  routeKm,
  routePriceLabel,
} from '../src/pages/discover/miniModels';
import {
  discoverModel,
  resetDiscoverModel,
} from '../src/pages/discover/useDiscover';
import { XhThemeProvider, getXhTheme } from '../src/theme';
import type { ColorScheme } from '../src/theme';
import { fakeEvents, fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { MiniRouteCard, decorativeSocial } from '../src/ui';
import { allText, byTestId, flatStyle, pressable } from './helpers';

// 页面按窗口宽度排版:默认按 411 宽的手机竖屏测(宽屏多列另有用例)。
const PHONE = { width: 411, height: 891, scale: 2.625, fontScale: 1 };
beforeEach(() => {
  jest.spyOn(Dimensions, 'get').mockReturnValue(PHONE);
  resetFakeHost();
  resetDiscoverModel();
});

const mountedTrees = new Set<ReactTestRenderer.ReactTestRenderer>();
afterEach(async () => {
  await act(async () => {
    for (const tree of mountedTrees) {
      tree.unmount();
    }
  });
  mountedTrees.clear();
});

const flush = () => act(async () => new Promise<void>(r => setTimeout(r, 0)));

async function render(props: object = {}, scheme?: ColorScheme) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(
      <XhThemeProvider scheme={scheme}>
        <DiscoverPage {...props} />
      </XhThemeProvider>,
    );
  });
  mountedTrees.add(tree);
  await flush();
  return tree;
}

const ok = (body: unknown) => ({ status: 200, body: JSON.stringify(body) });

const SHOPS = 'GET /v1/places/shops?city=wuhan&sort=recommend&limit=20';
const CITIES = 'GET /v1/cities';
const citiesBody = {
  items: [
    {
      code: 'shanghai',
      name: '上海',
      adcode: '310100',
      latitude: 31.23,
      longitude: 121.47,
      counts: { food: 269 },
    },
    {
      code: 'wuhan',
      name: '武汉',
      adcode: '420100',
      latitude: 30.59,
      longitude: 114.31,
    },
    { code: 'xian', name: '西安', latitude: 34.34, longitude: 108.94 },
  ],
};
const shopsBody = {
  items: [
    {
      id: 's1',
      name: '巷子里的热干面',
      category: '小吃',
      district: '江汉区',
      businessArea: '江汉路',
      avgPrice: 18,
      rating: 4.6,
      matchedFeatures: ['老字号'],
    },
    { id: 's2', name: '江边烧烤', avgPrice: 66 },
    { id: 's3', name: '第三家' },
  ],
  nextCursor: 'c2',
};
const SPOTS =
  'GET /v1/places/spots?type=scenic&city=wuhan&sort=recommend&limit=20';
const spotsBody = {
  items: [
    {
      type: 'scenic',
      id: 'sc1',
      name: '黄鹤楼',
      level: '5A',
      category: '历史古迹',
      district: '武昌区',
      address: '蛇山西山坡特1号',
      isFree: false,
    },
    {
      type: 'scenic',
      id: 'sc2',
      name: '东湖绿道',
      district: '洪山区',
      isFree: true,
    },
  ],
};
const ROUTES = 'GET /v1/routes?city=wuhan&sort=recommend&limit=20';
const routesBody = {
  items: [
    {
      route: {
        id: 'r1',
        title: '江城一日',
        cityName: '武汉',
        date: '2026-11-10',
        recruitmentStatus: 'RECRUITING',
        maxParticipants: 6,
        memberCount: 2,
      },
    },
  ],
};
const USERS = 'GET /v1/social/users?limit=20';
const usersBody = {
  items: [
    {
      accountId: 'u2',
      displayName: '晃友小李',
      level: 3,
      relation: { following: false, followedBy: true },
    },
    { accountId: 'a1', displayName: '我自己' },
  ],
};

const requests = () =>
  fakeState.calls
    .filter(c => c[0] === 'request')
    .map(c => `${c[1]} ${c[2]}`)
    // 卡片上的收藏心一批查一次状态,另有单测;城市列表另有单测
    .filter(r => !r.startsWith('GET /v1/favorites/status'))
    .filter(r => r !== CITIES);

describe('发现页(RN)', () => {
  it('首屏:顶栏、搜索框、四个页签、排序条,店铺双列卡;只取当前页签的第一页', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    const tree = await render();
    const s = allText(tree.root);
    for (const w of [
      '武汉',
      '宝藏店铺',
      '宝藏机位',
      '今日路线',
      '找晃友',
      '推荐',
      '离我最近',
      '口碑最好',
      '人气最高',
      '巷子里的热干面',
      '江边烧烤',
    ]) {
      expect(s).toContain(w);
    }
    // Tab 根页面没有返回键
    expect(
      tree.root.findAll(n => n.props.accessibilityLabel === '返回'),
    ).toHaveLength(0);
    // 景区列表已撤销;酒店、精选榜单快捷入口继续隐藏。
    for (const w of ['景区', '酒店', '精选榜单']) {
      expect(s).not.toContain(w);
    }
    // 顶部标题「发现」同安排页(XhScreen 顶栏);下面城市 + 搜索框和三个页签,没有问候语
    for (const w of ['把日子，晃出一点新鲜', '今天，想怎么晃？']) {
      expect(s).not.toContain(w);
    }
    const headers = tree.root.findAll(
      n => typeof n.type === 'string' && n.props.accessibilityRole === 'header',
    );
    expect(headers).toHaveLength(0);
    expect(byTestId(tree.root, 'discover-backdrop')).toBeTruthy();
    expect(flatStyle(byTestId(tree.root, 'discover-search')).borderRadius).toBe(
      999,
    );
    // 排序页签照搭子广场 route-sorts:两端对齐,纯文字,没有胶囊底
    expect(
      flatStyle(byTestId(tree.root, 'discover-sorts')).justifyContent,
    ).toBe('space-between');
    const rec = flatStyle(byTestId(tree.root, 'discover-sort-Recommend'));
    expect(rec.backgroundColor).toBe(discoverColors.light.accentSoft);
    expect(rec.borderRadius).toBe(999);
    expect(requests()).toEqual([SHOPS]);
    expect(byTestId(tree.root, 'discover-search-input').props.placeholder).toBe(
      '搜店名、美食或街区',
    );
    // 推荐是选中的胶囊
    expect(
      byTestId(tree.root, 'discover-sort-Recommend').props.accessibilityState,
    ).toMatchObject({ selected: true });
    await act(async () => tree.unmount());
  });

  it('点店铺卡开店铺详情;景区、酒店、精选榜单入口先藏起来(不渲染)', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    const tree = await render();
    await act(async () =>
      tree.root
        .findAll(
          n =>
            n.props.accessibilityLabel === '查看店铺巷子里的热干面' &&
            typeof n.props.onPress === 'function',
        )[0]!
        .props.onPress({ stopPropagation() {} }),
    );
    for (const id of [
      'discover-scenic',
      'discover-hotel',
      'discover-curations',
    ]) {
      expect(tree.root.findAll(n => n.props.testID === id)).toHaveLength(0);
    }
    const opened = fakeState.calls
      .filter(c => c[0] === 'openPage')
      .map(c => c[1]);
    expect(opened).toEqual(['shop|s1']);
    await act(async () => tree.unmount());
  });

  it('四个页签:宝藏机位排第二;没点开不取景区,也没有景区、酒店快捷入口', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    const tree = await render();
    const tabs = tree.root
      .findAll(
        n =>
          typeof n.type === 'string' &&
          n.props.accessibilityRole === 'tab' &&
          String(n.props.testID ?? '').startsWith('discover-tab-'),
      )
      .map(n => n.props.testID);
    expect(tabs).toEqual([
      'discover-tab-Shops',
      'discover-tab-Spots',
      'discover-tab-Routes',
      'discover-tab-People',
    ]);
    expect(
      tree.root.findAll(n => n.props.testID === 'discover-scenic'),
    ).toHaveLength(0);
    expect(requests()).toEqual([SHOPS]);
    await act(async () => tree.unmount());
  });

  it('宝藏机位:先用服务器景区数据,按当前城市取;宝藏店铺同款卡(等级、类别、免费标签,地址),点卡进景区详情', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    fakeState.responses.set(SPOTS, ok(spotsBody));
    const tree = await render();
    await act(async () =>
      pressable(tree.root, 'discover-tab-Spots').props.onPress(),
    );
    await flush();
    expect(requests()).toEqual([SHOPS, SPOTS]);
    expect(byTestId(tree.root, 'discover-spots')).toBeTruthy();
    const s = allText(tree.root);
    for (const w of [
      '黄鹤楼',
      '5A',
      '历史古迹',
      '蛇山西山坡特1号',
      '东湖绿道',
      '免费',
      '洪山区',
      '推荐',
      '离我最近',
    ]) {
      expect(s).toContain(w);
    }
    // 景区没有人均,也不编推荐官 / 体验官人数
    expect(s).not.toContain('/人');
    expect(s).not.toContain('名推荐官');
    expect(byTestId(tree.root, 'discover-search-input').props.placeholder).toBe(
      '搜景点、地标或街区',
    );
    await act(async () =>
      tree.root
        .findAll(
          n =>
            n.props.accessibilityLabel === '查看机位黄鹤楼' &&
            typeof n.props.onPress === 'function',
        )[0]!
        .props.onPress({ stopPropagation() {} }),
    );
    const opened = fakeState.calls
      .filter(c => c[0] === 'openPage')
      .map(c => c[1]);
    expect(opened).toEqual(['spot|Scenic|sc1']);
    await act(async () => tree.unmount());
  });

  it('宝藏机位:换排序只重取机位并带上 sort,离我最近带经纬度;搜索带 query;空态文案', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    fakeState.responses.set(SPOTS, ok(spotsBody));
    fakeState.responses.set(
      'GET /v1/places/spots?type=scenic&city=wuhan&sort=rating&limit=20',
      ok({ items: [{ type: 'scenic', id: 'sc9', name: '口碑景点' }] }),
    );
    fakeState.location = { lat: 30.5, lng: 114.3 };
    fakeState.responses.set(
      'GET /v1/places/spots?type=scenic&city=wuhan&sort=distance&lat=30.5&lng=114.3&limit=20',
      ok({ items: [{ type: 'scenic', id: 'sc8', name: '最近的景点' }] }),
    );
    fakeState.responses.set(
      'GET /v1/places/spots?type=scenic&city=wuhan&query=%E6%B9%96&sort=distance&lat=30.5&lng=114.3&limit=20',
      ok({ items: [] }),
    );
    const tree = await render();
    await act(async () =>
      pressable(tree.root, 'discover-tab-Spots').props.onPress(),
    );
    await flush();
    await act(async () =>
      pressable(tree.root, 'discover-spot-sort-Rating').props.onPress(),
    );
    await flush();
    expect(allText(tree.root)).toContain('口碑景点');
    expect(allText(tree.root)).not.toContain('黄鹤楼');
    await act(async () =>
      pressable(tree.root, 'discover-spot-sort-Distance').props.onPress(),
    );
    await flush();
    expect(allText(tree.root)).toContain('最近的景点');
    expect(
      byTestId(tree.root, 'discover-spot-sort-Distance').props
        .accessibilityState,
    ).toMatchObject({ selected: true });
    const input = () => byTestId(tree.root, 'discover-search-input');
    await act(async () => input().props.onChangeText('湖'));
    await act(async () => input().props.onSubmitEditing());
    await flush();
    expect(allText(tree.root)).toContain('当前城市暂无机位');
    // 店铺排序不受影响
    expect(
      requests().filter(r => r.startsWith('GET /v1/places/shops')),
    ).toEqual([SHOPS]);
    await act(async () => tree.unmount());
  });

  it('换排序从第一页重来;「离我最近」没定到位时提示且排序不变,定到了带经纬度', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    fakeState.responses.set(
      'GET /v1/places/shops?city=wuhan&sort=rating&limit=20',
      ok({ items: [{ id: 's9', name: '口碑小馆' }] }),
    );
    const tree = await render();
    await act(async () =>
      pressable(tree.root, 'discover-sort-Rating').props.onPress(),
    );
    await flush();
    expect(allText(tree.root)).toContain('口碑小馆');
    expect(allText(tree.root)).not.toContain('巷子里的热干面');

    await act(async () =>
      pressable(tree.root, 'discover-sort-Distance').props.onPress(),
    );
    await flush();
    expect(fakeState.calls).toContainEqual(['toast', NO_LOCATION]);
    expect(
      byTestId(tree.root, 'discover-sort-Rating').props.accessibilityState,
    ).toMatchObject({ selected: true });

    fakeState.location = { lat: 30.5, lng: 114.3 };
    fakeState.responses.set(
      'GET /v1/places/shops?city=wuhan&sort=distance&lat=30.5&lng=114.3&limit=20',
      ok({ items: [{ id: 's8', name: '最近的店', distanceM: 320 }] }),
    );
    await act(async () =>
      pressable(tree.root, 'discover-sort-Distance').props.onPress(),
    );
    await flush();
    expect(allText(tree.root)).toContain('最近的店');
    expect(
      byTestId(tree.root, 'discover-sort-Distance').props.accessibilityState,
    ).toMatchObject({ selected: true });
    await act(async () => tree.unmount());
  });

  it('搜索:提交后店铺带 query 重搜,清空回到全部;切到找晃友占位字变「搜名字，遇见合拍的人」并按同一个词搜', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    fakeState.responses.set(
      'GET /v1/places/shops/search?city=wuhan&query=%E7%83%AD%E5%B9%B2%E9%9D%A2&limit=20',
      ok({ items: [{ id: 's1', name: '巷子里的热干面' }] }),
    );
    fakeState.responses.set(
      'GET /v1/social/users?query=%E7%83%AD%E5%B9%B2%E9%9D%A2&limit=20',
      ok({ items: [] }),
    );
    const tree = await render();
    const input = () => byTestId(tree.root, 'discover-search-input');
    await act(async () => input().props.onChangeText('  热干面 '));
    await act(async () => input().props.onSubmitEditing());
    await flush();
    expect(requests()).toContain(
      'GET /v1/places/shops/search?city=wuhan&query=%E7%83%AD%E5%B9%B2%E9%9D%A2&limit=20',
    );
    expect(allText(tree.root)).not.toContain('江边烧烤');

    await act(async () =>
      pressable(tree.root, 'discover-tab-People').props.onPress(),
    );
    await flush();
    expect(input().props.placeholder).toBe('搜名字，遇见合拍的人');
    // 空态保留 huanger 原句,不用设计库 EmptyState 的文案
    expect(allText(tree.root)).toContain('没有找到晃友');
    expect(allText(tree.root)).not.toContain('暂时没找到');

    await act(async () =>
      pressable(tree.root, 'discover-search-clear').props.onPress(),
    );
    expect(input().props.value).toBe('');
    await act(async () => tree.unmount());
  });

  it('今日路线:路线卡、点开详情;空和出错同 Compose 的文案', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    fakeState.responses.set(ROUTES, ok(routesBody));
    const tree = await render();
    await act(async () =>
      pressable(tree.root, 'discover-tab-Routes').props.onPress(),
    );
    await flush();
    expect(allText(tree.root)).toContain('江城一日');
    expect(allText(tree.root)).toContain('没有更多了');
    await act(async () =>
      tree.root
        .findAll(
          n =>
            n.props.accessibilityLabel === '查看路线江城一日' &&
            typeof n.props.onPress === 'function',
        )[0]!
        .props.onPress({ stopPropagation() {} }),
    );
    expect(fakeState.calls).toContainEqual(['openPage', 'route|r1']);
    await act(async () => tree.unmount());

    resetDiscoverModel();
    fakeState.responses.set(ROUTES, ok({ items: [] }));
    const empty = await render({ tabRequest: 'Routes#1' });
    expect(allText(empty.root)).toContain('暂时没有正在招募的路线');
    expect(allText(empty.root)).not.toContain('还没有合适的路线');
    // 需求 27:空的时候让晃儿帮你排一条,回对话页并预填一句话
    expect(allText(empty.root)).toContain('让晃儿帮你排一条');
    await act(async () =>
      pressable(empty.root, 'discover-routes-ask').props.onPress(),
    );
    expect(fakeState.calls).toContainEqual([
      'askHuanger',
      '帮我排一条今天能去的路线',
    ]);
    await act(async () => empty.unmount());

    resetDiscoverModel();
    fakeState.responses.set(ROUTES, { status: 0, body: '' });
    const failed = await render({ tabRequest: 'Routes#1' });
    expect(allText(failed.root)).toContain('网络不通，请检查网络后重试');
    expect(allText(failed.root)).toContain('重新加载');
    await act(async () => failed.unmount());
  });

  it('店铺空态、到底文案同 Compose', async () => {
    fakeState.responses.set(SHOPS, ok({ items: [] }));
    const tree = await render();
    expect(allText(tree.root)).toContain('当前城市暂无店铺');
    expect(allText(tree.root)).not.toContain('这附近暂时没找到');
    await act(async () => tree.unmount());

    resetDiscoverModel();
    fakeState.responses.set(SHOPS, ok({ items: [{ id: 's1', name: 'A' }] }));
    const end = await render();
    expect(allText(end.root)).toContain('已经看完当前城市的店铺');
    await act(async () => end.unmount());
  });

  it('找晃友:组件库晃友卡;关注先改界面,失败改回来并提示;自己那张没有关注按钮', async () => {
    fakeState.responses.set(USERS, ok(usersBody));
    fakeState.responses.set('POST /v1/social/follows/u2', {
      status: 429,
      body: '{"error":{"code":"RATE_LIMITED","message":"操作太频繁"}}',
    });
    const tree = await render({ tabRequest: 'People#1' });
    expect(allText(tree.root)).toContain('晃友小李');
    expect(allText(tree.root)).toContain('L3');
    expect(allText(tree.root)).toContain('回关');
    const card = (id: string) =>
      tree.root.findAll(
        n => n.props.testID === `discover-user-${id}` && n.props.onPress,
      )[0]!;
    expect(card('a1').props.follow).toBeUndefined();
    let pending!: Promise<void>;
    await act(async () => {
      pending = Promise.resolve(card('u2').props.follow.onPress());
    });
    await pending;
    await flush();
    expect(requests()).toContain('POST /v1/social/follows/u2');
    expect(card('u2').props.follow.on).toBe(false);
    expect(allText(tree.root)).toContain('回关');
    expect(fakeState.calls.some(c => c[0] === 'toast')).toBe(true);

    fakeState.responses.set('POST /v1/social/follows/u2', ok({}));
    await act(async () =>
      pressable(tree.root, 'discover-user-u2-follow').props.onPress(),
    );
    await flush();
    expect(card('u2').props.follow.on).toBe(true);
    expect(allText(tree.root)).toContain('互相关注');
    await act(async () => card('u2').props.onPress());
    expect(fakeState.calls).toContainEqual(['openPage', 'user|u2']);
    await act(async () => tree.unmount());
  });

  it('切走再回来与宿主重建都保留同账号页签、排序、列表且不重复取', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    fakeState.responses.set(ROUTES, ok(routesBody));
    const first = await render({ host: 'h1' });
    await act(async () =>
      pressable(first.root, 'discover-tab-Routes').props.onPress(),
    );
    await flush();
    await act(async () => first.unmount());
    const n = requests().length;

    const again = await render({ host: 'h1' });
    expect(allText(again.root)).toContain('江城一日');
    expect(requests().length).toBe(n);
    await act(async () => again.unmount());

    // 同一个页签请求只认一次:再挂上不会把用户选的页签改回去
    fakeState.responses.set(USERS, ok(usersBody));
    const req = await render({ host: 'h1', tabRequest: 'Shops#1' });
    await act(async () =>
      pressable(req.root, 'discover-tab-People').props.onPress(),
    );
    await flush();
    await act(async () => req.unmount());
    const back = await render({ host: 'h1', tabRequest: 'Shops#1' });
    expect(allText(back.root)).toContain('晃友小李');
    await act(async () => back.unmount());

    const fresh = await render({ host: 'h2' });
    expect(allText(fresh.root)).toContain('晃友小李');
    expect(
      byTestId(fresh.root, 'discover-tab-People').props.accessibilityState,
    ).toMatchObject({ selected: true });
    await act(async () => fresh.unmount());
  });

  it('返回不自动追加页；手动下拉请求首页；离线页签期间退出也清缓存', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    const tree = await render();
    const list = tree.root.find(
      n => typeof n.type === 'string' && n.props.onEndReached != null,
    );
    const before = requests().length;
    await act(async () => list.props.onEndReached());
    expect(requests()).toHaveLength(before);
    const refresh = tree.root.findAll(
      n => typeof n.props.onRefresh === 'function',
    )[0]!;
    await act(async () => refresh.props.onRefresh());
    await flush();
    expect(requests()).toHaveLength(before + 1);
    const original = discoverModel('a1');
    await act(async () => tree.unmount());
    fakeEvents.session.emit({
      signedIn: false,
      accountId: null,
      phoneMasked: null,
    });
    expect(discoverModel('a1')).not.toBe(original);
  });

  it('城市:接口取不到时只有武汉,没有「全部城市」;城市按钮不抢键盘焦点', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    const tree = await render();
    expect(byTestId(tree.root, 'discover-city').props.focusable).toBe(false);
    await act(async () =>
      pressable(tree.root, 'discover-city').props.onPress(),
    );
    const s = allText(tree.root);
    expect(s).not.toContain('全部城市');
    expect(byTestId(tree.root, 'discover-city-menu-0')).toBeTruthy();
    expect(
      tree.root.findAll(n => n.props.testID === 'discover-city-menu-1'),
    ).toHaveLength(0);
    await act(async () =>
      pressable(tree.root, 'discover-city-menu-0').props.onPress(),
    );
    // 选的还是武汉:不重取
    expect(requests()).toEqual([SHOPS]);
    await act(async () => tree.unmount());
  });

  it('城市:列表照接口顺序、只显示城市名,当前城市打勾;定位最近的城市当默认,切城市后按新城市取店铺并记住', async () => {
    fakeState.responses.set(CITIES, ok(citiesBody));
    fakeState.location = { lat: 34.2, lng: 108.9 };
    const xian = 'GET /v1/places/shops?city=xian&sort=recommend&limit=20';
    const sh = 'GET /v1/places/shops?city=shanghai&sort=recommend&limit=20';
    fakeState.responses.set(xian, ok(shopsBody));
    fakeState.responses.set(sh, ok(shopsBody));
    const tree = await render();
    await flush();
    expect(byTestId(tree.root, 'discover-city').props.accessibilityLabel).toBe(
      '城市：西安',
    );
    expect(requests()).toEqual([xian]);
    await act(async () =>
      pressable(tree.root, 'discover-city').props.onPress(),
    );
    const labels = [0, 1, 2].map(i =>
      allText(byTestId(tree.root, `discover-city-menu-${i}`)),
    );
    expect(labels).toEqual(['上海', '武汉', '西安']);
    expect(
      [0, 1, 2].map(
        i =>
          pressable(tree.root, `discover-city-menu-${i}`).props
            .accessibilityState.selected,
      ),
    ).toEqual([false, false, true]);
    expect(labels.join('')).not.toMatch(/\d/);
    await act(async () =>
      pressable(tree.root, 'discover-city-menu-0').props.onPress(),
    );
    await flush();
    expect(byTestId(tree.root, 'discover-city').props.accessibilityLabel).toBe(
      '城市：上海',
    );
    expect(requests()).toEqual([xian, sh]);
    expect(fakeState.cache.get('a1/discover-city')).toBe('"shanghai"');
    await act(async () => tree.unmount());
  });

  it.each(['light', 'dark'] as const)(
    '%s:发现局部配色取09/10，列表透明显示原稿窗影且保留店铺内容',
    async scheme => {
      fakeState.responses.set(SHOPS, ok(shopsBody));
      const tree = await render({}, scheme);
      const t = getXhTheme(scheme).colors;
      const local = discoverColors[scheme];
      // 发现、安排、晃友共用一张窗影图,底色是图的底部实色(0.6.18.4)
      expect(
        flatStyle(byTestId(tree.root, 'discover-screen')).backgroundColor,
      ).toBe(tabPageColor(scheme === 'dark'));
      expect(byTestId(tree.root, 'discover-backdrop').props.source).toEqual(
        scheme === 'dark' ? TAB_BACKGROUND_DARK : TAB_BACKGROUND_LIGHT,
      );
      expect(
        flatStyle(byTestId(tree.root, 'discover-shops')).backgroundColor,
      ).toBe('transparent');
      expect(
        flatStyle(byTestId(tree.root, 'discover-search')).backgroundColor,
      ).toBe(local.search);
      const sortText = (v: string) =>
        byTestId(tree.root, `discover-sort-${v}`).findAll(
          n => typeof n.type === 'string' && n.type.includes('Text'),
        )[0]!;
      expect(flatStyle(sortText('Recommend')).color).toBe(t.brand.primary);
      // 深色稿 15:没选中的排序用正文色;浅色照 09/10 用次要色
      expect(flatStyle(sortText('Rating')).color).toBe(
        scheme === 'dark' ? local.text : local.secondary,
      );
      expect(allText(tree.root)).toContain('宝藏店铺');
      expect(allText(tree.root)).toContain('¥');
      await act(async () => tree.unmount());
    },
  );

  it('路线卡照小程序 homeRouteCardModel:成团状态、出发日期时间、时长,后端没有价格时整块不显示', async () => {
    fakeState.responses.set(
      ROUTES,
      ok({
        items: [
          {
            route: {
              id: 'r2',
              title: '东湖骑行',
              cityName: '武汉',
              maxParticipants: 4,
              memberCount: 3,
              departureAt: '2026-11-10T01:30:00Z',
              estimatedEndAt: '2026-11-10T04:00:00Z',
            },
          },
        ],
      }),
    );
    const tree = await render({ tabRequest: 'Routes#1' });
    const s = allText(tree.root);
    for (const w of [
      '今日路线',
      '还差 1 人成行',
      '3/4',
      '11月10日',
      '09:30',
      '2.5小时',
      '距离待确认',
      '路线发起人',
    ]) {
      expect(s).toContain(w);
    }
    expect(s).not.toContain('价格待确认');
    expect(s).not.toContain('待确认¥');
    await act(async () => tree.unmount());
  });

  it('路线卡按小程序实际首页组件和屏宽换算rpx，左右各留32rpx', async () => {
    fakeState.responses.set(ROUTES, ok(routesBody));
    const tree = await render({ tabRequest: 'Routes#1' });
    const scale = Dimensions.get('window').width / 375;
    const card = tree.root.findAll(
      n => /^mini-route-[^-]+$/.test(n.props.testID ?? '') && n.props.onPress,
    )[0]!;
    expect(flatStyle(card).height).toBe(163 * scale);
    const titleStyle = flatStyle(
      card.findAll(
        n => typeof n.type === 'string' && n.props.children === '江城一日',
      )[0]!,
    );
    expect(titleStyle).toMatchObject({
      fontSize: 12 * scale,
      lineHeight: 18 * scale,
      fontWeight: '700',
    });
    const panel = card.findAll(
      n => n.props.style != null && flatStyle(n).width === 139.5 * scale,
    )[0]!;
    expect(flatStyle(panel)).toMatchObject({
      top: 9 * scale,
      right: 10.5 * scale,
      paddingLeft: 0,
    });
    const rows = tree.root.findAll(
      n =>
        n.props.style != null &&
        flatStyle(n).marginHorizontal === 16 * scale - 16,
    );
    expect(rows.length).toBeGreaterThan(0);
    // 后端没有标签:标签行不画
    expect(
      tree.root.findAll(n => /^mini-route-.*-tags$/.test(n.props.testID ?? '')),
    ).toHaveLength(0);
    await act(async () => tree.unmount());
  });

  it('路线卡标签行照小程序 home-route-media__tags:8/12、500,「 · 」连接,单行', async () => {
    const route = {
      ...miniRoute({
        id: 'rt',
        title: '江城一日',
        cityName: '武汉',
        date: null,
        description: null,
        status: null,
        recruitmentStatus: null,
        meetingName: null,
        maxParticipants: 4,
        memberCount: 1,
        applyDeadlineAt: null,
        requiresApproval: false,
        coverUrl: null,
        nodes: [],
        ownerId: null,
        departureAt: null,
        estimatedEndAt: null,
        requirements: null,
        publishedAt: null,
        meetingNote: null,
        costMode: 'SELF_PAY',
        pricePerPersonCents: null,
        splitStatus: null,
        formedAt: null,
        displayPrice: null,
        hostName: null,
        hostAvatarUrl: null,
        hostLevel: null,
        tags: ['人文', '美食', '漫步'],
        distanceKm: null,
        memberAvatarUrls: [],
      } as RouteItem),
      tags: ['人文', '美食', '漫步'],
    };
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <MiniRouteCard route={route} onPress={() => {}} />
        </XhThemeProvider>,
      );
    });
    const tags = byTestId(tree.root, 'mini-route-rt-tags');
    expect(allText(tags)).toContain('人文 · 美食 · 漫步');
    expect(tags.props.numberOfLines).toBe(1);
    const scale = Dimensions.get('window').width / 375;
    expect(flatStyle(tags)).toMatchObject({
      fontSize: 10 * scale,
      lineHeight: 14 * scale,
    });
    await act(async () => tree.unmount());
  });

  it('卡片收藏心:一批查状态;点了先改界面,失败改回来并提示;深色同样有', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    fakeState.responses.set(
      'GET /v1/favorites/status?targets=SHOP%3As1%2CSHOP%3As2%2CSHOP%3As3',
      ok({ 'SHOP:s1': true, 'SHOP:s2': false }),
    );
    fakeState.responses.set('DELETE /v1/favorites/SHOP/s1', {
      status: 500,
      body: '',
    });
    const tree = await render();
    await flush();
    const heart = (label: string) =>
      tree.root.findAll(
        n =>
          n.props.accessibilityLabel === label &&
          typeof n.props.onPress === 'function',
      )[0];
    expect(heart('取消收藏巷子里的热干面')).toBeDefined();
    expect(heart('收藏江边烧烤')).toBeDefined();
    await act(async () =>
      heart('取消收藏巷子里的热干面')!.props.onPress({ stopPropagation() {} }),
    );
    await flush();
    expect(
      fakeState.calls.some(
        c =>
          c[0] === 'request' &&
          c[1] === 'DELETE' &&
          c[2] === '/v1/favorites/SHOP/s1',
      ),
    ).toBe(true);
    expect(heart('取消收藏巷子里的热干面')).toBeDefined();
    expect(fakeState.calls.some(c => c[0] === 'toast')).toBe(true);

    await act(async () => fakeEvents.scheme.emit('dark'));
    expect(byTestId(tree.root, 'treasure-shop-s1-favorite')).toBeDefined();
    expect(
      byTestId(tree.root, 'treasure-shop-s1-favorite').props.accessibilityState,
    ).toMatchObject({ selected: true });
    await act(async () => tree.unmount());
  });

  it('参照店铺页 / 搭子广场:没有首页分区标题;路线有四个排序页签、没有列表头(深色稿 15);店铺卡照 treasure-shop-card', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    fakeState.responses.set(ROUTES, ok({ ...routesBody, total: 12 }));
    const tree = await render();
    // 店铺:不再有「宝藏店铺」分区标题(页签已经说明)
    expect(
      tree.root.findAll(n => /^discover-section-/.test(n.props.testID ?? '')),
    ).toHaveLength(0);
    const s = allText(tree.root);
    // 标签 = 分类 + 特点;位置行 = 地址(不是「类别 · 商圈」)
    expect(s).toContain('小吃');
    expect(s).toContain('老字号');
    expect(s).not.toContain('小吃 · 江汉路');
    // 推荐官 / 体验官:装饰人数(按店铺 id 固定)
    expect(s).toContain(`${decorativeSocial('s1').recommenders}名推荐官`);
    expect(s).toContain(`${decorativeSocial('s1').experiencers}名体验官`);
    // 卡片不写死高度(首页版 minHeight 188 会让没标签的卡下半截空着)
    const card = byTestId(tree.root, 'treasure-shop-s1');
    expect(flatStyle(card).height).toBeUndefined();
    expect(flatStyle(card).minHeight).toBeUndefined();

    await act(async () =>
      pressable(tree.root, 'discover-tab-Routes').props.onPress(),
    );
    await flush();
    const r = allText(tree.root);
    // 排序条:推荐 / 最新发布 / 即将出发 / 人气最高,默认推荐;排序下面直接接卡片,不写「为你推荐 / N 条」
    for (const w of ['推荐', '最新发布', '即将出发', '人气最高']) {
      expect(r).toContain(w);
    }
    expect(r).not.toContain('为你推荐');
    expect(r).not.toContain('12 条');
    expect(
      tree.root.findAll(n => n.props.testID === 'discover-route-head'),
    ).toHaveLength(0);
    expect(
      byTestId(tree.root, 'discover-route-sort-recommended').props
        .accessibilityState,
    ).toMatchObject({ selected: true });
    expect(r).not.toContain('今日路线|今日路线');
    // 换成「即将出发」:按 sort=departure 重取
    fakeState.responses.set(
      'GET /v1/routes?city=wuhan&sort=departure&limit=20',
      ok({ ...routesBody, total: 3 }),
    );
    await act(async () =>
      pressable(tree.root, 'discover-route-sort-departure').props.onPress(),
    );
    await flush();
    expect(requests()).toContain(
      'GET /v1/routes?city=wuhan&sort=departure&limit=20',
    );
    expect(
      byTestId(tree.root, 'discover-route-sort-departure').props
        .accessibilityState,
    ).toMatchObject({ selected: true });
    await act(async () => tree.unmount());
  });

  it('路线卡右格按小程序 106rpx 起步,长值只撑宽不截断(「9.3km」「14.5小时」)', async () => {
    fakeState.responses.set(ROUTES, ok(routesBody));
    const tree = await render({ tabRequest: 'Routes#1' }, 'dark');
    const cell = tree.root.findAll(
      n =>
        n.props.style != null &&
        flatStyle(n).borderLeftWidth != null &&
        flatStyle(n).paddingLeft === (9 * Dimensions.get('window').width) / 375,
    )[0]!;
    const scale = Dimensions.get('window').width / 375;
    expect(flatStyle(cell).width).toBeUndefined();
    expect(flatStyle(cell).minWidth).toBeCloseTo(53 * scale);
    expect(flatStyle(cell).flexShrink).toBe(0);
    await act(async () => tree.unmount());
  });

  it('路线卡:没封面时占位字只在手撕纸左边的可见区居中;发起人头像用默认头像,不写「路」', async () => {
    fakeState.responses.set(ROUTES, ok(routesBody));
    const tree = await render({ tabRequest: 'Routes#1' });
    const hole = tree.root.findAll(n =>
      /^mini-route-.*-nocover$/.test(n.props.testID ?? ''),
    )[0]!;
    // 封面区 = 小程序 media-width 62%
    expect(flatStyle(hole).width).toBe('62%');
    expect(allText(hole)).toContain('暂无路线图片');
    const card = tree.root.findAll(n =>
      /^mini-route-[^-]+$/.test(n.props.testID ?? ''),
    )[0]!;
    expect(
      card.findAll(n => n.props.testID === 'avatar-fallback').length,
    ).toBeGreaterThan(0);
    expect(allText(card)).not.toMatch(/(^|\|)路(\||$)/);
    await act(async () => tree.unmount());
  });

  it('深色发现页里路线卡照深色稿:文字相同,深灰实心撕纸、白字、米白圆底,不垫模糊封面', async () => {
    const colorsOf = async (scheme: 'light' | 'dark') => {
      fakeState.responses.set(ROUTES, ok(routesBody));
      const tree = await render({ tabRequest: 'Routes#1' }, scheme);
      const card = tree.root.findAll(n =>
        /^mini-route-[^-]+$/.test(n.props.testID ?? ''),
      )[0]!;
      const out: string[] = [];
      for (const n of card.findAll(x => x.props.style != null)) {
        const st = flatStyle(n);
        for (const k of ['color', 'backgroundColor', 'borderColor']) {
          if (typeof st[k] === 'string') out.push(`${k}:${st[k]}`);
        }
      }
      const text = allText(card);
      const glass = card.findAll(n =>
        /-paper-glass$/.test(n.props.testID ?? ''),
      ).length;
      await act(async () => tree.unmount());
      return { out, text, glass };
    };
    const light = await colorsOf('light');
    const dark = await colorsOf('dark');
    expect(dark.text).toBe(light.text);
    expect(dark.out).not.toEqual(light.out);
    expect(dark.out).toContain('backgroundColor:#404040');
    expect(dark.out).toContain('color:#FFFFFF');
    expect(dark.out).toContain('backgroundColor:#FAF6F0');
    // 浅色正文 #232323 只留在白底成团胶囊和米白圆底上的符号里
    expect(light.out).toContain(`color:${discoverColors.light.text}`);
    expect(dark.glass).toBe(0);
  });

  it('跟随宿主深浅色;页面里出现的颜色都在当前 scheme 的 semantic 颜色里', async () => {
    fakeState.responses.set(SHOPS, ok(shopsBody));
    const tree = await render();
    await act(async () => fakeEvents.scheme.emit('dark'));
    const dark = getXhTheme('dark').colors;
    expect(
      flatStyle(byTestId(tree.root, 'discover-screen')).backgroundColor,
    ).toBe(tabPageColor(true));
    const palette = new Set<string>([tabPageColor(true).toUpperCase()]);
    const walk = (o: unknown) => {
      if (typeof o === 'string') palette.add(o.toUpperCase());
      else if (o && typeof o === 'object') Object.values(o).forEach(walk);
    };
    walk(dark);
    walk(discoverColors.dark);
    const stray: string[] = [];
    for (const n of tree.root.findAll(x => x.props.style != null)) {
      const st = flatStyle(n);
      for (const k of ['color', 'backgroundColor', 'borderColor']) {
        const v = st[k];
        if (
          typeof v === 'string' &&
          v.startsWith('#') &&
          !palette.has(v.toUpperCase())
        )
          stray.push(v);
      }
    }
    expect(stray).toEqual([]);
    await act(async () => tree.unmount());
  });
});

describe('发现页状态(DiscoverModel,对照 Compose DiscoverState)', () => {
  function source(over: Partial<DiscoverSource> = {}) {
    const calls: string[] = [];
    const src: DiscoverSource = {
      shops: async (f, c) => {
        calls.push(`shops ${f.city?.code ?? '-'} ${f.query} ${f.sort} ${c}`);
        return { items: [], nextCursor: null };
      },
      spots: async (f, c) => {
        calls.push(
          `spots ${f.city?.code ?? '-'} ${f.query} ${f.spotSort} ${c}`,
        );
        return { items: [], nextCursor: null };
      },
      routes: async (f, c) => {
        calls.push(`routes ${f.city?.code ?? '-'} ${f.query} ${c}`);
        return { items: [], nextCursor: null };
      },
      users: async (f, c) => {
        calls.push(`users ${f.query} ${c}`);
        return { items: [], nextCursor: null };
      },
      cities: async () => [{ code: 'wuhan', name: '武汉' }],
      location: async () => null,
      say: t => calls.push(`say ${t}`),
      ...over,
    };
    return { src, calls };
  }

  it('换城市重建店铺、机位和路线,不动找晃友;同一城市不重建', async () => {
    const { src } = source();
    const m = new DiscoverModel(src);
    const s0 = m.getSnapshot();
    m.selectCity({ code: 'shanghai', name: '上海' });
    const s1 = m.getSnapshot();
    expect(s1.shops).not.toBe(s0.shops);
    expect(s1.spots).not.toBe(s0.spots);
    expect(s1.routes).not.toBe(s0.routes);
    expect(s1.people).toBe(s0.people);
    m.selectCity({ code: 'shanghai', name: '上海' });
    expect(m.getSnapshot()).toBe(s1);
  });

  it('搜索去两头空白,各分页都重建;同一个词不重建', () => {
    const { src } = source();
    const m = new DiscoverModel(src);
    const s0 = m.getSnapshot();
    m.search('  面 ');
    const s1 = m.getSnapshot();
    expect(s1.filters.query).toBe('面');
    expect(s1.people).not.toBe(s0.people);
    expect(s1.shops).not.toBe(s0.shops);
    m.search('面');
    expect(m.getSnapshot()).toBe(s1);
  });

  it('换排序只重建店铺;离我最近定不到位提示且不变', async () => {
    const { src, calls } = source();
    const m = new DiscoverModel(src);
    const s0 = m.getSnapshot();
    await m.selectSort('Popular');
    const s1 = m.getSnapshot();
    expect(s1.filters.sort).toBe('Popular');
    expect(s1.routes).toBe(s0.routes);
    expect(s1.spots).toBe(s0.spots);
    expect(s1.shops).not.toBe(s0.shops);
    await m.selectSort('Popular');
    expect(m.getSnapshot()).toBe(s1);
    await m.selectSort('Distance');
    expect(m.getSnapshot()).toBe(s1);
    expect(calls).toContain(`say ${NO_LOCATION}`);
  });

  it('机位换排序只重建机位,和店铺排序各记各的;不是离我最近当下生效', async () => {
    const { src, calls } = source();
    const m = new DiscoverModel(src);
    const s0 = m.getSnapshot();
    m.selectSpotSort('Rating');
    const s1 = m.getSnapshot();
    expect(s1.filters).toMatchObject({ spotSort: 'Rating', sort: 'Recommend' });
    expect(s1.spots).not.toBe(s0.spots);
    expect(s1.shops).toBe(s0.shops);
    expect(s1.routes).toBe(s0.routes);
    await m.selectSpotSort('Rating');
    expect(m.getSnapshot()).toBe(s1);
    await m.selectSpotSort('Distance');
    expect(m.getSnapshot()).toBe(s1);
    expect(calls).toContain(`say ${NO_LOCATION}`);
  });

  it('分页按建立时的筛选取(城市编码、搜索词、排序、位置)', async () => {
    const { src, calls } = source({
      location: async () => ({ lat: 1, lng: 2 }),
    });
    const m = new DiscoverModel(src);
    m.selectCity({ code: 'wuhan', name: '武汉' });
    m.search('面');
    await m.selectSort('Distance');
    expect(m.filters).toMatchObject({
      sort: 'Distance',
      at: { lat: 1, lng: 2 },
    });
    m.getSnapshot().shops.loadMore();
    m.getSnapshot().spots.loadMore();
    m.getSnapshot().routes.loadMore();
    m.getSnapshot().people.loadMore();
    await new Promise<void>(r => setTimeout(r, 0));
    expect(calls).toEqual([
      'shops wuhan 面 Distance null',
      'spots wuhan 面 Recommend null',
      'routes wuhan 面 null',
      'users 面 null',
    ]);
  });

  it('初始筛选:宝藏店铺、城市未定、推荐;城市列表取到就存', async () => {
    expect(initialFilters).toEqual({
      tab: 'Shops',
      city: null,
      query: '',
      sort: 'Recommend',
      routeSort: 'recommended',
      at: null,
      spotSort: 'Recommend',
      spotAt: null,
    });
    const { src } = source();
    const m = discoverModel('k', src);
    await new Promise<void>(r => setTimeout(r, 0));
    expect(m.getSnapshot().cities).toEqual([{ code: 'wuhan', name: '武汉' }]);
    expect(m.getSnapshot().cityReady).toBe(true);
    expect(m.filters.city).toEqual({ code: 'wuhan', name: '武汉' });
    expect(discoverModel('k', src)).toBe(m);
    expect(discoverModel('k2', src)).not.toBe(m);
  });

  const SH = {
    code: 'shanghai',
    name: '上海',
    center: { lat: 31.23, lng: 121.47 },
  };
  const WH = {
    code: 'wuhan',
    name: '武汉',
    center: { lat: 30.59, lng: 114.31 },
  };
  const XA = {
    code: 'xian',
    name: '西安',
    center: { lat: 34.34, lng: 108.94 },
  };
  const tick = () => new Promise<void>(r => setTimeout(r, 0));

  it('默认城市:上次选的(还开着)优先,不再定位', async () => {
    const location = jest.fn(async () => ({ lat: 34.2, lng: 108.9 }));
    const { src } = source({
      cities: async () => [SH, WH, XA],
      savedCity: async () => 'shanghai',
      location,
    });
    const m = new DiscoverModel(src);
    await m.loadCities();
    expect(m.filters.city?.code).toBe('shanghai');
    expect(location).not.toHaveBeenCalled();
  });

  it('默认城市:上次选的已关掉 → 定位最近的;定不到 → 武汉', async () => {
    const a = new DiscoverModel(
      source({
        cities: async () => [SH, WH, XA],
        savedCity: async () => 'beijing',
        location: async () => ({ lat: 31.0, lng: 121.0 }),
      }).src,
    );
    await a.loadCities();
    expect(a.filters.city?.code).toBe('shanghai');
    const b = new DiscoverModel(
      source({
        cities: async () => [SH, WH, XA],
        location: async () => null,
      }).src,
    );
    await b.loadCities();
    expect(b.filters.city?.code).toBe('wuhan');
  });

  it('城市接口失败或为空:只有武汉;定位不影响', async () => {
    const m = new DiscoverModel(
      source({
        cities: async () => {
          throw new Error('x');
        },
        location: async () => ({ lat: 31.0, lng: 121.0 }),
      }).src,
    );
    await m.loadCities();
    expect(m.getSnapshot().cities).toEqual([WUHAN]);
    expect(m.filters.city?.code).toBe('wuhan');
  });

  it('自己选城市会记住;定位期间用户已经选了就听用户的', async () => {
    const saved: string[] = [];
    let resolveAt!: (p: { lat: number; lng: number }) => void;
    const m = new DiscoverModel(
      source({
        cities: async () => [SH, WH, XA],
        location: () => new Promise(r => (resolveAt = r)),
        saveCity: c => saved.push(c),
      }).src,
    );
    const done = m.loadCities();
    await tick();
    m.selectCity(XA);
    resolveAt({ lat: 31.0, lng: 121.0 });
    await done;
    expect(m.filters.city?.code).toBe('xian');
    expect(saved).toEqual(['xian']);
  });

  it('nearestCity:按市中心距离;没中心点的不算', () => {
    expect(nearestCity([SH, WH, XA], { lat: 30.5, lng: 114.2 })).toBe(WH);
    expect(nearestCity([{ code: 'a', name: 'A' }], { lat: 0, lng: 0 })).toBe(
      null,
    );
  });
});

describe('发现页卡片字段(照小程序 homeRouteCardModel / formatRouteDistance)', () => {
  const route = (over: object) =>
    ({
      id: 'r',
      title: 't',
      cityName: null,
      memberCount: 0,
      maxParticipants: null,
      recruitmentStatus: null,
      nodes: [],
      departureAt: null,
      estimatedEndAt: null,
      displayPrice: null,
      hostName: null,
      hostAvatarUrl: null,
      hostLevel: null,
      tags: [],
      distanceKm: null,
      memberAvatarUrls: [],
      ...over,
    } as never);
  it('成团状态:差 1 人、差多人、满员;不限人数时用招募状态', () => {
    expect(groupLabel(route({ maxParticipants: 5, memberCount: 4 }))).toBe(
      '还差 1 人成行',
    );
    expect(groupLabel(route({ maxParticipants: 5, memberCount: 1 }))).toBe(
      '招募中',
    );
    expect(groupLabel(route({ maxParticipants: 5, memberCount: 5 }))).toBe(
      '已成团，等待出发',
    );
    expect(groupLabel(route({ recruitmentStatus: 'FULL' }))).toBe('已满员');
  });
  it('距离:站点直线距离之和,不到 1 公里写米;时长缺一端写「时长待定」', () => {
    expect(routeKm(0.42)).toBe('420m');
    expect(routeKm(12.34)).toBe('12.3km');
    expect(routeKm(null)).toBe('距离待确认');
    const km = nodesKm([
      { lat: 30, lng: 114 },
      { lat: 30.01, lng: 114 },
    ] as never);
    expect(km).toBeCloseTo(1.11, 1);
    expect(
      routeHours({ departureAt: '2026-11-10T01:00:00Z', estimatedEndAt: null }),
    ).toBe('时长待定');
    expect(miniRoute(route({ title: '' })).city).toBe('路线地点待定');
  });
  it('后端卡片字段:发起人、标签(最多 3 个)、后端距离优先、成员头像;价格照小程序,没价格整块不画', () => {
    const r = miniRoute(
      route({
        hostName: '晃晃主理人',
        hostAvatarUrl: 'https://a/h.png',
        tags: ['拍照', '美食', '景点', '住宿'],
        distanceKm: 3.26,
        memberAvatarUrls: ['https://a/1.png'],
        displayPrice: { min: 8800, max: 8800 },
        nodes: [
          { lat: 30, lng: 114 },
          { lat: 31, lng: 114 },
        ],
      }),
    );
    expect(r).toMatchObject({
      authorName: '晃晃主理人',
      authorAvatarUrl: 'https://a/h.png',
      tags: ['拍照', '美食', '景点'],
      distanceLabel: '3.3km',
      memberAvatarUrls: ['https://a/1.png'],
      priceLabel: '¥88/人',
    });
    expect(miniRoute(route({})).authorName).toBe('路线发起人');
    expect(miniRoute(route({})).priceLabel).toBeNull();
    expect(routePriceLabel({ min: 0, max: 0 })).toBe('免费');
    expect(routePriceLabel({ min: 1050, max: 2000 })).toBe('¥10.50–20/人');
    expect(routePriceLabel({ min: 30, max: 10 })).toBeNull();
  });
});
