import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { XhThemeProvider, getXhTheme } from '../src/theme';
import type { ColorScheme } from '../src/theme';
import { RouteDetailPage } from '../src/pages/route/RouteDetailPage';
import { RoutePublishPage } from '../src/pages/routeManage/RoutePublishPage';
import {
  RouteApplicationsPage,
  RouteMembersPage,
} from '../src/pages/routeManage/RouteManagePages';
import { ShopDetailPage } from '../src/pages/details/ShopDetailPage';
import {
  CurationPage,
  CurationsPage,
  SpotDetailPage,
  SpotsPage,
} from '../src/pages/details/PlacePages';
import { pages } from '../src/pages/registry';
import { fakeEvents, fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText, byTestId, flatStyle, pressable } from './helpers';

beforeEach(resetFakeHost);
const mountedTrees = new Set<ReactTestRenderer.ReactTestRenderer>();
afterEach(async () => {
  await act(async () => {
    for (const tree of mountedTrees) {
      tree.unmount();
    }
  });
  mountedTrees.clear();
});

const mounted = new Set<ReactTestRenderer.ReactTestRenderer>();
async function unmount(tree: ReactTestRenderer.ReactTestRenderer) {
  await act(async () => tree.unmount());
  mounted.delete(tree);
}
afterEach(async () => {
  for (const tree of mounted) {
    await unmount(tree);
  }
});

const flush = () =>
  act(async () => {
    for (let i = 0; i < 4; i++) {
      await new Promise<void>(r => setTimeout(r, 0));
    }
  });

async function render(el: React.ReactElement, scheme?: ColorScheme) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(
      <XhThemeProvider scheme={scheme}>{el}</XhThemeProvider>,
    );
    mounted.add(tree);
  });
  mountedTrees.add(tree);
  await flush();
  return tree;
}

const json = (o: unknown) => ({ status: 200, body: JSON.stringify(o) });
const set = (key: string, o: unknown) => fakeState.responses.set(key, json(o));
const press = async (t: ReactTestRenderer.ReactTestRenderer, id: string) => {
  // 设计库的 Touch 会调 event.stopPropagation(),给一个假事件
  await act(async () =>
    pressable(t.root, id).props.onPress({ stopPropagation: () => {} }),
  );
  await flush();
};
const typeIn = async (
  t: ReactTestRenderer.ReactTestRenderer,
  id: string,
  text: string,
) => {
  await act(async () =>
    t.root
      .findAll(
        n =>
          n.props.testID === id && typeof n.props.onChangeText === 'function',
      )[0]!
      .props.onChangeText(text),
  );
};
const requests = (method?: string) =>
  fakeState.calls.filter(
    c => c[0] === 'request' && (method == null || c[1] === method),
  );
const toasts = () =>
  fakeState.calls.filter(c => c[0] === 'toast').map(c => c[1]);

const ROUTE = {
  id: 'r1',
  ownerId: 'owner',
  title: '江城一日',
  cityName: '武汉',
  date: '2026-11-08',
  status: 'PUBLISHED',
  recruitmentStatus: 'OPEN',
  maxParticipants: 6,
  memberCount: 2,
  requiresApproval: true,
  description: '吃热干面,看长江',
  requirements: '自带水杯',
  meeting: { name: '江汉路' },
  nodes: [
    {
      sortOrder: 1,
      title: '江汉路',
      type: 'SHOP',
      lat: 30.58,
      lng: 114.29,
      durationMin: 40,
    },
    {
      sortOrder: 2,
      title: '黄鹤楼',
      type: 'SCENIC',
      transportMode: 'walk',
      transportMin: 12,
    },
  ],
};

function routeDetail(
  viewer: unknown,
  route: object = ROUTE,
  planning: object | null = null,
) {
  set('GET /v1/routes/r1', {
    route,
    viewer,
    summary: { durationMin: 150, distanceKm: 3.2, nodeCount: 2 },
    planning,
  });
  set('GET /v1/favorites/status?targets=ROUTE%3Ar1', { 'ROUTE:r1': false });
  set('GET /v1/routes/r1/map', {
    points: [{ sortOrder: 1, title: '江汉路', lat: 30.58, lng: 114.29 }],
  });
  set('GET /v1/social/users/owner', {
    accountId: 'owner',
    displayName: '老王',
    level: 3,
    tags: ['爱吃'],
    featuredBadges: [
      { code: 'DINING_RADAR', name: '美食雷达', iconKey: 'x', level: 2 },
    ],
  });
}

