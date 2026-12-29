import { levelLabel, normalizeLevelText } from '../src/biz/levelLabel';
import { membershipLook } from '../src/biz/membership';
import type { TrackInfo } from '../src/api';

/** 全站等级写法统一成「LN」(0.6.18)。rn/src 源码里的旧写法由 Kotlin `LevelLabelTest` 一并扫描。 */
describe('levelLabel', () => {
  it('写成 L3', () => {
    expect(levelLabel(0)).toBe('L0');
    expect(levelLabel(3)).toBe('L3');
    expect(levelLabel(7)).toBe('L7');
    expect(levelLabel(-1)).toBe('L0');
  });

  it('旧写法规范成 LN,别的不动', () => {
    for (const s of ['LV3', 'Lv.3', 'LV.3', 'Lv3', 'Lv 3']) {
      expect(normalizeLevelText(s)).toBe('L3');
    }
    expect(normalizeLevelText('干饭雷达升到 LV3、总等级升到 LV1')).toBe(
      '干饭雷达升到 L3、总等级升到 L1',
    );
    expect(normalizeLevelText('顶级·2')).toBe('顶级·2');
    expect(normalizeLevelText('Level 3')).toBe('Level 3');
  });

  it('会员展示规则都走 LN', () => {
    const t: TrackInfo = {
      code: 'DINING_RADAR',
      name: '干饭雷达',
      points: 6,
      level: 2,
      display: 'L2',
      nextGap: 6,
      active: true,
      thresholds: [1, 5, 12, 25, 43, 65, 100],
      maxLevelAt: null,
    } as TrackInfo;
    const out = [
      membershipLook.levelText(t),
      membershipLook.totalProgress(t),
      membershipLook.nextLevelText(t),
      membershipLook.totalProgress({
        ...t,
        level: 10,
        nextGap: null,
        display: '顶级·3',
      }),
    ];
    expect(out).toEqual([
      'L2',
      '距 L3 还差 6 分',
      '距 L3 还差 6 家店铺',
      'L10·6分',
    ]);
    for (const s of out) {
      expect(s).not.toMatch(/lv/i);
    }
  });
});

describe('L8~L10', () => {
  const t = {
    code: 'TOTAL',
    name: '总等级',
    points: 61000,
    level: 10,
    display: '顶级·1000',
    nextGap: null,
    thresholds: [100, 300, 800, 2000, 4500, 8000, 13000, 20000, 30000, 42000],
  } as unknown as TrackInfo;
  it('文字写 L8~L10,图也用 L8~L10 自己的(0.7.1.2)', () => {
    const { artLevel, medalAssetPath } = require('../src/biz/membership');
    expect(membershipLook.levelText(t)).toBe('L10');
    expect(membershipLook.totalProgress(t)).toBe('L10·61000分');
    expect(membershipLook.maxLevel(t)).toBe(10);
    expect(membershipLook.maxLevel({ ...t, thresholds: [] })).toBe(7);
    expect(membershipLook.totalProgress({ ...t, level: 8, nextGap: 5 })).toBe(
      '距 L9 还差 5 分',
    );
    for (const lv of [8, 9, 10]) {
      expect(artLevel(lv)).toBe(lv);
      expect(medalAssetPath('DINING_RADAR', lv, true)).toBe(
        `membership/dining-radar-l${lv}-lit.webp`,
      );
    }
    expect(artLevel(11)).toBe(10);
  });
});
