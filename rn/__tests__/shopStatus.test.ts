import { businessStatus, meters } from '../src/pages/details/shopStatus';
const at = (s: string) => Date.parse(s + '+08:00');
test('区分开门、打烊、时段边界与日期特例', () => {
  const h = '周一至周日 06:30-21:00 2026-02-15至2026-02-19 周一至周日 全天关闭';
  expect(businessStatus(h, at('2026-11-18T06:30'))).toBe('营业中');
  expect(businessStatus(h, at('2026-11-18T21:00'))).toBe('已打烊');
  expect(businessStatus(h, at('2026-02-18T12:00'))).toBe('已打烊');
  expect(businessStatus('周五 22:00-02:00', at('2026-11-21T01:30'))).toBe(
    '营业中',
  );
  expect(businessStatus('节假日另行通知')).toBe('营业状态未知');
});
test('同坐标系直线距离，不混淆经纬度', () => {
  expect(meters({ lat: 30, lng: 114 }, { lat: 30.01, lng: 114 })).toBe(1112);
  expect(meters({ lat: 100, lng: 114 }, { lat: 30, lng: 114 })).toBeNull();
});
