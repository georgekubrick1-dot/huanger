import React, { useState } from 'react';
import { StyleSheet, Text } from 'react-native';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { SafeAreaProvider } from 'react-native-safe-area-context';
import { GestureHandlerRootView } from 'react-native-gesture-handler';
import { SAFE_AREA_FALLBACK_MS, withRnRoot } from '../src/RnRoot';
import { getXhTheme } from '../src/theme';
import { rnPageBackground, planLightPage } from '../src/theme/pageBackground';
import { planLook, PlanBackdrop } from '../src/pages/plan/PlanTimelineParts';
import { useBiz } from '../src/theme';
import { fakeEvents, fakeState, resetFakeHost } from '../src/testing/fakeHost';

declare const __dirname: string;

// Only the gesture native view is substituted. SafeAreaProvider keeps its real
// null-insets gate, so the test exercises the period before children can mount.
jest.mock('react-native-gesture-handler', () => ({
  GestureHandlerRootView: require('react-native').View,
}));

beforeEach(resetFakeHost);
let tree: ReactTestRenderer.ReactTestRenderer;
afterEach(async () => {
  if (tree) await act(async () => tree.unmount());
});

function measureSafeArea() {
  const native = tree.root.find(
    node => typeof node.type === 'string' && !!node.props.onInsetsChange,
  );
  native.props.onInsetsChange({
    nativeEvent: {
      frame: { x: 0, y: 24, width: 360, height: 700 },
      insets: { top: 0, right: 0, bottom: 0, left: 0 },
    },
  });
}

function expectBackground(scheme: 'light' | 'dark', name?: string) {
  const expected = rnPageBackground(getXhTheme(scheme), name);
  for (const type of [GestureHandlerRootView, SafeAreaProvider]) {
    expect(
      StyleSheet.flatten(tree.root.findByType(type).props.style)
        .backgroundColor,
    ).toBe(expected);
  }
}

it.each(['dark', 'light'] as const)(
  '%s 首帧在真实安全区测量前就有主题底,不使用窗口级 initialMetrics',
  async scheme => {
    fakeState.scheme = scheme;
    const Page = jest.fn(() => <Text>内容</Text>);
    const Root = withRnRoot(Page);
    await act(async () => {
      tree = ReactTestRenderer.create(<Root />);
    });
    expect(Page).not.toHaveBeenCalled();
    expectBackground(scheme);
    expect(
      tree.root.findByType(SafeAreaProvider).props.initialMetrics,
    ).toBeUndefined();
    await act(async () => measureSafeArea());
    expect(Page).toHaveBeenCalled();
    expectBackground(scheme);
  },
);

describe('安全区测量丢失兜底', () => {
  beforeEach(() => jest.useFakeTimers());
  afterEach(() => jest.useRealTimers());

  it('insets 事件一直不来时,超时后用窗口级 metrics 挂载页面而不是永久白屏', async () => {
    const Page = jest.fn(() => <Text>内容</Text>);
    const Root = withRnRoot(Page);
    await act(async () => {
      tree = ReactTestRenderer.create(<Root />);
    });
    await act(async () => {
      jest.advanceTimersByTime(SAFE_AREA_FALLBACK_MS - 1);
    });
    expect(Page).not.toHaveBeenCalled();
    await act(async () => {
      jest.advanceTimersByTime(1);
    });
    expect(Page).toHaveBeenCalled();
    expect(tree.root.findByType(Text).props.children).toBe('内容');
    expect(
      tree.root.findByType(SafeAreaProvider).props.initialMetrics,
    ).toBeDefined();
    expectBackground('light');
    // 兜底后真实测量照常到达,不重挂页面
    const calls = Page.mock.calls.length;
    await act(async () => measureSafeArea());
    expect(tree.root.findByType(Text).props.children).toBe('内容');
    expect(Page.mock.calls.length).toBeGreaterThanOrEqual(calls);
  });

  it('测量按时到达后不再触发兜底,页面不被重挂', async () => {
    let mounts = 0;
    function Page() {
      useState(() => mounts++);
      return <Text>内容</Text>;
    }
    const Root = withRnRoot(Page);
    await act(async () => {
      tree = ReactTestRenderer.create(<Root />);
    });
    await act(async () => measureSafeArea());
    await act(async () => {
      jest.advanceTimersByTime(SAFE_AREA_FALLBACK_MS * 3);
    });
    expect(mounts).toBe(1);
    expect(
      tree.root.findByType(SafeAreaProvider).props.initialMetrics,
    ).toBeUndefined();
  });
});

