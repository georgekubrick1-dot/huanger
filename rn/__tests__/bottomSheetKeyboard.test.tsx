import React from 'react';
import { Keyboard, Platform, TextInput } from 'react-native';
import type { KeyboardEvent } from 'react-native';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { XhThemeProvider } from '../src/theme';
import { XhBottomSheet } from '../src/ui';
import { resetFakeHost } from '../src/testing/fakeHost';
import { byTestId, flatStyle } from './helpers';

beforeEach(resetFakeHost);

// 弹层里有输入框(如个人资料「地区 → 海外」):键盘弹起要把卡片抬到键盘上方,收起后复原。
it('底部弹层随软键盘抬起与复原', async () => {
  type Fn = (e: KeyboardEvent) => void;
  const listeners: Record<string, Fn> = {};
  const spy = jest
    .spyOn(Keyboard, 'addListener')
    .mockImplementation((name, fn) => {
      listeners[name] = fn;
      return { remove: () => delete listeners[name] } as never;
    });
  let t!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    t = ReactTestRenderer.create(
      <XhThemeProvider>
        <XhBottomSheet open onClose={() => {}} title="地区" testID="s">
          <TextInput testID="input" />
        </XhBottomSheet>
      </XhThemeProvider>,
    );
  });
  const pad = () => flatStyle(byTestId(t.root, 's')).paddingBottom as number;
  const base = pad();
  const root = byTestId(t.root, 's').parent!.parent!;
  act(() => root.props.onLayout({ nativeEvent: { layout: { height: 800 } } }));
  const show = Platform.OS === 'ios' ? 'keyboardWillShow' : 'keyboardDidShow';
  const hide = Platform.OS === 'ios' ? 'keyboardWillHide' : 'keyboardDidHide';
  act(() =>
    listeners[show]!({
      endCoordinates: { screenY: 500, height: 300 },
    } as KeyboardEvent),
  );
  expect(pad()).toBe(base + 300);
  act(() => listeners[hide]!({} as KeyboardEvent));
  expect(pad()).toBe(base);
  // 系统已把窗口缩到键盘上方(根视图底边 = 键盘顶边)时不重复抬
  act(() => root.props.onLayout({ nativeEvent: { layout: { height: 500 } } }));
  act(() =>
    listeners[show]!({
      endCoordinates: { screenY: 500, height: 300 },
    } as KeyboardEvent),
  );
  expect(pad()).toBe(base);
  act(() => t.unmount());
  expect(Object.keys(listeners)).toEqual([]);
  spy.mockRestore();
});
