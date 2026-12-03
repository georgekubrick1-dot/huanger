import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { ProfileLevelBadge, levelBadgeA11yLabel } from '../src/pages/me/design';
import { XhThemeProvider } from '../src/theme';
import { byTestId } from './helpers';

// 0.6.16.1 新用户真机：个人主页徽章画面是 L0，读屏却读「…L1，已点亮」（勋章图只有 L1-L7，L0 借了 L1 的图）
async function render(level: number) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(
      <XhThemeProvider>
        <ProfileLevelBadge level={level} />
      </XhThemeProvider>,
    );
  });
  return tree;
}

describe('ProfileLevelBadge 无障碍', () => {
  it('L0 只朗读「总等级 L0」，借用的 L1 勋章图不进读屏', async () => {
    const tree = await render(0);
    expect(
      byTestId(tree.root, 'profile-level-badge').props.accessibilityLabel,
    ).toBe('总等级 L0');
    const medal = byTestId(tree.root, 'profile-level-medal');
    expect(medal.props.importantForAccessibility).toBe('no-hide-descendants');
    expect(medal.props.accessibilityElementsHidden).toBe(true);
    await act(async () => tree.unmount());
  });

  it('L3 照常朗读总等级', async () => {
    const tree = await render(3);
    expect(
      byTestId(tree.root, 'profile-level-badge').props.accessibilityLabel,
    ).toBe('总等级 L3');
    // 0.7.1.2 起 L1~L7 也用 APK assets 里的 Figma 新稿小图,不再走设计库旧稿
    expect(byTestId(tree.root, 'profile-level-medal-l3').props.source).toEqual({
      uri: 'asset:/membership/total-level-l3-small-lit.webp',
    });
    await act(async () => tree.unmount());
  });

  // 0.7.1 r2(PKD130):画面 L10,旁边还有一个节点念「闲晃总等级 L7，已点亮」(设计库 Medal 拿图名当朗读,图只到 L7)
  it('L10 只朗读「总等级 L10」，整枚徽章里没有任何 L7 / 已点亮的朗读', async () => {
    const tree = await render(10);
    expect(
      byTestId(tree.root, 'profile-level-badge').props.accessibilityLabel,
    ).toBe('总等级 L10');
    const labels = tree.root
      .findAll(n => typeof n.props.accessibilityLabel === 'string')
      .map(n => n.props.accessibilityLabel as string);
    expect(labels.every(l => l === '总等级 L10')).toBe(true);
    expect(labels.join()).not.toMatch(/L7|已点亮/);
    // 0.7.1.2 起 L10 用自己的图(APK assets 里的 26px 小图)
    const medal = byTestId(tree.root, 'profile-level-medal-l10');
    expect(medal.props.source).toEqual({
      uri: 'asset:/membership/total-level-l10-small-lit.webp',
    });
    await act(async () => tree.unmount());
  });

  it('读屏的「总等级」按宿主给的 App 语言写，等级照实际值', () => {
    expect(levelBadgeA11yLabel(10, 'Overall level')).toBe('Overall level L10');
    expect(levelBadgeA11yLabel(8, '總等級')).toBe('總等級 L8');
    expect(levelBadgeA11yLabel(10, '')).toBe('总等级 L10');
    expect(levelBadgeA11yLabel(10, undefined)).toBe('总等级 L10');
  });
});