describe('路线详情(XhRouteDetail)', () => {
  it('路人:提示条、概览、地图卡、发起人、介绍、时间线、参与要求、报名', async () => {
    routeDetail({ actions: ['apply'] });
    fakeState.responses.set('IMAGE /v1/routes/r1/map/image?w=690&h=360', {
      status: 200,
      body: 'data:image/png;base64,AAAA',
    });
    fakeState.handlers.set('POST /v1/routes/r1/applications', () =>
      json({ id: 'a1' }),
    );
    const t = await render(<RouteDetailPage id="r1" />);
    const s = allText(t.root);
    for (const w of [
      '路线详情',
      '江城一日',
      '武汉',
      '招募中',
      '出发时间',
      '人均费用',
      '价格待确认',
      '老王',
      'L3',
      '查看主页',
      '路线介绍',
      '吃热干面,看长江',
      '行程安排',
      '2 个路线节点',
      '全程距离：3.2km（2小时30分）',
      '起点',
      '第 1 站',
      '终点',
      '江汉路',
      '停留40分钟',
      '步行 约12分钟',
      '同行要求',
      '报名前请确认',
      '6人同行',
      '需发起人审核',
      '已报 2/6',
      '自带水杯',
      '报名参加',
    ]) {
      expect(s).toContain(w);
    }
    // 发起人等级和个人主页同一枚徽章
    expect(byTestId(t.root, 'profile-level-badge')).toBeTruthy();
    expect(s).not.toContain('Lv.3');
    // 发起人佩戴的勋章跟在等级后面
    expect(byTestId(t.root, 'me-medal-DINING_RADAR')).toBeTruthy();
    // 「更多」里只有举报
    await press(t, 'route-more');
    expect(allText(t.root)).toContain('举报');
    expect(allText(t.root)).not.toContain('取消招募');

    // 点发起人进主页
    await press(t, 'route-host');
    expect(fakeState.calls).toContainEqual(['openPage', 'user|owner']);

    // 报名:留言 → 提交,带幂等键,成功后重取详情
    await press(t, 'route-primary');
    await typeIn(t, 'apply-dialog-input', ' 带我一个 ');
    await press(t, 'apply-dialog-confirm');
    const apply = requests('POST').find(
      c => c[2] === '/v1/routes/r1/applications',
    )!;
    expect(apply[3]).toBe('{"message":"带我一个"}');
    expect(JSON.parse(apply[4] as string)['Idempotency-Key']).toMatch(
      /^[0-9a-f-]{36}$/,
    );
    expect(toasts()).toContain('报名已提交');
    expect(requests('GET').filter(c => c[2] === '/v1/routes/r1').length).toBe(
      2,
    );
  });

  it('有价格:费用块与「¥88 报名」;路线标签替代城市日期;没价格不画费用块', async () => {
    routeDetail(
      { actions: ['apply'] },
      {
        ...ROUTE,
        routeTags: ['拍照', '美食'],
        displayPrice: { minAmountCents: 8800, maxAmountCents: 8800 },
      },
    );
    const t = await render(<RouteDetailPage id="r1" />);
    const s = allText(t.root);
    for (const w of ['费用说明', '¥88/人', '¥88 报名', '拍照', '美食']) {
      expect(s).toContain(w);
    }
    expect(s).not.toContain('报名参加');
    expect(s).not.toContain('安排依据');
    await unmount(t);
    routeDetail({ actions: ['apply'] });
    const t2 = await render(<RouteDetailPage id="r1" />);
    expect(
      t2.root.findAll(n => n.props.testID === 'route-price-note'),
    ).toHaveLength(0);
    expect(allText(t2.root)).toContain('价格待确认');
    await unmount(t2);
  });

  it('发起人看得到安排依据(原话、人数、时间、预算、默认值)', async () => {
    routeDetail({ actions: ['manage'], myRole: 'OWNER' }, ROUTE, {
      userWords: '周末想拍照',
      partySize: 3,
      timeWindow: '09:00-16:00',
      budgetYuan: 200,
      defaults: ['交通按步行'],
    });
    const t = await render(<RouteDetailPage id="r1" />);
    const s = allText(t.root);
    for (const w of [
      '安排依据',
      '周末想拍照',
      '3人',
      '09:00-16:00',
      '每人约¥200',
      '交通按步行',
    ]) {
      expect(s).toContain(w);
    }
    await unmount(t);
  });

  it('发起人:报名管理、更多里成员和取消招募(带原因)', async () => {
    routeDetail({
      actions: ['manage_applications', 'cancel'],
      myRole: 'OWNER',
    });
    fakeState.session = { ...fakeState.session, accountId: 'owner' };
    fakeState.handlers.set('POST /v1/routes/r1/cancel', () => json({}));
    const t = await render(<RouteDetailPage id="r1" />);
    expect(allText(t.root)).toContain('报名管理');
    await press(t, 'route-primary');
    expect(fakeState.calls).toContainEqual(['openPage', 'rapps|r1']);
    await press(t, 'route-more');
    const sheet = allText(t.root);
    expect(sheet).toContain('成员');
    expect(sheet).toContain('取消招募');
    expect(sheet).not.toContain('举报');
    await press(t, 'action-sheet-0');
    expect(fakeState.calls).toContainEqual(['openPage', 'rmembers|r1']);
    await press(t, 'route-more');
    await press(t, 'action-sheet-1');
    expect(allText(t.root)).toContain(
      '取消后路线不再招募，已加入的成员和待审核的报名都会收到通知，不能恢复。',
    );
    await typeIn(t, 'cancel-dialog-input', '下雨了');
    await press(t, 'cancel-dialog-confirm');
    const c = requests('POST').find(x => x[2] === '/v1/routes/r1/cancel')!;
    expect(c[3]).toBe('{"reason":"下雨了"}');
    expect(toasts()).toContain('已取消招募');
  });

  it('本人草稿:提示、发布回对话直接发出、删除后退回;草稿没有收藏心', async () => {
    routeDetail(
      { actions: ['publish', 'delete'], myRole: 'OWNER' },
      { ...ROUTE, status: 'DRAFT' },
    );
    fakeState.handlers.set('DELETE /v1/routes/r1', () => ({
      status: 204,
      body: '',
    }));
    const t = await render(<RouteDetailPage id="r1" />);
    const s = allText(t.root);
    expect(s).toContain('这是还没发布的草稿，只有你自己看得到');
    expect(s).toContain('发布到闲晃找搭子');
    expect(s).toContain('删除');
    // 草稿不放格子,只有其他要求的原话(同 Compose)
    expect(s).not.toContain('需发起人审核');
    expect(s).toContain('自带水杯');
    expect(t.root.findAll(n => n.props.testID === 'detail-favorite')).toEqual(
      [],
    );
    // 发布不进发布页:回对话替用户直接发一句(带路线编号),由晃儿发布
    await press(t, 'route-primary');
    expect(fakeState.calls).toContainEqual([
      'sendToHuanger',
      '把路线「江城一日」发布到闲晃找搭子（路线编号 r1）',
    ]);
    expect(fakeState.calls).not.toContainEqual(['openPage', 'rpublish|r1']);
    await press(t, 'route-delete');
    expect(allText(t.root)).toContain(
      '删除后找不回来，需要时可以再让晃儿规划一条。',
    );
    await press(t, 'delete-dialog-confirm');
    expect(toasts()).toContain('草稿已删除');
    expect(fakeState.calls).toContainEqual(['goBack']);
  });

  it('成员退出、撤回报名;失败时提示后端的话', async () => {
    routeDetail({
      actions: ['withdraw'],
      myApplication: { id: 'a9', status: 'PENDING' },
    });
    fakeState.handlers.set('POST /v1/routes/applications/a9/withdraw', () => ({
      status: 409,
      body: '{"error":{"code":"CONFLICT","message":"已经开始了，不能撤回"}}',
    }));
    const t = await render(<RouteDetailPage id="r1" />);
    expect(allText(t.root)).toContain('你已申请参加，等待发起人同意');
    expect(allText(t.root)).toContain('撤回报名');
    await press(t, 'route-primary');
    await press(t, 'withdraw-dialog-confirm');
    expect(toasts()).toContain('已经开始了，不能撤回');
  });

  it('举报:选理由才能提交,带补充说明', async () => {
    routeDetail({ actions: [] });
    fakeState.handlers.set('POST /reports', () => json({}));
    const t = await render(<RouteDetailPage id="r1" />);
    expect(t.root.findAll(n => n.props.testID === 'route-actions')).toEqual([]);
    await press(t, 'route-more');
    await press(t, 'action-sheet-0');
    expect(
      byTestId(t.root, 'report-submit').props.accessibilityState,
    ).toMatchObject({ disabled: true });
    await press(t, 'report-FRAUD');
    await typeIn(t, 'report-description', ' 骗钱 ');
    await press(t, 'report-submit');
    const r = requests('POST').find(x => x[2] === '/reports')!;
    expect(JSON.parse(r[3] as string)).toEqual({
      targetType: 'ROUTE',
      targetId: 'r1',
      reason: 'FRAUD',
      description: '骗钱',
    });
    expect(toasts()).toContain('举报已提交，我们会尽快处理');
  });

  it('地图:详情页上就是能拖的高德地图,点景点进详情,点店铺弹站点详情卡,不开全屏页', async () => {
    routeDetail(
      { actions: [] },
      {
        ...ROUTE,
        nodes: ROUTE.nodes.map(n => ({ ...n, placeId: `p${n.sortOrder}` })),
      },
    );
    set('GET /v1/routes/r1/map', {
      points: [
        { sortOrder: 1, title: '江汉路', lat: 30.58, lng: 114.29 },
        { sortOrder: 2, title: '黄鹤楼', lat: 30.55, lng: 114.3 },
      ],
      path: [
        [114.29, 30.58],
        [114.3, 30.55],
      ],
      legs: [
        {
          fromSortOrder: 1,
          toSortOrder: 2,
          source: 'amap_transit',
          mode: 'transit',
          path: [
            [114.29, 30.58],
            [114.3, 30.55],
          ],
          sections: [
            {
              vehicle: 'walk',
              line: null,
              path: [
                [114.29, 30.58],
                [114.292, 30.57],
              ],
            },
            {
              vehicle: 'subway',
              line: '地铁2号线',
              path: [
                [114.292, 30.57],
                [114.3, 30.55],
              ],
            },
          ],
        },
      ],
    });
    const t = await render(<RouteDetailPage id="r1" />);
    const map = byTestId(t.root, 'route-amap');
    const scene = JSON.parse(map.props.scene);
    expect(scene.points.map((p: { role: string }) => p.role)).toEqual([
      'start',
      'end',
    ]);
    expect(scene.lines.map((l: { mode: string }) => l.mode)).toEqual([
      'walking',
      'subway',
    ]);
    // 同小程序 <map enable-scroll enable-zoom>:能拖能缩放;图例按小程序顺序
    expect(map.props.interactive).toBe(true);
    expect(allText(byTestId(t.root, 'route-map-legend'))).toEqual(
      expect.stringContaining('轨道交通'),
    );
    // 不再取静态图
    expect(
      requests('IMAGE').filter(x => String(x[2]).includes('/map/image')),
    ).toEqual([]);
    expect(t.root.findAll(n => n.props.testID === 'route-map-window')).toEqual(
      [],
    );
    // 景点:直接进景点详情
    await act(async () =>
      map.props.onMarkerPress({ nativeEvent: { index: 1 } }),
    );
    expect(fakeState.calls).toContainEqual(['openPage', 'spot|Scenic|p2']);
    // 店铺:不跳店铺页,当前页弹站点详情卡(居中对话框)
    await act(async () =>
      map.props.onMarkerPress({ nativeEvent: { index: 0 } }),
    );
    expect(fakeState.calls).not.toContainEqual(['openPage', 'shop|p1']);
    const card = allText(byTestId(t.root, 'route-stop-dialog'));
    expect(card).toContain('商店站点');
    expect(card).toContain('江汉路');
    expect(card).toContain('约 40 分钟');
    await press(t, 'route-stop-sheet-close');
    expect(t.root.findAll(n => n.props.testID === 'route-stop-dialog')).toEqual(
      [],
    );
  });

  it('内容面板:默认收起只露标题和发起人卡,底栏藏起来;点把手展开、再点收起', async () => {
    routeDetail({ actions: ['apply'] });
    set('GET /v1/routes/r1/map', {
      points: [
        { sortOrder: 1, title: '江汉路', lat: 30.58, lng: 114.29 },
        { sortOrder: 2, title: '黄鹤楼', lat: 30.55, lng: 114.3 },
      ],
      path: [],
      legs: [],
    });
    const t = await render(<RouteDetailPage id="r1" />);
    const layout = (id: string, l: object) =>
      act(async () =>
        byTestId(t.root, id).props.onLayout({ nativeEvent: { layout: l } }),
      );
    await layout('route-detail-body', { x: 0, y: 0, width: 375, height: 812 });
    await layout('route-sheet-header', { x: 0, y: 0, width: 375, height: 110 });
    await layout('route-sheet-peek', { x: 0, y: 0, width: 343, height: 150 });
    const handle = () => byTestId(t.root, 'route-sheet-handle');
    expect(handle().props.accessibilityState).toEqual({ expanded: false });
    expect(t.root.findAll(n => n.props.testID === 'route-actions')).toEqual([]);
    expect(byTestId(t.root, 'route-detail-scroll').props.scrollEnabled).toBe(
      false,
    );
    await press(t, 'route-sheet-handle');
    expect(handle().props.accessibilityState).toEqual({ expanded: true });
    expect(byTestId(t.root, 'route-primary')).toBeTruthy();
    expect(byTestId(t.root, 'route-detail-scroll').props.scrollEnabled).toBe(
      true,
    );
    await press(t, 'route-sheet-handle');
    expect(handle().props.accessibilityState).toEqual({ expanded: false });
  });

  it('地图:原生地图起不来时退回静态图;取失败显示占位和重试', async () => {
    routeDetail({ actions: [] });
    let n = 0;
    fakeState.handlers.set('IMAGE /v1/routes/r1/map/image?w=690&h=360', () =>
      ++n === 1
        ? { status: 503, body: '' }
        : { status: 200, body: 'data:image/png;base64,AAAA' },
    );
    const t = await render(<RouteDetailPage id="r1" />);
    await act(async () =>
      byTestId(t.root, 'route-amap').props.onMapError({
        nativeEvent: { message: 'no key' },
      }),
    );
    // 卡片拿到尺寸后才取图
    await act(async () =>
      byTestId(t.root, 'route-map').props.onLayout({
        nativeEvent: { layout: { width: 345, height: 180 } },
      }),
    );
    await flush();
    expect(allText(t.root)).toContain('地图暂时加载不出来');
    await press(t, 'route-map-retry');
    expect(
      t.root.findAll(x => x.props.testID === 'route-map-image').length,
    ).toBeGreaterThan(0);
  });

  it('取详情失败:Compose 同款错误文案,重新加载', async () => {
    fakeState.responses.set('GET /v1/routes/r1', { status: 0, body: '' });
    const t = await render(<RouteDetailPage id="r1" />);
    expect(allText(t.root)).toContain('网络不通，请检查网络后重试');
  });

  it('成员:私信发起人进私信,集合说明能看不能改;已转账退出先提醒', async () => {
    routeDetail(
      {
        actions: ['leave', 'message_owner'],
        myRole: 'MEMBER',
        leaveWarning: '你已转账，退出前请先和发起人说一声',
      },
      { ...ROUTE, meetingNote: '江汉路 C 口见' },
    );
    fakeState.handlers.set('POST /v1/routes/r1/leave', () => json({}));
    const t = await render(<RouteDetailPage id="r1" />);
    expect(allText(t.root)).toContain('集合说明');
    expect(allText(t.root)).toContain('江汉路 C 口见');
    expect(
      t.root.findAll(n => n.props.testID === 'route-meeting-note-edit'),
    ).toEqual([]);
    await press(t, 'route-message-owner');
    expect(fakeState.calls).toContainEqual(['openPage', 'direct|owner']);
    // 「更多」里也有
    await press(t, 'route-more');
    expect(allText(t.root)).toContain('私信发起人');
    // 退出:有 leaveWarning 先弹提醒,「仍要退出」再确认
    await press(t, 'route-primary');
    expect(allText(t.root)).toContain('你已转账，退出前请先和发起人说一声');
    await press(t, 'leave-warning-dialog-confirm');
    await press(t, 'leave-dialog-confirm');
    expect(requests('POST').some(c => c[2] === '/v1/routes/r1/leave')).toBe(
      true,
    );
  });

  it('没有 message_owner 就没有私信发起人', async () => {
    routeDetail({ actions: ['apply'] });
    const t = await render(<RouteDetailPage id="r1" />);
    expect(
      t.root.findAll(n => n.props.testID === 'route-message-owner'),
    ).toEqual([]);
    expect(allText(t.root)).not.toContain('私信发起人');
    // 路人看不到集合说明(公开接口本来也是 null)
    expect(
      t.root.findAll(n => n.props.testID === 'route-meeting-note'),
    ).toEqual([]);
  });

  it('发起人改集合说明:PUT meeting-note 后重取', async () => {
    routeDetail(
      {
        actions: ['manage_applications', 'edit_meeting_note'],
        myRole: 'OWNER',
      },
      { ...ROUTE, meetingNote: null },
    );
    fakeState.session = { ...fakeState.session, accountId: 'owner' };
    fakeState.handlers.set('PUT /v1/routes/r1/meeting-note', () => json({}));
    const t = await render(<RouteDetailPage id="r1" />);
    expect(allText(t.root)).toContain('写集合说明');
    await press(t, 'route-meeting-note-edit');
    await typeIn(t, 'meeting-note-dialog-input', ' 地铁口见 ');
    await press(t, 'meeting-note-dialog-confirm');
    const put = requests('PUT').find(
      c => c[2] === '/v1/routes/r1/meeting-note',
    )!;
    expect(JSON.parse(put[3] as string)).toEqual({ meetingNote: '地铁口见' });
    expect(toasts()).toContain('集合说明已保存');
  });

  it('自定义地点、库内店铺点了都弹站点详情卡,不跳店铺页;已结束', async () => {
    routeDetail(
      { actions: [] },
      {
        ...ROUTE,
        status: 'FINISHED',
        recruitmentStatus: null,
        nodes: [
          {
            sortOrder: 1,
            title: '老王家小馆',
            type: 'CUSTOM',
            placeId: null,
            address: '江岸区胜利街 12 号',
          },
          { sortOrder: 2, title: '江汉路', type: 'SHOP', placeId: 's9' },
        ],
      },
    );
    const t = await render(<RouteDetailPage id="r1" />);
    const s = allText(t.root);
    expect(s).toContain('已结束');
    expect(s).toContain('老王家小馆');
    expect(s).toContain('江岸区胜利街 12 号');
    // 自定义地点:底部弹层,带地址
    await press(t, 'route-stop-open-1');
    const sheet = allText(byTestId(t.root, 'route-stop-sheet'));
    expect(sheet).toContain('自定义地点');
    expect(sheet).toContain('江岸区胜利街 12 号');
    expect(sheet).toContain('待确认');
    await press(t, 'route-stop-sheet-backdrop');
    // 库内店铺:居中对话框,不进店铺页
    await press(t, 'route-stop-open-2');
    expect(allText(byTestId(t.root, 'route-stop-dialog'))).toContain(
      '商店站点',
    );
    expect(fakeState.calls).not.toContainEqual(['openPage', 'shop|s9']);
  });

  it('代买拼单:金额、进度、状态、规则,到店各自付;成员点我已转账', async () => {
    fakeState.session = { ...fakeState.session, accountId: 'u2' };
    routeDetail(
      {
        actions: ['leave', 'claim_transfer', 'message_owner'],
        myRole: 'MEMBER',
      },
      {
        ...ROUTE,
        costMode: 'ORGANIZER_PAYS',
        pricePerPersonCents: 4550,
        splitStatus: 'FORMED',
        memberCount: 6,
        nodes: [
          { ...ROUTE.nodes[0], prepaid: true },
          { ...ROUTE.nodes[1], prepaid: false },
        ],
      },
    );
    set('GET /v1/routes/r1/split', {
      costMode: 'ORGANIZER_PAYS',
      splitStatus: 'FORMED',
      settlements: [{ accountId: 'u2', amountCents: 4550, status: 'PENDING' }],
    });
    fakeState.handlers.set('POST /v1/routes/r1/settlement/claim', () =>
      json({}),
    );
    const t = await render(<RouteDetailPage id="r1" />);
    const s = allText(t.root);
    for (const w of [
      '代买拼单',
      '拼单 ¥45.5/人',
      '成团进度 6/6',
      '已成团',
      '必须满员才成团',
      '发起人代买',
      '到店各自付',
    ]) {
      expect(s).toContain(w);
    }
    expect(byTestId(t.root, 'route-my-transfer')).toBeTruthy();
    await press(t, 'route-claim-transfer');
    expect(allText(t.root)).toContain('¥45.5');
    await press(t, 'claim-dialog-confirm');
    expect(
      requests('POST').some(c => c[2] === '/v1/routes/r1/settlement/claim'),
    ).toBe(true);
    expect(toasts()).toContain('已告诉发起人你转账了');
  });

  it('点站点团购不跳美团:回对话让晃儿下单', async () => {
    routeDetail(
      { actions: ['apply'] },
      {
        ...ROUTE,
        nodes: [
          {
            sortOrder: 1,
            title: '江汉路小馆',
            type: 'SHOP',
            placeId: 's1',
            deal: {
              id: 'd1',
              title: '双人套餐',
              price: 88,
              pageTarget: {
                page: 'x',
                params: { webUrl: 'https://m.meituan.com/x' },
              },
            },
          },
        ],
      },
    );
    const t = await render(<RouteDetailPage id="r1" />);
    await press(t, 'route-stop-deal-1');
    expect(fakeState.calls).toContainEqual([
      'sendToHuanger',
      '帮我按路线下单：路线「江城一日」（路线编号 r1）第 1 站「江汉路小馆」的团购「双人套餐」',
    ]);
    expect(fakeState.calls.some(c => c[0] === 'openExternal')).toBe(false);
  });

  it('各自付的路线没有拼单卡,也不写到店各自付', async () => {
    routeDetail({ actions: ['apply'] });
    const t = await render(<RouteDetailPage id="r1" />);
    expect(t.root.findAll(n => n.props.testID === 'route-split')).toEqual([]);
    expect(allText(t.root)).not.toContain('到店各自付');
    expect(requests('GET').some(c => c[2] === '/v1/routes/r1/split')).toBe(
      false,
    );
  });

  it.each(['light', 'dark'] as const)(
    '%s:页面底、卡片底跟着 scheme',
    async scheme => {
      routeDetail({ actions: ['apply'] });
      const t = await render(<RouteDetailPage id="r1" />, scheme);
      const c = getXhTheme(scheme).colors;
      expect(flatStyle(byTestId(t.root, 'route-detail')).backgroundColor).toBe(
        c.background.page,
      );
      expect(flatStyle(byTestId(t.root, 'route-info')).backgroundColor).toBe(
        c.surface.default,
      );
      // 设计稿底部主按钮:浅色 #FFDDC8 浅橙底,深色 #4B3329 深棕底
      expect(flatStyle(byTestId(t.root, 'route-primary')).backgroundColor).toBe(
        scheme === 'dark' ? '#4B3329' : '#FFDDC8',
      );
    },
  );

  it('宿主推深色后当场换', async () => {
    routeDetail({ actions: [] });
    const t = await render(<RouteDetailPage id="r1" />);
    await act(async () => fakeEvents.scheme.emit('dark'));
    expect(flatStyle(byTestId(t.root, 'route-detail')).backgroundColor).toBe(
      getXhTheme('dark').colors.background.page,
    );
  });
});

