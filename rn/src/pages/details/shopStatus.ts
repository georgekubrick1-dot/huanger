import type { GeoPoint } from '../../api/models';
export function meters(a: GeoPoint, b: GeoPoint) {
  const rad = Math.PI / 180;
  if (
    ![a, b].every(
      p =>
        Number.isFinite(p.lat) &&
        Math.abs(p.lat) <= 90 &&
        Number.isFinite(p.lng) &&
        Math.abs(p.lng) <= 180,
    )
  )
    return null;
  const h =
    Math.sin(((b.lat - a.lat) * rad) / 2) ** 2 +
    Math.cos(a.lat * rad) *
      Math.cos(b.lat * rad) *
      Math.sin(((b.lng - a.lng) * rad) / 2) ** 2;
  return Math.round(12742000 * Math.asin(Math.sqrt(Math.min(1, h))));
}
// 按上海当地日期/星期求值。只接受整个规则可解释的营业时间，日期特例优先。
export function businessStatus(
  raw: string | null,
  now = Date.now(),
): '营业中' | '已打烊' | '营业状态未知' {
  const unknown = '营业状态未知';
  if (!raw?.trim()) return unknown;
  const local = new Date(now + 8 * 3600000);
  const date = local.toISOString().slice(0, 10),
    day = local.getUTCDay(),
    min = local.getUTCHours() * 60 + local.getUTCMinutes();
  const [base, ...exceptions] = raw.trim().split(/\s+(?=\d{4}-\d{2}-\d{2}至)/);
  let rule = base ?? '';
  for (const ex of exceptions) {
    const m = /^(\d{4}-\d{2}-\d{2})至(\d{4}-\d{2}-\d{2})\s+(.+)$/.exec(ex);
    if (!m) return unknown;
    if (date >= m[1]! && date <= m[2]!) rule = m[3]!;
  }
  const match =
    /^(?:每天|每日|周([日一二三四五六天])(?:[至到-]周([日一二三四五六天]))?)?\s*(.+)$/.exec(
      rule,
    );
  if (!match) return unknown;
  const [, first, last, body] = match;
  const week = (s: string) => '日一二三四五六'.indexOf(s.replace('天', '日'));
  const active = (d: number) =>
    !first ||
    (d - week(first) + 7) % 7 <= (week(last ?? first) - week(first) + 7) % 7;
  if (/^(全天关闭|休息|暂停营业|歇业)$/.test(body!)) return '已打烊';
  if (/^(24小时(?:营业)?|全天(?:营业)?|00:00-24:00)$/.test(body!))
    return active(day) ? '营业中' : '已打烊';
  let open = false;
  for (const range of body!.split(/\s*[,，、;；]\s*/)) {
    const m = /^(\d{1,2}):([0-5]\d)\s*[-–—~至]\s*(\d{1,2}):([0-5]\d)$/.exec(
      range,
    );
    if (!m) return unknown;
    const s = Number(m[1]) * 60 + Number(m[2]),
      e = Number(m[3]) * 60 + Number(m[4]);
    if (s >= 1440 || e > 1440 || s === e) return unknown;
    open ||=
      e > s
        ? active(day) && min >= s && min < e
        : (active(day) && min >= s) || (active((day + 6) % 7) && min < e);
  }
  return open ? '营业中' : '已打烊';
}
