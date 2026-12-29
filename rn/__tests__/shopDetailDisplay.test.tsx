import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import * as RN from 'react-native';
import { ShopTags } from '../src/pages/details/ShopTags';
import { ShopDetailPage } from '../src/pages/details/ShopDetailPage';
import { XhThemeProvider } from '../src/theme';
import { fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText, byTestId, flatStyle } from './helpers';

jest.mock('react-native/Libraries/Utilities/useWindowDimensions', () => ({
  __esModule: true,
  default: jest.fn(),
}));

let tree: ReactTestRenderer.ReactTestRenderer;
beforeEach(() => {
  resetFakeHost();
  jest.mocked(RN.useWindowDimensions).mockReturnValue({
    width: 390,
    height: 844,
    scale: 3,
    fontScale: 1,
  });
});
afterEach(async () => {
  await act(async () => tree?.unmount());
  jest.restoreAllMocks();
});

async function render(el: React.ReactElement) {
  await act(async () => {
    tree = ReactTestRenderer.create(<XhThemeProvider>{el}</XhThemeProvider>);
    for (let i = 0; i < 4; i++) {
      await new Promise<void>(resolve => setTimeout(resolve, 0));
    }
  });
  return tree.root;
}

function layout(label: string, y: number, height: number) {
  const node = tree.root.findAll(
    n => n.props.testID === `shop-tag-${label}` && n.props.onLayout,
  )[0]!;
  act(() => node.props.onLayout({ nativeEvent: { layout: { y, height } } }));
  return byTestId(tree.root, `shop-tag-${label}`);
}

describe('店铺标签整体两行', () => {
  it('所有正常标签交给真实布局，第三行被裁剪且不参与无障碍朗读', async () => {
    const root = await render(
      <ShopTags
        tags={['小吃', '很长很长的正常特点标签', '老字号', '隐藏标签']}
      />,
    );
    expect(allText(root)).toContain('隐藏标签'); // 不删响应数据或任意取前 N 个
    const style = flatStyle(byTestId(root, 'shop-tags'));
    expect(style.overflow).toBe('hidden');
    expect(style.maxHeight).toBe(42);
    expect(layout('小吃', 0, 18).props.importantForAccessibility).toBe('auto');
    expect(
      layout('很长很长的正常特点标签', 24, 18).props.importantForAccessibility,
    ).toBe('auto');
    expect(layout('老字号', 56, 24).props.importantForAccessibility).toBe(
      'no-hide-descendants',
    );
    expect(layout('隐藏标签', 84, 24).props.accessibilityElementsHidden).toBe(
      true,
    );
    // 容器变窄/变宽时重新收到 Yoga 坐标，只改无障碍状态，不改尺寸形成测量循环。
    expect(layout('老字号', 24, 18).props.importantForAccessibility).toBe(
      'auto',
    );
    expect(flatStyle(byTestId(root, 'shop-tags'))).toEqual(style);
  });

  it('窄屏、大字体仍按两行高度限制，超长单标签最多占一行', async () => {
    jest.spyOn(RN, 'useWindowDimensions').mockReturnValue({
      width: 240,
      height: 640,
      scale: 2,
      fontScale: 2,
    });
    const label = '超长正常标签'.repeat(12);
    const root = await render(<ShopTags tags={[label, '第二行', '第三行']} />);
    expect(flatStyle(byTestId(root, 'shop-tags')).maxHeight).toBe(70);
    const item = byTestId(root, `shop-tag-${label}`);
    expect(flatStyle(item).maxWidth).toBe('100%');
    expect(
      item.findAll(n => n.props.numberOfLines === 1).length,
    ).toBeGreaterThan(0);
    expect(flatStyle(item).height).toBe(32);
    expect(layout(label, 0, 32).props.importantForAccessibility).toBe('auto');
    expect(layout('第二行', 38, 32).props.importantForAccessibility).toBe(
      'auto',
    );
    expect(layout('第三行', 104, 48).props.accessibilityElementsHidden).toBe(
      true,
    );
  });
});

it.each([true, false])('按是否有菜品显示购物车：%s', async hasDishes => {
  const id = hasDishes ? 'with-menu' : 'only-deals';
  const path = `/v1/places/shops/${id}`;
  for (const [url, data] of [
    [
      path,
      {
        id,
        name: '测试店铺',
        profile: '## 招牌菜\n- **画像里的菜**',
      },
    ],
    [
      path + '/menu',
      hasDishes
        ? {
            categories: [],
            items: [{ id: 'i1', name: '拍黄瓜', priceCents: 1200 }],
          }
        : { categories: [], items: [] },
    ],
    [path + '/deals?limit=10', { items: [{ id: 'deal1', title: '套餐' }] }],
    [path + '/branches?limit=10', { items: [] }],
  ] as const)
    fakeState.responses.set(`GET ${url}`, {
      status: 200,
      body: JSON.stringify(data),
    });
  const root = await render(<ShopDetailPage id={id} />);
  const cart = (count: number) =>
    root.findAll(
      n => n.props.accessibilityLabel === `本店购物车，已选${count}份`,
    );
  expect(cart(0).length > 0).toBe(hasDishes);
  if (hasDishes) {
    act(() =>
      root
        .findAll(
          n => n.props.accessibilityLabel === '添加拍黄瓜' && n.props.onPress,
        )[0]!
        .props.onPress(),
    );
    expect(cart(1).length).toBeGreaterThan(0);
  }
  act(() =>
    root
      .findAll(n => n.props.testID === 'tab-deals' && n.props.onPress)[0]!
      .props.onPress(),
  );
  expect(cart(hasDishes ? 1 : 0)).toHaveLength(0);
});

