import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { TreasureShopCard, decorativeSocial } from '../src/ui';
import type { TreasureShop } from '../src/ui';
import { miniShop } from '../src/pages/discover/miniModels';
import { XhThemeProvider } from '../src/theme';
import { resetFakeHost } from '../src/testing/fakeHost';
import { allText, byTestId, pressable } from './helpers';

beforeEach(resetFakeHost);
async function render(element: React.ReactElement, dark = false) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(
      <XhThemeProvider scheme={dark ? 'dark' : 'light'}>
        {element}
      </XhThemeProvider>,
    );
  });
  return tree;
}
const unmount = async (t: ReactTestRenderer.ReactTestRenderer) =>
  act(async () => t.unmount());

const full: TreasureShop = {
  id: 'shop-1',
  title: '蔡林记热干面(江汉路步行街店)',
  coverUrl: 'https://img/cover.webp',
  tags: ['热干面', '老地方', '热门推荐', '第四个'],
  address: '江岸区江汉路步行街118号',
  priceAmount: '15',
  recommenders: 50,
  experiencers: 30,
};
const has = (t: ReactTestRenderer.ReactTestRenderer, id: string) =>
  t.root.findAll(n => n.props.testID === id).length > 0;

describe('宝藏店铺卡 TreasureShopCard', () => {
  it.each([false, true])(
    '完整数据:店名、最多 3 个标签、地址、人均、推荐官行 dark=%s',
    async dark => {
      const tree = await render(
        <TreasureShopCard shop={full} onPress={() => {}} />,
        dark,
      );
      const text = allText(tree.root);
      expect(text).toContain('蔡林记热干面(江汉路步行街店)');
      expect(text).toContain('热干面');
      expect(text).toContain('热门推荐');
      expect(text).not.toContain('第四个');
      expect(text).toContain('江岸区江汉路步行街118号');
      expect(text).toContain('15');
      expect(text).toContain('/人');
      expect(text).toContain('50名推荐官  30名体验官');
      await unmount(tree);
    },
  );

  it('没有标签、价格、地址、人数时整行不画', async () => {
    const tree = await render(
      <TreasureShopCard
        shop={{
          ...full,
          tags: [],
          address: null,
          priceAmount: null,
          recommenders: null,
          experiencers: null,
        }}
        onPress={() => {}}
      />,
    );
    expect(has(tree, 'treasure-shop-shop-1-tags')).toBe(false);
    expect(has(tree, 'treasure-shop-shop-1-price')).toBe(false);
    expect(has(tree, 'treasure-shop-shop-1-social')).toBe(false);
    expect(allText(tree.root)).not.toContain('推荐官');
    await unmount(tree);
  });

  it('点卡片打开、点收藏心切换,收藏心不触发打开', async () => {
    const open = jest.fn();
    const fav = jest.fn();
    const tree = await render(
      <TreasureShopCard
        shop={full}
        onPress={open}
        favorite={{ on: false, busy: false, onPress: fav }}
      />,
    );
    await act(async () =>
      pressable(tree.root, 'treasure-shop-shop-1').props.onPress(),
    );
    await act(async () =>
      pressable(tree.root, 'treasure-shop-shop-1-favorite').props.onPress(),
    );
    expect(open).toHaveBeenCalledTimes(1);
    expect(fav).toHaveBeenCalledTimes(1);
    expect(
      byTestId(tree.root, 'treasure-shop-shop-1-favorite').props
        .accessibilityLabel,
    ).toBe('收藏蔡林记热干面(江汉路步行街店)');
    await unmount(tree);
  });

  it('店名和地址只占一行(超长省略)', async () => {
    const tree = await render(
      <TreasureShopCard shop={full} onPress={() => {}} />,
    );
    const lines = tree.root.findAll(
      n =>
        (n.type as unknown) === 'Text' &&
        (n.props.children === full.title || n.props.children === full.address),
    );
    expect(lines.length).toBeGreaterThanOrEqual(2);
    lines.forEach(n => expect(n.props.numberOfLines).toBe(1));
    await unmount(tree);
  });
});

describe('装饰人数 decorativeSocial', () => {
  it('同一家店每次一样,都在 15–95', () => {
    for (let i = 0; i < 500; i++) {
      const id = `shop-${i}`;
      const a = decorativeSocial(id);
      expect(decorativeSocial(id)).toEqual(a);
      [a.recommenders, a.experiencers].forEach(n => {
        expect(n).toBeGreaterThanOrEqual(15);
        expect(n).toBeLessThanOrEqual(95);
        expect(Number.isInteger(n)).toBe(true);
      });
    }
  });

  it('不同店大多不一样(不是写死一个数)', () => {
    const seen = new Set<number>();
    for (let i = 0; i < 100; i++) {
      seen.add(decorativeSocial(`id-${i}`).recommenders);
    }
    expect(seen.size).toBeGreaterThan(30);
  });

  it('发现页数据转换带上装饰人数', () => {
    const shop = miniShop({
      id: 'abc',
      name: '店',
      category: '小吃',
      district: null,
      businessArea: null,
      address: null,
      distanceM: null,
      avgPrice: 15,
      rating: null,
      oneLiner: null,
      coverUrl: null,
      features: ['老字号'],
      dealSummary: null,
      note: null,
    });
    expect(shop.recommenders).toBe(decorativeSocial('abc').recommenders);
    expect(shop.experiencers).toBe(decorativeSocial('abc').experiencers);
    expect(shop.tags).toEqual(['小吃', '老字号']);
  });
});
