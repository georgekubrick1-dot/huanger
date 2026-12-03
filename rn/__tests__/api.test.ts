import {
  api,
  bizApi,
  errorOf,
  errorText,
  BizError,
  withQuery,
  newIdempotencyKey,
  Pager,
  isEmpty,
  initialError,
} from '../src/api';
import { fakeState, resetFakeHost } from '../src/testing/fakeHost';

beforeEach(resetFakeHost);

const flush = () => new Promise<void>(r => setTimeout(r, 0));

describe('城市列表', () => {
  it('GET /v1/cities:照接口顺序,只取 code、名字和市中心;缺字段的丢掉', async () => {
    fakeState.responses.set('GET /v1/cities', {
      status: 200,
      body: JSON.stringify({
        items: [
          {
            code: 'changsha',
            name: '长沙',
            adcode: '430100',
            latitude: 28.2,
            longitude: 112.9,
            counts: { food: 1 },
          },
          { code: 'wuhan', name: '武汉' },
          { code: '', name: '坏的' },
        ],
      }),
    });
    expect(await bizApi.cities()).toEqual([
      { code: 'changsha', name: '长沙', center: { lat: 28.2, lng: 112.9 } },
      { code: 'wuhan', name: '武汉' },
    ]);
  });
});

describe('快速文字搜索', () => {
  it('默认关键词搜索走独立接口，游标原样透传', async () => {
    const path =
      '/v1/places/shops/search?city=wuhan&query=%E7%81%AB%E9%94%85&cursor=search-cursor&limit=20';
    fakeState.responses.set(`GET ${path}`, {
      status: 200,
      body: '{"items":[],"nextCursor":"next-search-cursor"}',
    });
    await expect(
      bizApi.shops({ city: 'wuhan', query: ' 火锅 ', cursor: 'search-cursor' }),
    ).resolves.toEqual({ items: [], nextCursor: 'next-search-cursor' });
    expect(fakeState.calls[0]).toEqual(['request', 'GET', path, null]);
  });

  it('路线和晃友的关键词搜索保持原接口', async () => {
    const routes = '/v1/routes?city=wuhan&query=%E6%B1%9F%E6%BB%A9&limit=20';
    const users = '/v1/social/users?query=%E5%B0%8F%E6%98%8E&limit=20';
    for (const path of [routes, users]) {
      fakeState.responses.set(`GET ${path}`, {
        status: 200,
        body: '{"items":[],"nextCursor":null}',
      });
    }
    await bizApi.routes({ city: 'wuhan', query: '江滩' });
    await bizApi.users({ query: '小明' });
    expect(fakeState.calls).toEqual([
      ['request', 'GET', routes, null],
      ['request', 'GET', users, null],
    ]);
  });

  it('快速搜索不可用时抛可重试错误，不切换AI接口', async () => {
    const path = '/v1/places/shops/search?city=wuhan&query=x&limit=20';
    fakeState.responses.set(`GET ${path}`, { status: 503, body: '' });
    await expect(
      bizApi.shops({ city: 'wuhan', query: 'x' }),
    ).rejects.toMatchObject({ code: 'DEPENDENCY_UNAVAILABLE' });
    expect(fakeState.calls).toHaveLength(1);
  });
});