describe('发布路线(XhRoutePublish)', () => {
  beforeEach(() => {
    jest.useFakeTimers({
      now: Date.parse('2026-11-07T02:00:00Z'),
      doNotFake: ['setTimeout', 'nextTick', 'setImmediate'],
    });
  });
  afterEach(() => jest.useRealTimers());

  it('默认选第一个有坐标的站,发布带幂等键,成功提示并退回', async () => {
    set('GET /v1/routes/r1', { route: { ...ROUTE, status: 'DRAFT' } });
    const keys: string[] = [];
    fakeState.handlers.set('POST /v1/routes/r1/publish', () => {
      const last = fakeState.calls[fakeState.calls.length - 1]!;
      keys.push(JSON.parse(last[4] as string)['Idempotency-Key']);
      return keys.length === 1 ? { status: 0, body: '' } : json({ id: 'r1' });
    });
    const t = await render(<RoutePublishPage id="r1" />);
    const s = allText(t.root);
    expect(s).toContain('发布到今日路线');
    expect(s).toContain('发布到闲晃找搭子');
    // 只发到闲晃自己的今日路线,不提小红书、抖音等外部平台
    expect(s).not.toMatch(/小红书|抖音|分享/);
    expect(s).toContain('从路线站点里选');
    expect(s).toContain('1. 江汉路');
    expect(s).toContain('发现 › 今日路线');
    await press(t, 'publish-submit');
    expect(toasts()).toContain('网络不通，请检查网络后重试');
    await press(t, 'publish-submit');
    expect(keys.length).toBe(2);
    // 同一份内容重试用同一个幂等键
    expect(keys[0]).toBe(keys[1]);
    const body = JSON.parse(
      requests('POST').filter(
        c => c[2] === '/v1/routes/r1/publish',
      )[1]![3] as string,
    );
    expect(body).toEqual({
      maxParticipants: 6,
      meetingPlace: { name: '江汉路', location: { lat: 30.58, lng: 114.29 } },
      meetingAt: '2026-11-08T09:00:00+08:00',
      applyDeadlineAt: '2026-11-08T07:00:00+08:00',
      requirements: '自带水杯',
      requiresApproval: true,
    });
    expect(toasts()).toContain('已发布到今日路线，开始招募');
    expect(fakeState.calls).toContainEqual(['goBack']);
  });

  it('集合说明与代买拼单:勾代买的站、默认金额、规则说明,发布带上', async () => {
    set('GET /v1/routes/r1', {
      route: { ...ROUTE, status: 'DRAFT', costMode: 'ORGANIZER_PAYS' },
    });
    set('GET /v1/routes/r1/orders', { items: [], totalPaidCents: 27000 });
    fakeState.handlers.set('POST /v1/routes/r1/publish', () =>
      json({ id: 'r1' }),
    );
    const t = await render(<RoutePublishPage id="r1" />);
    await typeIn(t, 'publish-note', ' C 口见 ');
    await press(t, 'publish-cost-organizer');
    const s = allText(t.root);
    expect(s).toContain('必须满员才成团');
    expect(s).toContain('到店各自付');
    // 默认 = 已付合计 ÷ 满员人数
    expect(s).toContain('¥270 ÷ 6 人 = ¥45');
    // 没勾代买的站不让发
    await press(t, 'publish-submit');
    expect(toasts()).toContain('选「发起人代买」时，至少勾一个代买的站');
    await press(t, 'publish-prepaid-2');
    await typeIn(t, 'publish-price', '45.5');
    await press(t, 'publish-submit');
    const body = JSON.parse(
      requests('POST').find(
        c => c[2] === '/v1/routes/r1/publish',
      )![3] as string,
    );
    expect(body).toMatchObject({
      meetingNote: 'C 口见',
      costMode: 'ORGANIZER_PAYS',
      prepaidStops: [2],
      pricePerPersonCents: 4550,
    });
  });

  it('各自付:不带拼单字段', async () => {
    set('GET /v1/routes/r1', { route: { ...ROUTE, status: 'DRAFT' } });
    fakeState.handlers.set('POST /v1/routes/r1/publish', () =>
      json({ id: 'r1' }),
    );
    const t = await render(<RoutePublishPage id="r1" />);
    expect(t.root.findAll(n => n.props.testID === 'publish-split')).toEqual([]);
    // 人数用设计库步进器(2–6):6 已到顶,减一变 5
    const step = (label: string) =>
      act(async () =>
        byTestId(t.root, 'publish-max')
          .findAll(
            n =>
              n.props.accessibilityLabel === label &&
              typeof n.props.onPress === 'function',
          )[0]!
          .props.onPress({ stopPropagation: () => {} }),
      );
    await step('增加人数');
    await step('减少人数');
    await press(t, 'publish-submit');
    const body = JSON.parse(
      requests('POST').find(
        c => c[2] === '/v1/routes/r1/publish',
      )![3] as string,
    );
    expect(body.costMode).toBeUndefined();
    expect(body.prepaidStops).toBeUndefined();
    expect(body.maxParticipants).toBe(5);
  });

  it('手填地点先查坐标,查不到提示;改了内容换新幂等键', async () => {
    set('GET /v1/routes/r1', { route: { ...ROUTE, status: 'DRAFT' } });
    set('POST /v1/tools/biz_geocode', { data: { items: [] } });
    const t = await render(<RoutePublishPage id="r1" />);
    await typeIn(t, 'publish-place', '汉口站');
    await press(t, 'publish-submit');
    const geo = requests('POST').find(c => c[2] === '/v1/tools/biz_geocode')!;
    expect(JSON.parse(geo[3] as string)).toEqual({
      address: '汉口站',
      city: '武汉',
    });
    expect(JSON.parse(geo[4] as string)).toEqual({ 'X-Invoke-Mode': 'chat' });
    expect(toasts()).toContain('没找到「汉口站」的位置，换个更具体的名字试试');
  });
});

