import { darkSemantic, semantic } from '../vendor/xianhuang/tokens';
import { MEMBER_BUTTON } from '../src/pages/membership/memberButtons';

/**
 * 会员中心按钮统一(0.6.18):主 / 次 / 文字三档的配色在深浅两套里都要够对比度(WCAG AA 正文 ≥ 4.5),
 * 尺寸只有两档、圆角统一。颜色直接取令牌,和 `memberButtonColors` 同一组字段。
 */
function lum(hex: string): number {
  const h = hex.replace('#', '');
  const f = (i: number) => {
    const c = parseInt(h.slice(i, i + 2), 16) / 255;
    return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
  };
  return 0.2126 * f(0) + 0.7152 * f(2) + 0.0722 * f(4);
}
function contrast(a: string, b: string): number {
  const la = lum(a);
  const lb = lum(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

describe('会员中心按钮', () => {
  for (const [scheme, s] of [
    ['浅色', semantic],
    ['深色', darkSemantic],
  ] as const) {
    const c = s.color;
    it(`${scheme}:主按钮、次按钮、文字按钮对比度 ≥ 4.5`, () => {
      expect(contrast(c.text.inverse, c.brand.strong)).toBeGreaterThanOrEqual(
        4.5,
      );
      expect(
        contrast(c.brand.onSoft, c.background.accentSoft),
      ).toBeGreaterThanOrEqual(4.5);
      // 文字按钮落在卡片面上
      expect(contrast(c.link, c.surface.default)).toBeGreaterThanOrEqual(4.5);
    });
  }

  it('两档尺寸、统一圆角与字重', () => {
    expect(MEMBER_BUTTON.radius).toBe(12);
    expect(MEMBER_BUTTON.md.height).toBe(44);
    expect(MEMBER_BUTTON.sm.height).toBe(32);
    expect(MEMBER_BUTTON.fontWeight).toBe('600');
  });
});
