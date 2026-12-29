import React from 'react';
import { Text } from 'react-native';
import Renderer, { act } from 'react-test-renderer';
import { CompactBuddyCard } from '../src/pages/discover/CompactBuddyCard';
import {
  discoverColors,
  useDiscoverAppearance,
} from '../src/pages/discover/appearance';
import { MiniAppearanceContext, useMini } from '../src/ui/miniapp';
import { XhThemeProvider } from '../src/theme';
import { byTestId, flatStyle, pressable } from './helpers';

describe.each(['light', 'dark'] as const)('%s 关注与空简介回归', scheme => {
  it.each([undefined, null, '', ' \n\t ', '真实简介', '  真实简介  '])(
    '简介%p按规则显示第二行',
    async bio => {
      for (const state of [
        'off',
        'on',
        'busy-off',
        'busy-on',
        'self',
      ] as const) {
        const on = state === 'on' || state === 'busy-on';
        const busy = state.startsWith('busy');
        let tree!: Renderer.ReactTestRenderer;
        await act(async () => {
          tree = Renderer.create(
            <XhThemeProvider scheme={scheme}>
              <CompactBuddyCard
                id="u"
                name="用户"
                bio={bio}
                avatarUrl={null}
                tags={['Lv.0']}
                onPress={jest.fn()}
                testID="state"
                follow={
                  state === 'self'
                    ? undefined
                    : {
                        on,
                        busy,
                        label: on ? '已关注' : '关注',
                        onPress: jest.fn(),
                      }
                }
              />
            </XhThemeProvider>,
          );
        });
        const expected = bio?.trim() ? bio : '他还没有编写个性签名';
        const copy = tree.root
          .findAllByType(Text)
          .find(n => n.props.children === expected)!;
        expect(copy.props.numberOfLines).toBe(1);
        expect(flatStyle(copy)).toMatchObject({
          minHeight: 18,
          lineHeight: 18,
          fontSize: 12,
        });
        expect(copy.props.children).toBe(expected);
        expect(flatStyle(byTestId(tree.root, 'state-card')).minHeight).toBe(72);
        const icons = tree.root.findAll(n => n.props.name === 'plus');
        expect(icons).toHaveLength(state !== 'self' && !on ? 1 : 0);
        if (icons.length)
          expect(icons[0]!.props).toMatchObject({ size: 12, color: '#FD6715' });
        if (state !== 'self') {
          const button = pressable(tree.root, 'state-follow');
          expect(button.props.disabled).toBe(busy);
          expect(button.props.accessibilityState).toEqual({
            selected: on,
            busy,
          });
          expect(flatStyle(button)).toMatchObject({
            minWidth: 64,
            minHeight: 44,
            flexDirection: 'row',
          });
        }
        await act(async () => tree.unmount());
      }
    },
  );
});

function Probe({ id }: { id: string }) {
  const m = useMini();
  return <Text testID={id}>{m.color.surface}</Text>;
}
function Local() {
  const m = useDiscoverAppearance();
  return (
    <MiniAppearanceContext.Provider value={m}>
      <Probe id="inside" />
    </MiniAppearanceContext.Provider>
  );
}

it('发现局部令牌不泄漏给同根的其他页面组件', async () => {
  let tree!: Renderer.ReactTestRenderer;
  await act(async () => {
    tree = Renderer.create(
      <XhThemeProvider scheme="dark">
        <Probe id="before" />
        <Local />
        <Probe id="after" />
      </XhThemeProvider>,
    );
  });
  expect(byTestId(tree.root, 'inside').props.children).toBe(
    discoverColors.dark.surface,
  );
  expect(byTestId(tree.root, 'before').props.children).toBe(
    byTestId(tree.root, 'after').props.children,
  );
  expect(byTestId(tree.root, 'after').props.children).not.toBe(
    discoverColors.dark.surface,
  );
  await act(async () => tree.unmount());
});

it.each(['light', 'dark'] as const)(
  '%s 紧凑卡保持几何、长文案截断和独立关注触点',
  async scheme => {
    const open = jest.fn();
    const follow = jest.fn();
    const name = '很长的晃友昵称'.repeat(8);
    const bio = '很长的简介'.repeat(20);
    let tree!: Renderer.ReactTestRenderer;
    await act(async () => {
      tree = Renderer.create(
        <XhThemeProvider scheme={scheme}>
          <CompactBuddyCard
            id="u"
            name={name}
            bio={bio}
            avatarUrl={null}
            tags={['Lv.12']}
            onPress={open}
            follow={{ label: '已关注', on: true, busy: true, onPress: follow }}
            testID="buddy"
          />
        </XhThemeProvider>,
      );
    });
    expect(flatStyle(byTestId(tree.root, 'buddy-card'))).toMatchObject({
      minHeight: 72,
      padding: 12,
      borderRadius: 12,
      backgroundColor: discoverColors[scheme].surface,
    });
    for (const text of [name, bio]) {
      expect(
        tree.root.findAllByType(Text).find(n => n.props.children === text)
          ?.props.numberOfLines,
      ).toBe(1);
    }
    const button = pressable(tree.root, 'buddy-follow');
    expect(button.props.disabled).toBe(true);
    expect(button.props.accessibilityState).toMatchObject({
      selected: true,
      busy: true,
    });
    expect(flatStyle(button)).toMatchObject({ minHeight: 44, minWidth: 64 });
    await act(async () => pressable(tree.root, 'buddy').props.onPress());
    expect(open).toHaveBeenCalledTimes(1);
    expect(follow).not.toHaveBeenCalled();
    await act(async () => tree.unmount());
  },
);
