import { buddyLayout } from '../src/pages/discover/DiscoverPage';
import { buddyStyles } from '../src/pages/discover/CompactBuddyCard';
it.each([320, 375, 1080 / 2.625, 430])('宽%p按375稿整体等比', width => {
  const { scale, cell, inset, columns } = buddyLayout(width);
  expect(columns).toBe(1);
  expect(scale).toBeCloseTo(width / 375);
  expect(cell).toBeCloseTo(343 * scale);
  expect(inset).toBeCloseTo(16 * scale);
  const s = buddyStyles(scale);
  expect(s.card.minHeight).toBeCloseTo(72 * scale);
  expect(s.card.padding).toBeCloseTo(12 * scale);
  expect(s.copy.minHeight).toBeCloseTo(48 * scale);
  expect(s.name.fontSize).toBeCloseTo(14 * scale);
  expect(s.bio.lineHeight).toBeCloseTo(18 * scale);
  expect(s.follow.minWidth).toBeCloseTo(64 * scale);
  expect(s.level.width).toBeCloseTo(44 * 1.15 * scale);
});
it('宽屏沿用多列上限，不按整屏宽放大', () => {
  const l = buddyLayout(1200);
  expect(l.columns).toBeGreaterThan(1);
  expect(l.scale).toBeLessThanOrEqual(452 / 375);
});
