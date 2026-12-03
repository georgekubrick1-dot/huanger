import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { GalleryPage } from '../src/pages/gallery/GalleryPage';
import { useMini } from '../src/ui/miniapp';
import { XhThemeProvider, getXhTheme } from '../src/theme';
import type { ColorScheme } from '../src/theme';
import {
  ErrorState,
  NetImage,
  PagerFooter,
  XhButton,
  XhDialog,
  XhPagedList,
  XhRefreshControl,
  XhTopBar,
} from '../src/ui';
import { BizError, usePager } from '../src/api';
import type { PageState } from '../src/api';
import { fakeEvents, fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText, byTestId, flatStyle, pressable } from './helpers';

beforeEach(resetFakeHost);

async function render(el: React.ReactElement, scheme?: ColorScheme) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(
      <XhThemeProvider scheme={scheme}>{el}</XhThemeProvider>,
    );
  });
  return tree;
}

const text = (t: ReactTestRenderer.ReactTestRenderer) => allText(t.root);

describe('组件画廊', () => {
  it.each(['light', 'dark'] as const)(
    '%s 一屏画出全部组件(快照)',
    async scheme => {
      const tree = await render(<GalleryPage scheme={scheme} />);
      const s = text(tree);
      for (const word of [
        '主按钮',
        '老字号',
        '宝藏店铺',
        '我的收藏',
        '巷子里的热干面',
        '黄鹤楼',
        '江城一日',
        '查看路线详情',
        '还没有收藏的店铺',
        '网络不通，请检查网络后重试',
        '加载失败，点击重试',
        '没有更多了',
      ]) {
        expect(s).toContain(word);
      }
      expect(flatStyle(byTestId(tree.root, 'gallery'))).toMatchObject({
        backgroundColor: getXhTheme(scheme).colors.background.page,
      });
      expect(tree.toJSON()).toMatchSnapshot();
    },
  );

  it('跟随宿主:宿主推深色后整页当场换', async () => {
    const tree = await render(<GalleryPage />);
    const bg = () => flatStyle(byTestId(tree.root, 'gallery')).backgroundColor;
    expect(bg()).toBe('#FAF8F5');
    await act(async () => fakeEvents.scheme.emit('dark'));
    expect(bg()).toBe('#292929');
    expect(text(tree)).toContain('组件画廊 · 深色');
  });

  it('颜色只从令牌取:画廊里出现的颜色都在当前 scheme 的 semantic 颜色里(或由它派生的半透明)', async () => {
    for (const scheme of ['light', 'dark'] as const) {
      const tree = await render(<GalleryPage scheme={scheme} />);
      const palette = new Set<string>();
      const walk = (o: unknown) => {
        if (typeof o === 'string') palette.add(o.toUpperCase());
        else if (o && typeof o === 'object') Object.values(o).forEach(walk);
      };
      walk(getXhTheme(scheme).colors);
      // 小程序令牌层(src/ui/miniapp.ts,宝藏店铺卡等按设计稿取色)也算令牌
      let mini: unknown;
      const Probe = () => {
        mini = useMini();
        return null;
      };
      await render(<Probe />, scheme);
      walk(mini);
      const used = new Set<string>();
      for (const n of tree.root.findAll(x => x.props.style != null)) {
        const st = flatStyle(n);
        for (const k of [
          'color',
          'backgroundColor',
          'borderColor',
          'borderTopColor',
          'borderBottomColor',
        ]) {
          const v = st[k];
          if (typeof v === 'string' && v.startsWith('#'))
            used.add(v.toUpperCase());
        }
      }
      const stray = [...used].filter(c => !palette.has(c));
      expect(stray).toEqual([]);
    }
  });
});