it('详情保留介绍、营业信息、相册、分类与特点，后端返回画像也不展示', async () => {
  const set = (path: string, body: unknown) =>
    fakeState.responses.set(`GET ${path}`, {
      status: 200,
      body: JSON.stringify(body),
    });
  set('/v1/places/shops/s1', {
    id: 's1',
    name: '正常店名',
    category: '小吃',
    features: ['老字号'],
    oneLiner: '正常介绍',
    openingHours: '08:00-20:00',
    tel: '027-1234',
    photos: ['https://example.com/photo.jpg'],
    profile: '# 店铺画像\n## 画像独有标题\n画像独有内容',
  });
  set('/v1/favorites/status?targets=SHOP%3As1', { 'SHOP:s1': false });
  set('/v1/places/shops/s1/deals?limit=10', { items: [] });
  set('/v1/places/shops/s1/branches?limit=10', { items: [] });
  const root = await render(<ShopDetailPage id="s1" />);
  const text = allText(root);
  for (const value of [
    '正常店名',
    '小吃',
    '老字号',
    '正常介绍',
    '08:00-20:00',
    '电话 027-1234',
    '店铺相册',
  ]) {
    expect(text).toContain(value);
  }
  for (const value of ['店铺画像', '画像独有标题', '画像独有内容']) {
    expect(text).not.toContain(value);
  }
  expect(byTestId(root, 'detail-gallery')).toBeDefined();
  expect(
    fakeState.calls.filter(
      c => c[0] === 'request' && c[2] === '/v1/places/shops/s1',
    ),
  ).toHaveLength(1);
});

describe('店铺菜单取自商家菜单接口', () => {
  const path = '/v1/places/shops/m1';
  function serve(menu: unknown, status = 200) {
    for (const [url, data, code] of [
      [
        path,
        { id: 'm1', name: '测试店铺', profile: '## 招牌菜\n- **画像菜**：¥9' },
        200,
      ],
      [path + '/deals?limit=10', { items: [] }, 200],
      [path + '/branches?limit=10', { items: [] }, 200],
      [path + '/menu', menu, status],
    ] as const)
      fakeState.responses.set(`GET ${url}`, {
        status: code,
        body: JSON.stringify(data),
      });
  }

  it('按商家分类切换，价格按分换算，售罄不能加购，购物车按菜品 ID 计数', async () => {
    serve({
      categories: [
        { id: 'k1', name: '主食' },
        { id: 'k2', name: '饮品' },
      ],
      items: [
        {
          id: 'a',
          categoryId: 'k1',
          name: '热干面',
          priceCents: 650,
          tags: ['招牌'],
        },
        {
          id: 'b',
          categoryId: 'k1',
          name: '热干面',
          priceCents: 800,
          description: '加牛肉',
        },
        {
          id: 'c',
          categoryId: 'k2',
          name: '蛋酒',
          priceCents: 300,
          soldOut: true,
        },
        { id: 'd', categoryId: null, name: '小菜', priceCents: 200 },
      ],
    });
    const root = await render(<ShopDetailPage id="m1" />);
    let s = allText(root);
    for (const w of ['主食', '饮品', '其他', '6.5', '8', '招牌', '加牛肉'])
      expect(s).toContain(w);
    expect(s).not.toContain('画像菜');
    expect(s).not.toContain('蛋酒');
    const add = () =>
      root.findAll(
        n => n.props.accessibilityLabel === '添加热干面' && n.props.onPress,
      );
    act(() => add()[0]!.props.onPress());
    act(() => add()[1]!.props.onPress());
    expect(
      root.findAll(n => n.props.accessibilityLabel === '本店购物车，已选2份')
        .length,
    ).toBeGreaterThan(0);
    act(() =>
      root
        .findAll(
          n => n.props.testID === 'menu-section-k2' && n.props.onPress,
        )[0]!
        .props.onPress(),
    );
    s = allText(root);
    expect(s).toContain('蛋酒');
    expect(s).toContain('已售罄');
    expect(
      root.findAll(n => n.props.accessibilityLabel === '添加蛋酒'),
    ).toEqual([]);
  });

  it('没有商家菜单显示暂无菜品，不再从画像里解析', async () => {
    serve({ categories: [], items: [] });
    const s = allText(await render(<ShopDetailPage id="m1" />));
    expect(s).toContain('暂无菜品信息');
    expect(s).not.toContain('画像菜');
  });

  it('菜单加载失败可重试', async () => {
    serve(
      { error: { code: 'DEPENDENCY_UNAVAILABLE', message: '服务暂时不可用' } },
      503,
    );
    const root = await render(<ShopDetailPage id="m1" />);
    expect(allText(root)).toContain('菜单加载失败，点击重试');
    serve({
      categories: [],
      items: [{ id: 'x', name: '凉面', priceCents: 1000 }],
    });
    await act(async () => {
      root
        .findAll(
          n => n.props.testID === 'shop-menu-retry' && n.props.onPress,
        )[0]!
        .props.onPress();
      for (let i = 0; i < 4; i++)
        await new Promise<void>(r => setTimeout(r, 0));
    });
    const s = allText(root);
    expect(s).toContain('全部菜品');
    expect(s).toContain('凉面');
  });
});