describe('报名管理与成员', () => {
  it('审核概览、全部 / 待审核 / 已处理筛选;通过、拒绝后就地改状态', async () => {
    set('GET /v1/routes/r1/applications?limit=50', {
      items: [
        {
          id: 'a1',
          applicantId: 'u1',
          applicantName: '小明',
          applicantAvatarUrl: 'https://cdn.test/a/u1.png',
          status: 'PENDING',
          message: '带我',
        },
        {
          id: 'a2',
          applicantId: 'u2',
          applicantName: '小红',
          status: 'PENDING',
        },
        {
          id: 'a3',
          applicantId: 'u3',
          applicantName: '老李',
          status: 'APPROVED',
        },
      ],
    });
    fakeState.handlers.set('POST /v1/routes/applications/a1/approve', () =>
      json({}),
    );
    fakeState.handlers.set('POST /v1/routes/applications/a2/reject', () =>
      json({}),
    );
    const t = await render(<RouteApplicationsPage id="r1" />);
    const s = allText(t.root);
    expect(s).toContain('报名管理');
    expect(s).toContain('审核概览');
    expect(s).toContain('条申请待审核');
    expect(s).toContain('优先处理');
    expect(s).toContain('同行申请人');
    expect(s).toContain('申请留言');
    expect(s).toContain('带我');
    expect(s).toContain('申请人暂未留言。');
    expect(
      t.root.findAll(n => n.props.source?.uri === 'https://cdn.test/a/u1.png')
        .length,
    ).toBeGreaterThan(0);
    await press(t, 'applications-tabs-Processed');
    expect(allText(t.root)).toContain('老李');
    expect(allText(t.root)).not.toContain('小明');
    await press(t, 'applications-tabs-Pending');
    expect(allText(t.root)).not.toContain('老李');
    await press(t, 'application-approve-a1');
    expect(toasts()).toContain('已通过「小明」');
    expect(allText(t.root)).not.toContain('小明');
    await press(t, 'application-reject-a2');
    expect(allText(t.root)).toContain('拒绝「小红」的报名？');
    await press(t, 'reject-dialog-confirm');
    const rej = requests('POST').find(
      c => c[2] === '/v1/routes/applications/a2/reject',
    )!;
    expect(rej[3]).toBe('{}');
    expect(toasts()).toContain('已拒绝「小红」');
    expect(allText(t.root)).toContain('当前筛选下暂无申请');
    expect(allText(t.root)).toContain('全部处理');
    await press(t, 'applications-show-all');
    const all = allText(t.root);
    expect(all).toContain('小明');
    expect(all).toContain('已通过');
    expect(all).toContain('未通过');
    await press(t, 'applications-members');
    expect(fakeState.calls).toContainEqual(['openPage', 'rmembers|r1']);
  });

  it('成员:我是发起人时能移出别人', async () => {
    fakeState.session = { ...fakeState.session, accountId: 'me-id' };
    set('GET /v1/routes/r1/members', [
      { accountId: 'me-id', displayName: '我', role: 'OWNER' },
      {
        accountId: 'u2',
        displayName: '小红',
        role: 'MEMBER',
        joinedAt: '2026-11-07T01:30:00Z',
      },
    ]);
    fakeState.handlers.set('DELETE /v1/routes/r1/members/u2', () => ({
      status: 204,
      body: '',
    }));
    const t = await render(<RouteMembersPage id="r1" />);
    const s = allText(t.root);
    expect(s).toContain('发起人');
    expect(s).toContain('11月7日 09:30 加入');
    expect(
      t.root.findAll(n => n.props.testID === 'member-remove-me-id'),
    ).toEqual([]);
    await press(t, 'member-remove-u2');
    expect(allText(t.root)).toContain(
      '移出后对方不再是这条路线的成员，名额会空出来。',
    );
    await press(t, 'remove-dialog-confirm');
    expect(toasts()).toContain('已移出「小红」');
    expect(allText(t.root)).not.toContain('小红');
  });

  it('成员:每人旁边私信(自己没有),进私信页', async () => {
    fakeState.session = { ...fakeState.session, accountId: 'u2' };
    set('GET /v1/routes/r1/members', [
      { accountId: 'o', displayName: '老王', role: 'OWNER' },
      { accountId: 'u2', displayName: '我', role: 'MEMBER' },
    ]);
    const t = await render(<RouteMembersPage id="r1" />);
    expect(t.root.findAll(n => n.props.testID === 'member-message-u2')).toEqual(
      [],
    );
    await press(t, 'member-message-o');
    expect(fakeState.calls).toContainEqual(['openPage', 'direct|o']);
  });

  it('收款页签:代买路线才有;确认收到、改每人金额', async () => {
    fakeState.session = { ...fakeState.session, accountId: 'owner' };
    set('GET /v1/routes/r1', {
      route: {
        ...ROUTE,
        costMode: 'ORGANIZER_PAYS',
        pricePerPersonCents: 4500,
        splitStatus: 'FORMED',
      },
      viewer: {
        actions: ['manage_applications', 'confirm_transfer', 'edit_price'],
        myRole: 'OWNER',
      },
    });
    set('GET /v1/routes/r1/applications?limit=50', {
      items: [],
    });
    const split = {
      costMode: 'ORGANIZER_PAYS',
      splitStatus: 'FORMED',
      maxParticipants: 6,
      memberCount: 6,
      pricePerPersonCents: 4500,
      totalPaidCents: 27000,
      orders: [
        {
          orderNo: 'o1',
          dealName: '双人套餐',
          quantity: 3,
          paidCents: 27000,
          status: 'PAID',
        },
      ],
      settlements: [
        {
          accountId: 'u2',
          displayName: '小红',
          amountCents: 4500,
          status: 'CLAIMED',
        },
      ],
    };
    set('GET /v1/routes/r1/split', split);
    fakeState.handlers.set('POST /v1/routes/r1/settlement/u2/confirm', () =>
      json({}),
    );
    fakeState.handlers.set('PUT /v1/routes/r1/price', () => json({}));
    const t = await render(<RouteApplicationsPage id="r1" />);
    await press(t, 'applications-tabs-Payments');
    const s = allText(t.root);
    expect(s).toContain('双人套餐 × 3');
    expect(s).toContain('小红');
    await press(t, 'settlement-confirm-u2');
    expect(toasts()).toContain('已确认收到「小红」的转账');
    await press(t, 'payments-edit-price');
    await typeIn(t, 'price-dialog-input', '4x');
    await press(t, 'price-dialog-confirm');
    expect(toasts()).toContain('金额要填数字，最多两位小数');
    await press(t, 'payments-edit-price');
    await typeIn(t, 'price-dialog-input', '50');
    await press(t, 'price-dialog-confirm');
    const put = requests('PUT').find(c => c[2] === '/v1/routes/r1/price')!;
    expect(JSON.parse(put[3] as string)).toEqual({ pricePerPersonCents: 5000 });
  });

  it('各自付路线没有收款页签', async () => {
    set('GET /v1/routes/r1', {
      route: ROUTE,
      viewer: { actions: ['manage_applications'], myRole: 'OWNER' },
    });
    set('GET /v1/routes/r1/applications?limit=50', {
      items: [],
    });
    const t = await render(<RouteApplicationsPage id="r1" />);
    expect(
      t.root.findAll(n => n.props.testID === 'applications-tabs-Payments'),
    ).toEqual([]);
  });

  it('成员:不是发起人没有移出', async () => {
    set('GET /v1/routes/r1/members', [
      { accountId: 'o', displayName: '老王', role: 'OWNER' },
      { accountId: 'u2', displayName: '小红', role: 'MEMBER' },
    ]);
    const t = await render(<RouteMembersPage id="r1" />);
    expect(t.root.findAll(n => n.props.testID === 'member-remove-u2')).toEqual(
      [],
    );
    expect(allText(t.root)).toContain('成员');
  });
});

