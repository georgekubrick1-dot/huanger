import {
  avatarInitial,
  formatPoints,
  memberLine,
} from '../src/pages/me/format';

describe('我的页格式化', () => {
  it('点数整数不带小数,小数一位,缺失为横线', () => {
    expect(formatPoints(820)).toBe('820');
    expect(formatPoints(12.345)).toBe('12.3');
    expect(formatPoints(-3)).toBe('0');
    expect(formatPoints(null)).toBe('—');
  });

  it('会员写到期日,过期或不是会员写开通会员', () => {
    const now = new Date(2026, 10, 9).getTime();
    const until = new Date(2026, 11, 31).getTime();
    expect(
      memberLine(
        {
          remaining: 1,
          daily: 1,
          usedToday: 0,
          isMember: true,
          memberUntil: until,
        },
        now,
      ),
    ).toBe('高级会员 · 2026-12-31 到期');
    expect(
      memberLine(
        {
          remaining: 1,
          daily: 1,
          usedToday: 0,
          isMember: true,
          memberUntil: now - 1,
        },
        now,
      ),
    ).toBe('普通用户 · 开通会员');
    expect(memberLine(null)).toBe('会员信息加载中');
  });

  it('头像占位取第一个字(含表情)', () => {
    expect(avatarInitial('晃友小王')).toBe('晃');
    expect(avatarInitial('😀abc')).toBe('😀');
    expect(avatarInitial('  ')).toBe('晃');
  });
});