describe('错误映射(对照 BizApiError.of 与 BizCopy.errorText)', () => {
  it('后端统一格式取 code / message / requestId', () => {
    const e = errorOf(
      409,
      '{"error":{"code":"ROUTE_FULL","message":"名额已满","requestId":"r-1"}}',
    );
    expect([e.status, e.code, e.message, e.requestId]).toEqual([
      409,
      'ROUTE_FULL',
      '名额已满',
      'r-1',
    ]);
    expect(errorText(e)).toBe('名额已满');
  });

  it('不是标准格式时按状态码给码和文案', () => {
    const cases: Array<[number, string, string, string]> = [
      [
        401,
        'UNAUTHENTICATED',
        '登录已失效，请重新登录',
        '登录已失效，请重新登录',
      ],
      [
        403,
        'FORBIDDEN',
        '网络不太好，请稍后再试（403）',
        '网络不太好，请稍后再试（403）',
      ],
      [404, 'NOT_FOUND', '内容不存在或已删除', '内容不存在或已下架'],
      [429, 'RATE_LIMITED', '操作太频繁，请稍后再试', '操作太频繁，请稍后再试'],
      [
        503,
        'DEPENDENCY_UNAVAILABLE',
        '网络不太好，请稍后再试（503）',
        '网络不太好，请稍后再试（503）',
      ],
      [
        418,
        'HTTP_418',
        '网络不太好，请稍后再试（418）',
        '网络不太好，请稍后再试（418）',
      ],
    ];
    for (const [status, code, message, shown] of cases) {
      const e = errorOf(status, '<html>bad gateway</html>');
      expect([e.code, e.message, errorText(e)]).toEqual([code, message, shown]);
    }
  });

  it('断网 status 0 → NETWORK;令牌过期码也说登录失效;别的异常给通用的话', () => {
    const net = errorOf(0, '');
    expect([net.code, net.retryable, errorText(net)]).toEqual([
      'NETWORK',
      true,
      '网络不通，请检查网络后重试',
    ]);
    expect(errorText(new BizError(401, 'ACCESS_TOKEN_EXPIRED', 'x'))).toBe(
      '登录已失效，请重新登录',
    );
    expect(errorText(new Error(''))).toBe('出了点问题，请稍后再试');
    expect(errorText('奇怪的东西')).toBe('出了点问题，请稍后再试');
  });
});

describe('请求客户端', () => {
  it('拼查询串时丢掉空参数并编码,GET 不发体', async () => {
    expect(
      withQuery('/v1/x', { a: '武 汉', b: null, c: undefined, d: '', e: 2 }),
    ).toBe('/v1/x?a=%E6%AD%A6%20%E6%B1%89&e=2');
    fakeState.responses.set('GET /v1/x?e=2', {
      status: 200,
      body: '{"ok":true}',
    });
    await expect(api.get('/v1/x', { e: 2 })).resolves.toEqual({ ok: true });
    expect(fakeState.calls).toEqual([['request', 'GET', '/v1/x?e=2', null]]);
  });

  it('POST 没有体时发 {},幂等键走带头的请求;2xx 但不是 JSON 抛 BAD_RESPONSE', async () => {
    fakeState.responses.set('POST /v1/routes/r%201/applications', {
      status: 201,
      body: '',
    });
    await bizApi.applyRoute('r 1', '  ', 'key-1');
    expect(fakeState.calls[0]).toEqual([
      'request',
      'POST',
      '/v1/routes/r%201/applications',
      '{}',
      '{"Idempotency-Key":"key-1"}',
    ]);
    fakeState.responses.set('GET /v1/bad', { status: 200, body: '<html>' });
    await expect(api.get('/v1/bad')).rejects.toMatchObject({
      code: 'BAD_RESPONSE',
    });
    expect(newIdempotencyKey()).toMatch(
      /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/,
    );
  });

  it('非 2xx 抛映射好的 BizError', async () => {
    fakeState.responses.set('GET /v1/social/users/me', {
      status: 401,
      body: '',
    });
    await expect(bizApi.user('me')).rejects.toMatchObject({
      status: 401,
      code: 'UNAUTHENTICATED',
    });
  });
});

