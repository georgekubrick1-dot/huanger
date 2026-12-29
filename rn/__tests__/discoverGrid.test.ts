import {
  cardCell,
  cardColumns,
  shopGrid,
} from '../src/pages/discover/DiscoverPage';

describe('发现页店铺网格', () => {
  it('手机双列随屏幕宽度平分，左右只保留16边距', () => {
    expect(shopGrid(360)).toEqual({ columns: 2, cell: 159 });
    expect(shopGrid(411)).toEqual({ columns: 2, cell: 184.5 });
    for (const width of [320, 375, 390, 411, 430, 480]) {
      const { columns, cell } = shopGrid(width);
      expect(columns).toBe(2);
      expect(cell * 2 + 10 + 32).toBeCloseTo(width);
    }
  });

  it('宽屏按每列 165 多放几列,列宽平分铺满,右边不留空', () => {
    for (const w of [600, 768, 900, 1280]) {
      const { columns, cell } = shopGrid(w);
      expect(columns).toBeGreaterThan(2);
      expect(cell).toBeLessThanOrEqual(165 * 1.2);
      expect(columns * cell + (columns - 1) * 10).toBeCloseTo(w - 32);
    }
    expect(shopGrid(768).columns).toBe(4);
  });
});

describe('发现页路线、晃友列表', () => {
  it('手机竖屏一列,宽屏按每列最多 420 多放', () => {
    expect(cardColumns(360)).toBe(1);
    expect(cardColumns(411)).toBe(1);
    expect(cardColumns(768)).toBe(2);
    expect(cardColumns(1280)).toBe(3);
    // 两列铺满:2 × 格宽 + 10 间距 = 768 - 32
    expect(cardCell(768, 2) * 2 + 10).toBeCloseTo(736);
  });
});
