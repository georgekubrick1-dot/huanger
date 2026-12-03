import {
  routeShareText,
  shareUrl,
  shopShareText,
  spotShareText,
} from '../src/biz/shareLink';
import type { RouteInfo } from '../src/api/models';

test('店铺、路线的分享链接与 Kotlin ShareLinks 一致', () => {
  expect(shareUrl('shop', 'amap:B0FFG1')).toBe(
    'https://xianhuang.fun/open/shop/amap:B0FFG1',
  );
  expect(shareUrl('route', 'cm3x0q1ab0001')).toBe(
    'https://xianhuang.fun/open/route/cm3x0q1ab0001',
  );
  expect(shareUrl('shop', 'a/b')).toBeNull();
  expect(shareUrl('shop', '..')).toBeNull();
  expect(shareUrl('shop', 'x'.repeat(65))).toBeNull();
});

test('店铺分享文字末尾是链接', () => {
  expect(
    shopShareText({ id: 's1', name: '老通城', address: '中山大道1号' }),
  ).toBe('闲晃店铺「老通城」\n中山大道1号\nhttps://xianhuang.fun/open/shop/s1');
  expect(shopShareText({ id: 's1', name: '老通城', address: null })).toBe(
    '闲晃店铺「老通城」\nhttps://xianhuang.fun/open/shop/s1',
  );
});

test('路线分享带出发时间与站点,草稿不分享', () => {
  const info = {
    route: {
      id: 'r1',
      title: '江滩半日',
      status: 'PUBLISHED',
      departureAt: '2026-11-22T01:30:00Z',
      nodes: [{ title: '江汉关' }, { title: '黎黄陂路' }],
    },
    viewer: null,
  } as unknown as RouteInfo;
  expect(routeShareText(info)).toBe(
    '闲晃路线「江滩半日」\n出发：11月22日 09:30\n共2站：江汉关 → 黎黄陂路\nhttps://xianhuang.fun/open/route/r1',
  );
  expect(
    routeShareText({ ...info, route: { ...info.route, status: 'DRAFT' } }),
  ).toBeNull();
});

test('景区分享带链接,酒店不分享', () => {
  expect(shareUrl('scenic', 'scenic-0001')).toBe(
    'https://xianhuang.fun/open/scenic/scenic-0001',
  );
  expect(
    spotShareText({
      type: 'Scenic',
      id: 's1',
      name: '黄鹤楼',
      address: '武昌区蛇山西山坡特1号',
    }),
  ).toBe(
    '闲晃景区「黄鹤楼」\n武昌区蛇山西山坡特1号\nhttps://xianhuang.fun/open/scenic/s1',
  );
  expect(
    spotShareText({ type: 'Hotel', id: 'h1', name: '某酒店', address: null }),
  ).toBeNull();
});
