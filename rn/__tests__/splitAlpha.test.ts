import { splitAlpha } from '../src/theme';

describe('splitAlpha', () => {
  it('rgba 拆成不透明色和透明度(react-native-svg 的 Android stopColor 不认 alpha)', () => {
    expect(splitAlpha('rgba(63, 63, 63, 0.66)')).toEqual([
      'rgb(63, 63, 63)',
      0.66,
    ]);
    expect(splitAlpha('rgba(255,254,252,0)')).toEqual([
      'rgb(255, 254, 252)',
      0,
    ]);
  });
  it('不带透明度的写法原样返回、透明度 1', () => {
    expect(splitAlpha('#FAF8F5')).toEqual(['#FAF8F5', 1]);
    expect(splitAlpha('rgb(1, 2, 3)')).toEqual(['rgb(1, 2, 3)', 1]);
  });
});
