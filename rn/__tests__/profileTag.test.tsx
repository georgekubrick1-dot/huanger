import { stretchTagPath } from '../src/ui/ProfileTag';

const D = 'M9 1C20 1 30 1 33 1L46 9Z';
const xs = (d: string) =>
  (d.match(/-?\d*\.?\d+/g) ?? []).map(Number).filter((_, i) => i % 2 === 0);

describe('ProfileTag 手绘框自适应', () => {
  it('框宽跟着标签走:照设计库 tag-* 素材整体横向拉伸(圆头一起拉)', () => {
    for (const w of [40, 80, 160]) {
      const x = xs(stretchTagPath(D, w, 18.3273));
      expect(x[0]).toBeCloseTo((9 * w) / 47, 1);
      expect(Math.max(...x)).toBeCloseTo((46 * w) / 47, 1);
    }
  });
  it('高度变化时 y 等比缩放', () => {
    const d = stretchTagPath('M0 18.3273Z', 47, 36.6546);
    expect(d).toBe('M0.00 36.65Z');
  });
});

describe('ProfileTag 设计稿插画', () => {
  const { tagArt } = require('../src/ui/ProfileTag');
  it('设计稿有插画的标签取到插画,别名映射到稿里同义标签,没有插画的只画字', () => {
    expect(tagArt('慢悠悠')?.length).toBeGreaterThan(0);
    expect(tagArt('女生')?.length).toBeGreaterThan(0);
    expect(tagArt('男生')).toBe(tagArt('男'));
    expect(tagArt('咖啡控')).toBe(tagArt('咖啡仙人'));
    expect(tagArt('热干面')).toBeUndefined();
    expect(tagArt('a专业代打')).toBeUndefined();
  });
});
