import React from 'react';
import Renderer, { act } from 'react-test-renderer';
import { bizApi } from '../src/api';
import type { RouteInfo, RouteItem } from '../src/api';
import {
  ChatRouteCard,
  resetChatRouteCache,
  seedRoute,
} from '../src/pages/discover/ChatRouteCard';
import { MiniRouteCard } from '../src/ui';
import { fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText, pressable } from './helpers';

const full: RouteItem = {
  ...seedRoute('r1'),
  title: '武昌半日上午三景',
  cityName: '武汉',
  status: 'DRAFT',
  hostName: '小晃',
  tags: ['citywalk'],
  displayPrice: { min: 8800, max: 8800 },
  nodes: [
    { ...seedRoute('r1', { stopCount: 1 }).nodes[0]!, title: '黄鹤楼' },
    { ...seedRoute('r1', { stopCount: 1 }).nodes[0]!, title: '户部巷' },
  ],
};

const events = () =>
  fakeState.calls.filter(c => c[0] === 'chatCardEvent').map(c => c.slice(1));

beforeEach(() => {
  resetFakeHost();
  resetChatRouteCache();
});
afterEach(() => jest.restoreAllMocks());

async function render(
  props: Partial<React.ComponentProps<typeof ChatRouteCard>>,
) {
  let tree!: Renderer.ReactTestRenderer;
  await act(async () => {
    tree = Renderer.create(
      <ChatRouteCard token="t1" routeId="r1" width={320} {...props} />,
    );
  });
  return tree;
}

it('取到完整路线后画发现页 MiniRouteCard,点击与测高回传 token', async () => {
  const spy = jest
    .spyOn(bizApi, 'route')
    .mockResolvedValue({ route: full } as RouteInfo);
  const tree = await render({ seed: { title: '旧标题', stopCount: 2 } });
  expect(spy).toHaveBeenCalledWith('r1');
  const cards = tree.root.findAllByType(MiniRouteCard);
  expect(cards).toHaveLength(1);
  expect(cards[0]!.props.route.title).toBe('武昌半日上午三景');
  expect(cards[0]!.props.route.tags).toEqual(['黄鹤楼', '户部巷']);
  expect(cards[0]!.props.route.authorName).toBe('小晃');
  expect(cards[0]!.props.route.priceLabel).toBe('¥88/人');
  const root = tree.root.findByProps({ testID: 'chat-route-card' });
  await act(async () =>
    root.props.onLayout({ nativeEvent: { layout: { height: 210 } } }),
  );
  await act(async () => pressable(tree.root, 'mini-route-r1').props.onPress());
  expect(events()).toEqual([
    ['t1', 'height', 210],
    ['t1', 'open', 0],
  ]);
  expect(
    tree.root.findAll(n => n.props.testID === 'chat-route-publish'),
  ).toHaveLength(0);
  await act(async () => tree.unmount());
});

it('取数失败时用轻量字段画同款卡兜底,不留空白', async () => {
  jest.spyOn(bizApi, 'route').mockRejectedValue(new Error('offline'));
  const tree = await render({
    seed: {
      title: '兜底路线',
      cityName: '武汉',
      stopCount: 3,
      status: 'DRAFT',
    },
  });
  const card = tree.root.findByType(MiniRouteCard);
  expect(card.props.route.title).toBe('兜底路线');
  expect(card.props.route.city).toBe('武汉');
  expect(card.props.route.tags).toEqual(['3 个地点']);
  expect(allText(tree.root)).toContain('兜底路线');
  await act(async () => tree.unmount());
});

it('草稿路线的发布按钮发 publish 事件;showPublish 为假不画', async () => {
  jest.spyOn(bizApi, 'route').mockResolvedValue({ route: full } as RouteInfo);
  const tree = await render({
    publishLabel: '发布到闲晃找搭子',
    showPublish: true,
  });
  expect(allText(tree.root)).toContain('发布到闲晃找搭子');
  await act(async () =>
    pressable(tree.root, 'chat-route-publish').props.onPress(),
  );
  expect(events()).toContainEqual(['t1', 'publish', 0]);
  await act(async () =>
    tree.update(
      <ChatRouteCard
        token="t1"
        routeId="r1"
        width={320}
        publishLabel="发布到闲晃找搭子"
        showPublish={false}
      />,
    ),
  );
  expect(
    tree.root.findAll(n => n.props.testID === 'chat-route-publish'),
  ).toHaveLength(0);
  await act(async () => tree.unmount());
});

it('同一路线已取到时重建卡片不再请求', async () => {
  const spy = jest
    .spyOn(bizApi, 'route')
    .mockResolvedValue({ route: full } as RouteInfo);
  const a = await render({});
  await act(async () => a.unmount());
  const b = await render({});
  expect(spy).toHaveBeenCalledTimes(1);
  expect(b.root.findByType(MiniRouteCard).props.route.title).toBe(
    '武昌半日上午三景',
  );
  await act(async () => b.unmount());
});