it('原生业务过渡令牌与 RN 正本一致,不使用聊天纯黑底', () => {
  const fs = require('node:fs');
  const path = require('node:path');
  const native = fs.readFileSync(
    path.resolve(
      __dirname,
      '../../app/src/main/java/ai/xianhuang/agent/rn/RnPageColors.kt',
    ),
    'utf8',
  );
  const xh = fs.readFileSync(
    path.resolve(
      __dirname,
      '../../app/src/main/java/ai/xianhuang/agent/ui/biz/XhTheme.kt',
    ),
    'utf8',
  );
  const color = (source: string, key: string) => {
    const match = source.match(
      new RegExp(`val ${key} = Color\\(0xFF([0-9A-Fa-f]{6})\\)`),
    );
    expect(match).not.toBeNull();
    return `#${match![1]}`.toUpperCase();
  };
  expect(native).toContain('val PageLight = XhColors.Page');
  expect(color(xh, 'Page')).toBe(
    getXhTheme('light').colors.background.page.toUpperCase(),
  );
  expect(color(native, 'PageDark')).toBe(
    getXhTheme('dark').colors.background.page.toUpperCase(),
  );
  expect(color(native, 'PlanLight')).toBe(planLightPage);
  expect(color(native, 'PlanDark')).toBe(
    rnPageBackground(getXhTheme('dark'), 'XhPlan'),
  );
  expect(getXhTheme('dark').colors.background.page).toBe('#292929');
});

it('安排 root 在测量前及主题切换时与 PlanBackdrop 实底一致,不改最终窗影底', async () => {
  let look!: ReturnType<typeof planLook>;
  function Page() {
    look = planLook(useBiz());
    return <PlanBackdrop />;
  }
  const Root = withRnRoot(Page, 'XhPlan');
  await act(async () => {
    tree = ReactTestRenderer.create(<Root />);
  });
  expectBackground('light', 'XhPlan');
  await act(async () => measureSafeArea());
  expect(look.page).toBe('#FCF8F3');
  for (const scheme of ['dark', 'light'] as const) {
    await act(async () => fakeEvents.scheme.emit(scheme));
    expectBackground(scheme, 'XhPlan');
    if (scheme === 'dark') {
      // 深色过渡底是「首帧前防闪底」= 窗影图底部实色,不是页面设计实底 planLook.page(#232323,被图盖住)。
      expect(rnPageBackground(getXhTheme('dark'), 'XhPlan')).toBe('#121212');
    } else {
      expect(look.page).toBe(rnPageBackground(getXhTheme(scheme), 'XhPlan'));
    }
  }
});

it('等待安全区时也响应主题;挂载后深浅变化和属性刷新保留页面状态', async () => {
  let mounts = 0;
  let changeDraft!: (value: string) => void;
  function Page({ refresh }: { refresh: number }) {
    const [draft, setDraft] = useState(() => {
      mounts++;
      return '初稿';
    });
    changeDraft = setDraft;
    return <Text>{`${refresh}:${draft}`}</Text>;
  }
  const Root = withRnRoot(Page);
  await act(async () => {
    tree = ReactTestRenderer.create(<Root refresh={0} />);
  });
  expect(mounts).toBe(0);
  await act(async () => fakeEvents.scheme.emit('dark'));
  expectBackground('dark');
  await act(async () => measureSafeArea());
  await act(async () => changeDraft('未提交输入'));
  for (const scheme of ['light', 'dark', 'light'] as const) {
    await act(async () => fakeEvents.scheme.emit(scheme));
    expectBackground(scheme);
    expect(mounts).toBe(1);
    expect(tree.root.findByType(Text).props.children).toBe('0:未提交输入');
  }
  await act(async () => tree.update(<Root refresh={1} />));
  expect(mounts).toBe(1);
  expect(tree.root.findByType(Text).props.children).toBe('1:未提交输入');
});