describe('接口与数据模型(对照 BizApiPages)', () => {
  it('店铺列表:排序转线上值、条数夹到 50、字段转成页面模型', async () => {
    fakeState.responses.set(
      'GET /v1/places/shops?city=wuhan&sort=distance&lat=30.5&lng=114.3&limit=50',
      {
        status: 200,
        body: JSON.stringify({
          items: [
            {
              id: 's1',
              name: '热干面',
              matchedFeatures: ['老字号'],
              avgPrice: 18,
            },
          ],
          nextCursor: 'c2',
        }),
      },
    );
    const page = await bizApi.shops({
      city: 'wuhan',
      sort: 'Distance',
      at: { lat: 30.5, lng: 114.3 },
      limit: 99,
    });
    expect(page.nextCursor).toBe('c2');
    expect(page.items[0]).toMatchObject({
      id: 's1',
      features: ['老字号'],
      avgPrice: 18,
      rating: null,
      note: null,
    });
  });

  it('路线搜索拆掉外层、节点按顺序;行程按 route.status 判草稿;会员转 TrackInfo', async () => {
    fakeState.responses.set('GET /v1/routes?limit=20', {
      status: 200,
      body: JSON.stringify({
        items: [
          {
            route: {
              id: 'r1',
              title: 'T',
              cityName: '',
              nodes: [
                { sortOrder: 2, title: 'B' },
                { sortOrder: 1, title: 'A' },
              ],
            },
          },
        ],
      }),
    });
    const routes = await bizApi.routes();
    expect(routes.items[0]!.cityName).toBeNull();
    expect(routes.items[0]!.nodes.map(n => n.title)).toEqual(['A', 'B']);
    expect(routes.nextCursor).toBeNull();

    fakeState.responses.set('GET /v1/routes/trips?limit=20', {
      status: 200,
      body: JSON.stringify({
        items: [{ route: { id: 'r2', status: 'SAVED' }, myRole: 'OWNER' }],
      }),
    });
    expect((await bizApi.trips()).items[0]!.draft).toBe(true);

    fakeState.responses.set('GET /v1/membership/me', {
      status: 200,
      body: JSON.stringify({
        total: { points: 30, level: 2, nextGap: 20 },
        tracks: [
          { code: 'DINING_RADAR', name: '干饭雷达', level: 1 },
          { code: 'ROUTE_FIXER', name: '修路人', level: 3, display: 'LV3' },
        ],
        featuredMode: 'MANUAL',
      }),
    });
    const m = await bizApi.membership();
    expect(m.total).toMatchObject({
      code: 'TOTAL',
      display: 'L2',
      nextGap: 20,
    });
    expect(m.tracks[0]).toMatchObject({ display: 'L1', active: false });
    // 老后端给的「LV3」取数时规范成「L3」
    expect(m.tracks[1]).toMatchObject({ display: 'L3' });
    expect(m.featuredManual).toBe(true);
  });

  it('消息盒子条目转成可打开的页面地址', async () => {
    fakeState.responses.set('GET /v1/inbox?limit=20', {
      status: 200,
      body: JSON.stringify({
        items: [
          {
            id: 'i1',
            title: '报名通过',
            summary: ' ',
            targetType: 'route_application',
            targetId: 'r9',
          },
          { id: 'i2', title: '升级', targetType: 'MEMBERSHIP' },
        ],
      }),
    });
    const items = (await bizApi.inbox()).items;
    expect(items.map(i => i.target)).toEqual(['route|r9', 'membership']);
    expect(items[0]!.summary).toBeNull();
  });
});

describe('分页(对照 Compose Pager 语义)', () => {
  it('翻页、到底不再发、出错后 loadMore 不发而 retry 发、refresh 从头取并丢掉旧的在途结果', async () => {
    const calls: Array<string | null> = [];
    let fail = false;
    const pager = new Pager<number>(async cursor => {
      calls.push(cursor);
      if (fail) {
        throw new BizError(500, 'X', '坏了');
      }
      return cursor == null
        ? { items: [1, 2], nextCursor: 'c2', total: 9, note: 'n' }
        : { items: [3], nextCursor: null };
    }, 2);
    pager.loadMore();
    pager.loadMore(); // 加载中,不重复发
    await flush();
    expect(pager.state).toMatchObject({
      items: [1, 2],
      endReached: false,
      total: 9,
      note: 'n',
    });
    pager.loadMore();
    await flush();
    expect(pager.state).toMatchObject({
      items: [1, 2, 3],
      endReached: true,
      total: 9,
    });
    pager.loadMore(); // 到底了
    expect(calls).toEqual([null, 'c2']);

    fail = true;
    pager.refresh();
    expect(pager.state.refreshing).toBe(true);
    await flush();
    expect(pager.state.error?.message).toBe('坏了');
    expect(pager.state.items).toEqual([1, 2, 3]);
    pager.loadMore(); // 有错不发
    expect(calls.length).toBe(3);
    fail = false;
    pager.retry();
    await flush();
    expect(pager.state.error).toBeNull();

    pager.update(n => n * 10);
    pager.remove(n => n === 10);
    expect(pager.state.items).toContain(20);
    expect(pager.state.items).not.toContain(10);
  });

  it('空列表与首屏出错', async () => {
    const empty = new Pager<number>(async () => ({
      items: [],
      nextCursor: null,
    }));
    empty.loadMore();
    await flush();
    expect(isEmpty(empty.state)).toBe(true);
    const bad = new Pager<number>(async () => {
      throw new Error('x');
    });
    bad.loadMore();
    await flush();
    expect(initialError(bad.state)).toBe(true);
  });
});
