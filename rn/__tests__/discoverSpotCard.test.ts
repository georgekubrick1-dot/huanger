import type { SpotItem } from '../src/api';
import { miniSpot, scenicCategory } from '../src/pages/discover/miniModels';

const spot = (over: Partial<SpotItem>): SpotItem => ({
  type: 'Scenic',
  id: 'sc1',
  name: '黄鹤楼公园',
  coverUrl: null,
  rating: null,
  level: '5A',
  category: null,
  district: '武昌区',
  address: '蛇山西坡特1号',
  distanceM: null,
  isFree: true,
  ...over,
});

describe('宝藏机位卡标签', () => {
  it('地点服务的英文类别换成中文', () => {
    expect(miniSpot(spot({ category: 'landmark' })).tags).toEqual([
      '5A',
      '地标',
      '免费',
    ]);
    expect(scenicCategory('park')).toBe('公园');
    expect(scenicCategory('nature')).toBe('自然风光');
    expect(scenicCategory('building')).toBe('建筑');
    expect(scenicCategory('museum')).toBe('博物馆');
  });

  it('没列出的英文值不显示,本来就是中文的照旧', () => {
    expect(miniSpot(spot({ category: 'other', isFree: false })).tags).toEqual([
      '5A',
    ]);
    expect(scenicCategory('历史古迹')).toBe('历史古迹');
    expect(scenicCategory('  ')).toBeNull();
    expect(scenicCategory(null)).toBeNull();
  });
});
