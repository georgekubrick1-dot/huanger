import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import {
  ShopCover,
  SHOP_COVER_FALLBACK,
  SHOP_COVER_FALLBACK_DARK,
} from '../src/ui/media';
import { NetImage, TreasureShopCard } from '../src/ui';
import { ShopDetailPage } from '../src/pages/details/ShopDetailPage';
import { XhThemeProvider } from '../src/theme';
import { fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText, byTestId, failImage, flatStyle } from './helpers';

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

describe('店铺封面最终兜底', () => {
  it.each([false, true])(
    '无图与加载失败用指定本地素材,恢复地址后仍用真实图片 dark=%s',
    async dark => {
      const tree = await render(<ShopCover url={null} testID="cover" />, dark);
      expect(byTestId(tree.root, 'cover-fallback').props.source).toBe(
        dark ? SHOP_COVER_FALLBACK_DARK : SHOP_COVER_FALLBACK,
      );
      expect(byTestId(tree.root, 'cover-fallback').props.resizeMode).toBe(
        'contain',
      );
      expect(flatStyle(byTestId(tree.root, 'cover-fallback'))).toMatchObject({
        width: '100%',
        height: '100%',
      });
      expect(
        tree.root.findAll(n => n.props.testID === 'cover-img'),
      ).toHaveLength(0);
      const update = async (url: string) =>
        act(async () =>
          tree.update(
            <XhThemeProvider scheme={dark ? 'dark' : 'light'}>
              <ShopCover url={url} testID="cover" />
            </XhThemeProvider>,
          ),
        );
      await update('https://img/real.webp');
      expect(byTestId(tree.root, 'cover-img').props.source).toEqual({
        uri: 'https://img/real.webp',
      });
      expect(
        tree.root.findAll(n => n.props.testID === 'cover-fallback'),
      ).toHaveLength(0);
      await failImage(tree.root, 'cover-img', act);
      expect(
        tree.root.findAll(n => n.props.testID === 'cover-img'),
      ).toHaveLength(0);
      expect(
        tree.root.findAll(n => n.props.testID === 'cover-fallback'),
      ).toHaveLength(0);
      await update('https://img/new.webp');
      expect(byTestId(tree.root, 'cover-img').props.source).toEqual({
        uri: 'https://img/new.webp',
      });
      expect(allText(tree.root)).not.toContain('暂无店铺图片');
      await unmount(tree);
    },
  );

  it('切换 App 外观后立即更换兜底图片', async () => {
    const tree = await render(<ShopCover url={null} testID="cover" />);
    for (const scheme of ['dark', 'light'] as const) {
      await act(async () => {
        tree.update(
          <XhThemeProvider scheme={scheme}>
            <ShopCover url={null} testID="cover" />
          </XhThemeProvider>,
        );
      });
      expect(byTestId(tree.root, 'cover-fallback').props.source).toBe(
        scheme === 'dark' ? SHOP_COVER_FALLBACK_DARK : SHOP_COVER_FALLBACK,
      );
    }
    await unmount(tree);
  });

  it('普通网络图片不使用店铺兜底', async () => {
    const tree = await render(
      <NetImage url={null} testID="plain" fallback="暂无图片" />,
    );
    expect(allText(tree.root)).toContain('暂无图片');
    expect(
      tree.root.findAll(n => n.props.testID === 'shop-cover-fallback'),
    ).toHaveLength(0);
    await unmount(tree);
  });

  it('宝藏店铺卡没有封面时使用该素材', async () => {
    const tree = await render(
      <TreasureShopCard
        shop={{
          id: 's1',
          title: '店铺',
          coverUrl: null,
          tags: [],
          address: null,
          priceAmount: null,
          recommenders: null,
          experiencers: null,
        }}
        onPress={() => {}}
      />,
    );
    expect(
      byTestId(tree.root, 'treasure-shop-s1-cover-fallback').props.source,
    ).toBe(SHOP_COVER_FALLBACK);
    await unmount(tree);
  });

  it.each([
    { coverUrl: null, photos: [], expected: null },
    {
      coverUrl: null,
      photos: ['https://img/album.webp'],
      expected: 'https://img/album.webp',
    },
    {
      coverUrl: 'https://img/storefront.webp',
      photos: ['https://img/album.webp'],
      expected: 'https://img/storefront.webp',
    },
  ])(
    '详情优先真实封面/相册首图,无图才兜底 $expected',
    async ({ coverUrl, photos, expected }) => {
      fakeState.responses.set('GET /v1/places/shops/s1', {
        status: 200,
        body: JSON.stringify({ id: 's1', name: '店铺', coverUrl, photos }),
      });
      const tree = await render(<ShopDetailPage id="s1" />);
      if (expected) {
        expect(
          tree.root.findAll(n => n.props.testID === 'shop-hero-cover-fallback'),
        ).toHaveLength(0);
        expect(byTestId(tree.root, 'shop-hero-cover-img').props.source).toEqual(
          { uri: expected },
        );
      } else {
        expect(
          byTestId(tree.root, 'shop-hero-cover-fallback').props.source,
        ).toBe(SHOP_COVER_FALLBACK);
        expect(
          tree.root.findAll(n => n.props.testID === 'shop-hero-cover-img'),
        ).toHaveLength(0);
      }
      await unmount(tree);
    },
  );
});