describe('店铺、景区酒店、精选', () => {
  it('店铺详情:标题块、精选、无画像、团购去美团、分店进分店、收藏', async () => {
    set('GET /v1/places/shops/s1', {
      id: 's1',
      name: '巷子里的热干面',
      category: '小吃',
      businessArea: '江汉路',
      avgPrice: 18,
      rating: 4.6,
      features: ['老字号'],
      address: '江汉路 1 号',
      tel: '027-1234',
      curationLists: [{ id: 'c1', title: '武汉早餐' }],
      videoCount: 3,
      profile: '# 店名\n## 招牌与必点\n- **热干面**',
    });
    set('GET /v1/favorites/status?targets=SHOP%3As1', { 'SHOP:s1': false });
    set('GET /v1/places/shops/s1/deals?limit=10', {
      items: [
        {
          id: 'd1',
          title: '双人套餐',
          sellPrice: 29.9,
          originalPrice: 40,
          webUrl: 'https://m/d1',
          appUrl: 'imeituan://d1',
        },
      ],
      nextCursor: 'n2',
      total: 4,
      note: '价格以美团实时为准',
    });
    set('GET /v1/places/shops/s1/deals?cursor=n2&limit=10', { items: [] });
    set('GET /v1/places/shops/s1/branches?limit=10', { items: [] });
    set('GET /v1/places/shops/s1/menu', {
      categories: [{ id: 'k1', name: '招牌菜' }],
      items: [{ id: 'i1', categoryId: 'k1', name: '热干面', priceCents: 600 }],
    });
    fakeState.handlers.set('PUT /v1/favorites', () => json({}));
    const t = await render(<ShopDetailPage id="s1" />);
    const s = allText(t.root);
    for (const w of [
      '巷子里的热干面',
      '江汉路 · 江汉路 1 号',
      '4.6',
      '人均 ¥18',
      '小吃',
      '老字号',
      '电话 027-1234',
      '入选 · 武汉早餐',
      '3 个探店视频',
      '招牌菜',
      '热干面',
      '团购 · 4',
      '分店',
      '没有找到其他分店',
    ]) {
      expect(s).toContain(w);
    }
    expect(s).not.toContain('价格以美团实时为准');
    expect(s).not.toContain('店铺画像');
    expect(s).not.toContain('招牌与必点');
    expect(s).not.toContain('双人套餐');
    await press(t, 'tab-deals');
    for (const w of ['双人套餐', '去美团', '加载更多'])
      expect(allText(t.root)).toContain(w);
    await press(t, 'deal-d1');
    expect(fakeState.calls).toContainEqual(['openExternal', 'imeituan://d1']);
    await press(t, 'shop-curation-c1');
    expect(fakeState.calls).toContainEqual([
      'openPage',
      'curation|c1|武汉早餐',
    ]);
    await press(t, 'shop-deals-more');
    expect(allText(t.root)).toContain('没有更多了');
    await press(t, 'detail-favorite');
    expect(toasts()).toContain('已收藏');
    expect(byTestId(t.root, 'detail-favorite').props.accessibilityLabel).toBe(
      '已收藏',
    );
    const fav = requests('PUT').find(c => c[2] === '/v1/favorites')!;
    expect(JSON.parse(fav[3] as string)).toEqual({
      targetType: 'SHOP',
      targetId: 's1',
      title: '巷子里的热干面',
    });
  });

  it('景区详情:摘要卡、评分块、信息格(门票免费用警示色)、入园须知、介绍;没取到时顶栏写类型', async () => {
    set('GET /v1/places/spots/scenic/p1', {
      id: 'p1',
      type: 'scenic',
      name: '黄鹤楼',
      level: '5A',
      rating: 4.8,
      address: '武昌区蛇山西坡特 1 号',
      isFree: true,
      openingHours: '08:00-18:00',
      reservation: '节假日需提前一天实名预约',
      tags: ['登高'],
      intro: '江南三大名楼',
    });
    fakeState.handlers.set(
      'GET /v1/favorites/status?targets=SCENIC%3Ap1',
      () => ({
        status: 500,
        body: '',
      }),
    );
    const t = await render(<SpotDetailPage type="Scenic" id="p1" />);
    const s = allText(t.root);
    for (const w of [
      '黄鹤楼',
      '武昌区蛇山西坡特 1 号',
      '4.8',
      '景区',
      '登高',
      '开放时间',
      '08:00-18:00',
      '参考票价',
      '免费',
      '入园公告与须知',
      '入园前必读',
      '节假日需提前一天实名预约',
      '介绍',
      '江南三大名楼',
      '暂无图片',
    ]) {
      expect(s).toContain(w);
    }
    const price = byTestId(t.root, 'spot-fact-ticket')
      .findAll(n => typeof n.type === 'string' && n.type.includes('Text'))
      .find(n => n.props.children === '免费')!;
    expect(flatStyle(price).color).toBe('#8D4D18');
    expect(flatStyle(byTestId(t.root, 'spot-fact-open')).width).toBe('100%');
    expect(allText(byTestId(t.root, 'spot-score'))).toContain('4.8');
    expect(allText(byTestId(t.root, 'spot-score'))).not.toContain('评分');
    fakeState.responses.set('GET /v1/places/spots/hotel/h1', {
      status: 404,
      body: '',
    });
    const h = await render(<SpotDetailPage type="Hotel" id="h1" />);
    expect(allText(h.root)).toContain('酒店详情');
    expect(allText(h.root)).toContain('内容不存在或已下架');
  });

  it('景区详情:打卡点只留打卡/看点/拍照,先打卡再看点再拍照,带距离;门票团购复用团购行', async () => {
    set('GET /v1/places/spots/scenic/p9', {
      id: 'p9',
      type: 'scenic',
      name: '黄山风景区',
      location: { lat: 30.13, lng: 118.17 },
      spots: [
        {
          name: '光明顶',
          kind: 'sight',
          tip: '看日出',
          location: { lat: 30.1365, lng: 118.161 },
        },
        { name: '南大门', kind: 'entrance' },
        { name: '飞来石', kind: 'photo', tip: '仰拍' },
        {
          name: '迎客松',
          kind: 'checkin',
          tip: '早上人少',
          location: { lat: 30.1205, lng: 118.17 },
        },
        { name: '游客中心', kind: 'facility' },
        { name: '迎客松', kind: 'sight' },
      ],
    });
    set('GET /v1/favorites/status?targets=SCENIC%3Ap9', { 'SCENIC:p9': false });
    set('GET /v1/places/spots/scenic/p9/deals?limit=10', {
      items: [
        {
          id: 't1',
          title: '黄山风景区成人票',
          sellPrice: 190,
          originalPrice: 200,
          webUrl: 'https://m/t1',
        },
      ],
      total: 1,
    });
    const t = await render(<SpotDetailPage type="Scenic" id="p9" />);
    const rows = [0, 1, 2].map(i =>
      allText(byTestId(t.root, `spot-checkin-${i}`)),
    );
    expect(rows[0]).toContain('迎客松');
    expect(rows[0]).toContain('打卡');
    expect(rows[0]).toContain('早上人少');
    expect(rows[0]).toContain('1.1km');
    expect(rows[1]).toContain('光明顶');
    expect(rows[1]).toContain('看点');
    expect(rows[2]).toContain('飞来石');
    expect(rows[2]).toContain('拍照');
    expect(
      t.root.findAll(n => n.props.testID === 'spot-checkin-3'),
    ).toHaveLength(0);
    const s = allText(t.root);
    for (const w of ['南大门', '游客中心']) {
      expect(s).not.toContain(w);
    }
    expect(s).toContain('门票团购');
    expect(s).toContain('黄山风景区成人票');
    expect(allText(byTestId(t.root, 'deal-t1'))).toContain('190');
    await press(t, 'deal-t1');
    expect(
      fakeState.calls.some(c => JSON.stringify(c).includes('https://m/t1')),
    ).toBe(true);
  });

  it('景区详情:没有打卡点、没有团购时两个分区都显示空态;酒店没有这两个分区', async () => {
    set('GET /v1/places/spots/scenic/p8', {
      id: 'p8',
      type: 'scenic',
      name: '中山陵',
    });
    set('GET /v1/places/spots/scenic/p8/deals?limit=10', { items: [] });
    const t = await render(<SpotDetailPage type="Scenic" id="p8" />);
    const s = allText(t.root);
    expect(s).toContain('打卡点');
    expect(s).toContain('这个景区还没有整理打卡点');
    expect(s).toContain('暂无门票团购');
    set('GET /v1/places/spots/hotel/h2', {
      id: 'h2',
      type: 'hotel',
      name: '某酒店',
    });
    const h = await render(<SpotDetailPage type="Hotel" id="h2" />);
    expect(allText(h.root)).not.toContain('打卡点');
    expect(allText(h.root)).not.toContain('门票团购');
    expect(
      fakeState.calls.some(c => JSON.stringify(c).includes('/hotel/h2/deals')),
    ).toBe(false);
  });

  it('景区与酒店:切类型重新取,点进详情', async () => {
    set('GET /v1/places/spots?type=scenic&sort=recommend&limit=20', {
      items: [{ id: 'p1', type: 'scenic', name: '黄鹤楼' }],
    });
    set('GET /v1/places/spots?type=hotel&sort=recommend&limit=20', {
      items: [],
    });
    const t = await render(<SpotsPage type="Scenic" />);
    expect(allText(t.root)).toContain('景区与酒店');
    expect(allText(t.root)).toContain('黄鹤楼');
    await press(t, 'spot-card');
    expect(fakeState.calls).toContainEqual(['openPage', 'spot|Scenic|p1']);
    await press(t, 'spots-type-Hotel');
    expect(allText(t.root)).toContain('暂时没有酒店');
  });

  it('精选榜单与榜单店铺', async () => {
    set('GET /v1/places/curations?city=wuhan&limit=20', {
      items: [
        {
          id: 'c1',
          title: '武汉早餐',
          shopCount: 12,
          endsAt: '2026-11-30T15:00:00Z',
        },
      ],
    });
    const t = await render(<CurationsPage city="" />);
    expect(allText(t.root)).toContain('12 家店 · 至 11月30日');
    await press(t, 'curation-c1');
    expect(fakeState.calls).toContainEqual([
      'openPage',
      'curation|c1|武汉早餐',
    ]);

    set('GET /v1/places/curations/c1/shops?limit=20', { items: [] });
    const c = await render(<CurationPage listId="c1" title={null} />);
    expect(allText(c.root)).toContain('精选榜单');
    expect(allText(c.root)).toContain('这个榜单还没有店铺');
  });

  it('榜单里的店铺用宝藏店铺卡(TreasureShopCard),点卡进店铺详情', async () => {
    set('GET /v1/places/curations/c2/shops?limit=20', {
      items: [
        {
          id: 's1',
          name: '巷子里的热干面',
          category: '小吃',
          district: '江汉区',
          avgPrice: 18,
          tags: ['老字号'],
        },
      ],
    });
    const c = await render(<CurationPage listId="c2" title="武汉早餐" />);
    expect(byTestId(c.root, 'treasure-shop-s1')).toBeDefined();
    expect(byTestId(c.root, 'treasure-shop-s1-price')).toBeDefined();
    expect(byTestId(c.root, 'treasure-shop-s1-social')).toBeDefined();
    expect(allText(c.root)).toContain('名推荐官');
    await press(c, 'treasure-shop-s1');
    expect(fakeState.calls).toContainEqual(['openPage', 'shop|s1']);
  });
});

it('登记名与原生 RnDetailPages 一致', () => {
  for (const name of [
    'XhShopDetail',
    'XhSpotDetail',
    'XhSpots',
    'XhCurations',
    'XhCuration',
    'XhRouteDetail',
    'XhRoutePublish',
    'XhRouteApplications',
    'XhRouteMembers',
  ]) {
    expect(pages[name]).toBeDefined();
  }
});