describe('关键行为', () => {
  it('头像:没图或图加载失败一律画设计库默认头像 avatar-fallback,不写名字首字', async () => {
    const { Avatar } = require('../src/ui');
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <Avatar url={null} name="晃友小王" size={44} testID="a1" />
          <Avatar url="https://x/a.png" name="晃友小李" size={30} testID="a2" />
        </XhThemeProvider>,
      );
    });
    expect(allText(tree.root)).not.toContain('晃');
    const a1 = byTestId(tree.root, 'a1');
    expect(
      a1.findAll(n => n.props.testID === 'avatar-fallback').length,
    ).toBeGreaterThan(0);
    const a2 = byTestId(tree.root, 'a2');
    expect(a2.findAll(n => n.props.testID === 'avatar-fallback')).toHaveLength(
      0,
    );
    await act(async () => byTestId(tree.root, 'a2-img').props.onError());
    const after = byTestId(tree.root, 'a2').findAll(
      n => n.props.testID === 'avatar-fallback',
    );
    expect(after.length).toBeGreaterThan(0);
    await act(async () => tree.unmount());
  });

  it('XhRefreshControl 把 ScrollView 塞进来的列表和外层 style 原样转交(安卓上列表是它的 children)', async () => {
    const { RefreshControl, Text } = require('react-native');
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          {React.cloneElement(
            <XhRefreshControl refreshing={false} onRefresh={() => {}} />,
            { style: { flex: 1 } } as object,
            <Text>列表</Text>,
          )}
        </XhThemeProvider>,
      );
    });
    const rc = tree.root.findByType(RefreshControl);
    expect(rc.props.style).toEqual({ flex: 1 });
    expect(rc.props.children).toBeDefined();
    await act(async () => tree.unmount());
  });
  it('顶栏返回默认走 nav.back(原生桥 goBack)', async () => {
    const tree = await render(<XhTopBar title="标题" />);
    await act(async () =>
      tree.root
        .findAll(
          n =>
            n.props.accessibilityLabel === '返回' &&
            typeof n.props.onPress === 'function',
        )[0]!
        .props.onPress({ stopPropagation: () => {} }),
    );
    expect(fakeState.calls).toContainEqual(['goBack']);
  });

  it('按钮忙时不响应,主按钮深浅两套都是 brand.strong 白字', async () => {
    const onPress = jest.fn();
    const tree = await render(
      <XhButton label="提交" busy onPress={onPress} testID="b" />,
      'dark',
    );
    const btn = byTestId(tree.root, 'b');
    expect(btn.props.accessibilityState).toMatchObject({
      disabled: true,
      busy: true,
    });
    expect(flatStyle(btn).backgroundColor).toBe(
      getXhTheme('dark').colors.brand.strong,
    );
  });

  it('网络图片失败后自动重试 1 次,重试也失败才留占位底和那句话、回调一次 onLoadError', async () => {
    const onLoadError = jest.fn();
    const tree = await render(
      <NetImage
        url="https://x/y.jpg?sig=a%2Bb"
        fallback="暂无图片"
        testID="img"
        onLoadError={onLoadError}
      />,
    );
    expect(text(tree)).not.toContain('暂无图片');
    // 地址原样交给 Image,不把 %2B 解码
    expect(byTestId(tree.root, 'img-img').props.source).toEqual({
      uri: 'https://x/y.jpg?sig=a%2Bb',
    });
    const img = () =>
      tree.root.findAll(
        n =>
          n.props.testID === 'img-img' && typeof n.props.onError === 'function',
      )[0]!;
    await act(async () => img().props.onError());
    // 第一次失败:还不算失败,图还挂着,等重试
    expect(text(tree)).not.toContain('暂无图片');
    expect(onLoadError).not.toHaveBeenCalled();
    await act(() => new Promise<void>(r => setTimeout(r, 650)));
    expect(img().props.source).toEqual({ uri: 'https://x/y.jpg?sig=a%2Bb' });
    await act(async () => img().props.onError());
    expect(text(tree)).toContain('暂无图片');
    expect(onLoadError).toHaveBeenCalledTimes(1);
    expect(onLoadError).toHaveBeenCalledWith('https://x/y.jpg?sig=a%2Bb');
  });

  it('网络图片重试成功就不算失败', async () => {
    const onLoadError = jest.fn();
    const tree = await render(
      <NetImage
        url="https://x/z.jpg"
        fallback="暂无图片"
        testID="img"
        onLoadError={onLoadError}
      />,
    );
    await act(async () => byTestId(tree.root, 'img-img').props.onError());
    await act(() => new Promise<void>(r => setTimeout(r, 650)));
    expect(byTestId(tree.root, 'img-img')).toBeTruthy();
    expect(text(tree)).not.toContain('暂无图片');
    expect(onLoadError).not.toHaveBeenCalled();
  });

  it('错误态显示 Compose 同款文案,点重新加载回调', async () => {
    const retry = jest.fn();
    const tree = await render(
      <ErrorState
        error={new BizError(404, 'NOT_FOUND', 'x')}
        onRetry={retry}
      />,
    );
    expect(text(tree)).toContain('内容不存在或已下架');
    await act(async () =>
      tree.root
        .findAll(
          n =>
            n.props.accessibilityLabel === '重新加载' &&
            typeof n.props.onPress === 'function',
        )[0]!
        .props.onPress(),
    );
    expect(retry).toHaveBeenCalled();
  });

  it('列表末尾:出错点击重试', async () => {
    const retry = jest.fn();
    const st: PageState<number> = {
      items: [1],
      loading: false,
      refreshing: false,
      endReached: false,
      error: new BizError(0, 'NETWORK', ''),
      total: null,
      note: null,
    };
    const tree = await render(<PagerFooter state={st} onRetry={retry} />);
    await act(async () => pressable(tree.root, 'pager-retry').props.onPress());
    expect(retry).toHaveBeenCalled();
  });

  it('对话框带输入:确认拿到去掉空白的字', async () => {
    const onConfirm = jest.fn();
    const tree = await render(
      <XhDialog
        open
        onClose={() => {}}
        title="取消招募？"
        confirmLabel="取消招募"
        danger
        input={{ placeholder: '原因' }}
        onConfirm={onConfirm}
      />,
    );
    await act(async () =>
      tree.root
        .findAll(
          n =>
            n.props.testID === 'dialog-input' &&
            typeof n.props.onChangeText === 'function',
        )[0]!
        .props.onChangeText('  下雨了 '),
    );
    await act(async () =>
      pressable(tree.root, 'dialog-confirm').props.onPress(),
    );
    expect(onConfirm).toHaveBeenCalledWith('下雨了');
    const confirm = byTestId(tree.root, 'dialog-confirm');
    expect(
      flatStyle(
        confirm.findAll(
          n => n.props.children === '取消招募' && typeof n.type === 'string',
        )[0]!,
      ).color,
    ).toBe(getXhTheme('light').colors.status.danger.onLight);
  });

  it('分页列表:首屏取第一页、空态、到底', async () => {
    fakeState.responses.set('GET /v1/x?limit=20', {
      status: 200,
      body: '{"items":[]}',
    });
    const { api } = require('../src/api');
    function List() {
      const { pager, state } = usePager<number>(
        (c, l) =>
          api.get(`/v1/x?limit=${l}`).then((w: { items: number[] }) => ({
            items: w.items,
            nextCursor: null,
          })),
        [],
      );
      return (
        <XhPagedList
          pager={pager}
          state={state}
          renderItem={() => null}
          keyOf={n => String(n)}
          emptyText="空空如也"
        />
      );
    }
    const tree = await render(<List />);
    await act(async () => new Promise<void>(r => setTimeout(r, 0)));
    expect(text(tree)).toContain('空空如也');
    expect(fakeState.calls).toEqual([
      ['request', 'GET', '/v1/x?limit=20', null],
    ]);
    await act(async () => tree.unmount());
  });
});
