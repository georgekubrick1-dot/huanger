import type { Points } from '../../bridge/host';

/** 点数显示:整数不带小数,其余保留一位;没取到为「—」。 */
export function formatPoints(n: number | null | undefined): string {
  if (n == null || !Number.isFinite(n)) {
    return '—';
  }
  const v = Math.max(0, n);
  return Number.isInteger(v) ? String(v) : v.toFixed(1);
}

/** 会员一行:会员写到期日,不是会员写「开通会员」。now 便于测试。 */
export function memberLine(p: Points | null, now: number = Date.now()): string {
  if (p == null) {
    return '会员信息加载中';
  }
  if (p.isMember && p.memberUntil != null && p.memberUntil > now) {
    const d = new Date(p.memberUntil);
    const mm = String(d.getMonth() + 1).padStart(2, '0');
    const dd = String(d.getDate()).padStart(2, '0');
    return `高级会员 · ${d.getFullYear()}-${mm}-${dd} 到期`;
  }
  return '普通用户 · 开通会员';
}

/** 头像占位字(移到公共组件,这里留个别名给旧测试)。 */
export { avatarInitial } from '../../ui/text';
