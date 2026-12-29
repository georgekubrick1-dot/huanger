import fs from 'fs';
import path from 'path';
const source = fs.readFileSync(
  path.join(__dirname, '../src/pages/discover/DiscoverPage.tsx'),
  'utf8',
);
describe('发现首卡间距回归', () => {
  it('各分类共用排序条下18dp，无店铺附加空白', () => {
    expect(source).toContain('paddingVertical: 18');
    expect(source).toContain('shopHeader: { paddingBottom: 0 }');
    for (const id of [
      'discover-sort',
      'discover-spot-sort',
      'discover-route-sort',
      'discover-people-sort',
    ])
      expect(source).toContain(`testID="${id}"`);
  });
  it('路线排序下面直接接卡片，不再有列表头', () => {
    const header = source.slice(
      source.indexOf('function RouteListHead'),
      source.indexOf('export const ASK_ROUTE_LABEL'),
    );
    expect(header).not.toContain('testID="discover-route-head"');
    expect(header).toContain('testID="discover-route-sort"');
  });
  it('多列列表显式取消header与首行之间的默认gap', () => {
    expect(source).toContain('noGap: { gap: 0 }');
    // 店铺、机位、路线、晃友四个列表
    expect(source.match(/contentStyle=.*styles.noGap/g)).toHaveLength(4);
  });
});
